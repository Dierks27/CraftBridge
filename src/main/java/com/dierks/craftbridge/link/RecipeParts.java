package com.dierks.craftbridge.link;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Packs recipe displays into {@link LinkProtocol.Recipes} parts that each fit comfortably in
 * one custom payload.
 *
 * <p>A stack that many recipes share (sugar, a bucket of milk, the server's "Batter") is
 * written once per part and referred to by number, so a kitchen's worth of recipes costs a few
 * kilobytes. Everything is bounded: a part is closed when it reaches its byte budget, the set
 * stops at its part limit, and what did not fit is counted rather than sent oversized, since a
 * payload over the limit is one the server refuses to send at all.
 *
 * <p>Pure framing over item blobs: no Bukkit, unit tested.
 */
final class RecipeParts {

    /** One recipe with its stacks as blobs, before they are numbered. */
    record Display(String id, String kind, int width, int height, List<List<byte[]>> slots, byte[] result,
                   int cookTime, int experienceMillis) {
    }

    /** The parts to send, and how many recipes were left out for want of room. */
    record Packed(List<LinkProtocol.Recipes> parts, int recipes, int dropped) {
    }

    private RecipeParts() {
    }

    /**
     * @param partBytes roughly the most bytes one part may take; a single recipe larger than
     *                  that is left out
     * @param maxParts  the most parts, at most {@link LinkProtocol#MAX_RECIPE_PARTS}
     */
    static Packed pack(List<Display> displays, int partBytes, int maxParts) {
        int limit = Math.min(maxParts, LinkProtocol.MAX_RECIPE_PARTS);
        List<Part> parts = new ArrayList<>();
        Part current = new Part();
        int dropped = 0;
        int kept = 0;
        for (Display display : displays) {
            if (unsendable(display)) {
                dropped++;
                continue;
            }
            int cost = current.costOf(display);
            if (!current.fits(cost, partBytes)) {
                Part fresh = new Part();
                int alone = fresh.costOf(display);
                // Larger than a whole part on its own, or no part left to open: left out, and
                // smaller recipes after it may still fit where we are.
                if (!fresh.fits(alone, partBytes) || parts.size() + 1 >= limit) {
                    dropped++;
                    continue;
                }
                parts.add(current);
                current = fresh;
                cost = alone;
            }
            current.add(display, cost);
            kept++;
        }
        parts.add(current); // never empty unless it is the only part: an empty set is still a set
        // One number for the whole set, different whenever the content is.
        int revision = 1;
        for (Part part : parts) {
            revision = 31 * revision + part.hash();
        }
        List<LinkProtocol.Recipes> out = new ArrayList<>(parts.size());
        for (int i = 0; i < parts.size(); i++) {
            Part part = parts.get(i);
            out.add(new LinkProtocol.Recipes(revision, i, parts.size(),
                    part.index.keySet().stream().map(SnapshotTracker.ItemKey::bytes).toList(),
                    List.copyOf(part.recipes)));
        }
        return new Packed(List.copyOf(out), kept, dropped);
    }

    /** A recipe no reader would accept; never worth the bytes. */
    private static boolean unsendable(Display display) {
        if (display.result() == null || display.slots().isEmpty()
                || display.slots().size() > LinkProtocol.MAX_RECIPE_SLOTS) {
            return true;
        }
        for (List<byte[]> slot : display.slots()) {
            if (slot.size() > LinkProtocol.MAX_SLOT_CHOICES) {
                return true;
            }
        }
        return false;
    }

    /** One part being filled: its stack table and its recipes, with a running size. */
    private static final class Part {
        /** The stack table: each blob's number, in the order they were first used. */
        final Map<SnapshotTracker.ItemKey, Integer> index = new LinkedHashMap<>();
        final List<LinkProtocol.RecipeDisplay> recipes = new ArrayList<>();
        /** The fixed header: version, revision, part, parts and the two counts, generously. */
        int bytes = 32;

        /** What adding this recipe would add to the part: its framing plus the blobs not yet in the table. */
        int costOf(Display display) {
            int cost = 24 + display.id().length() + display.kind().length();
            List<SnapshotTracker.ItemKey> fresh = new ArrayList<>();
            cost += blobCost(display.result(), fresh);
            for (List<byte[]> slot : display.slots()) {
                cost += 1 + 3 * slot.size();
                for (byte[] blob : slot) {
                    cost += blobCost(blob, fresh);
                }
            }
            return cost;
        }

        private int blobCost(byte[] blob, List<SnapshotTracker.ItemKey> fresh) {
            SnapshotTracker.ItemKey key = new SnapshotTracker.ItemKey(blob);
            if (index.containsKey(key) || fresh.contains(key)) {
                return 0;
            }
            fresh.add(key);
            return blob.length + 3;
        }

        boolean fits(int cost, int partBytes) {
            return bytes + cost <= partBytes && recipes.size() < LinkProtocol.MAX_RECIPES_PER_PART
                    && index.size() + LinkProtocol.MAX_RECIPE_SLOTS * LinkProtocol.MAX_SLOT_CHOICES + 1
                    <= LinkProtocol.MAX_RECIPE_STACKS;
        }

        void add(Display display, int cost) {
            List<List<Integer>> slots = new ArrayList<>(display.slots().size());
            for (List<byte[]> slot : display.slots()) {
                List<Integer> numbers = new ArrayList<>(slot.size());
                for (byte[] blob : slot) {
                    numbers.add(number(blob));
                }
                slots.add(List.copyOf(numbers));
            }
            recipes.add(new LinkProtocol.RecipeDisplay(display.id(), display.kind(), display.width(),
                    display.height(), List.copyOf(slots), number(display.result()), display.cookTime(),
                    display.experienceMillis()));
            bytes += cost;
        }

        private int number(byte[] blob) {
            SnapshotTracker.ItemKey key = new SnapshotTracker.ItemKey(blob);
            Integer known = index.get(key);
            if (known != null) {
                return known;
            }
            int next = index.size();
            index.put(key, next);
            return next;
        }

        int hash() {
            int hash = recipes.hashCode();
            for (SnapshotTracker.ItemKey key : index.keySet()) {
                hash = 31 * hash + Arrays.hashCode(key.bytes());
            }
            return hash;
        }
    }
}
