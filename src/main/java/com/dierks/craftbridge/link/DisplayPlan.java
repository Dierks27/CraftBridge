package com.dierks.craftbridge.link;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What one player's JEI is told about the server's custom items: which get a tile, how each is
 * told apart, and how each is drawn wherever it appears in a recipe.
 *
 * <p>The same custom item can reach this list in more than one costume. A food comes out of a
 * recipe without the resource pack's model and sits in a pack user's hand with it; a plugin may
 * register a recipe ingredient in both. They are one item ({@link ItemIdentity}), so they get
 * one tile, and the costume on it is the one this player sees:
 * <ul>
 *   <li>the stack a plugin listed for this player ({@code CraftBridgeJei.registerItems}), when
 *       there is one: the plugin knows what the player sees;</li>
 *   <li>otherwise, for a player who loaded the pack, a copy that carries a model, and for one
 *       who did not, a copy without. When only a modelled copy exists, the model is taken off
 *       for a player who cannot draw it, since a model from a pack that is not loaded draws as
 *       a missing texture. That is only done for an item its plugin data or name identifies: an
 *       item told apart by nothing but its components is left exactly as it is.</li>
 * </ul>
 *
 * <p>Generic over the stack type and free of Bukkit, so the choosing is unit tested.
 *
 * @param <S> the stack type; equal stacks must be {@code equals}
 */
final class DisplayPlan<S> {

    /** What the plan needs to ask of a stack. */
    interface Stacks<S> {

        ItemIdentity.Facts facts(S stack);

        /** Whether the stack carries an item model of its own that needs a resource pack. */
        boolean hasPackModel(S stack);

        /** The same stack with that model taken off. */
        S withoutPackModel(S stack);

        int count(S stack);

        /** The same stack with another count. */
        S withCount(S stack, int count);
    }

    /** One tile: the stack as this player sees it, and the keys the catalog marks it with. */
    record Tile<S>(S stack, List<String> distinguishingKeys) {
    }

    private final Stacks<S> stacks;
    private final boolean seesModels;
    private final ItemIdentity.Rules rules;
    private final Map<ItemIdentity.Key, Tile<S>> tiles = new LinkedHashMap<>();
    private int dropped;

    /**
     * @param listed     the stacks plugins listed for this player, count 1, in order
     * @param found      every other dressed-up stack found on the server, count 1, in order
     * @param pdcKeys    the persistent-data keys plugins named
     * @param seesModels whether this player's client loaded the server's resource pack
     * @param limit      the most tiles; what does not fit is counted in {@link #dropped()}
     */
    DisplayPlan(Stacks<S> stacks, List<S> listed, List<S> found, Collection<String> pdcKeys,
                boolean seesModels, int limit) {
        this.stacks = stacks;
        this.seesModels = seesModels;

        Set<S> unique = new LinkedHashSet<>(listed);
        int listedCount = unique.size();
        unique.addAll(found);
        List<S> all = new ArrayList<>(unique);
        List<ItemIdentity.Facts> facts = new ArrayList<>(all.size());
        for (S stack : all) {
            facts.add(stacks.facts(stack));
        }
        List<List<String>> marks = ItemIdentity.mark(facts, pdcKeys);
        List<ItemIdentity.Marked> marked = new ArrayList<>(all.size());
        for (int i = 0; i < all.size(); i++) {
            marked.add(new ItemIdentity.Marked(facts.get(i).item(), marks.get(i)));
        }
        this.rules = ItemIdentity.Rules.of(marked);

        // Every costume of each item, in order; the listed ones come first.
        Map<ItemIdentity.Key, List<Integer>> groups = new LinkedHashMap<>();
        for (int i = 0; i < all.size(); i++) {
            ItemIdentity.Key key = ItemIdentity.key(facts.get(i), rules);
            if (key.subtype() != null) {
                groups.computeIfAbsent(key, k -> new ArrayList<>()).add(i);
            }
        }
        for (Map.Entry<ItemIdentity.Key, List<Integer>> group : groups.entrySet()) {
            if (tiles.size() >= limit) {
                dropped++;
                continue;
            }
            List<Integer> members = group.getValue();
            int first = members.get(0);
            S shown;
            if (first < listedCount) {
                shown = all.get(first);
            } else {
                List<S> costumes = new ArrayList<>(members.size());
                for (int index : members) {
                    costumes.add(all.get(index));
                }
                shown = choose(costumes, group.getKey());
            }
            tiles.put(group.getKey(), new Tile<>(shown, marks.get(first)));
        }
    }

    /** The costume of an item nobody listed, for this player. */
    private S choose(List<S> costumes, ItemIdentity.Key key) {
        S fallback = costumes.get(0);
        for (S costume : costumes) {
            if (stacks.hasPackModel(costume) == seesModels) {
                return costume;
            }
        }
        // Only modelled copies and a player who cannot draw them, or only plain ones and a
        // player who could: the first is fixable, the second is the best there is.
        return seesModels ? fallback : unmodelled(fallback, key);
    }

    private S unmodelled(S stack, ItemIdentity.Key key) {
        boolean identifiedByMoreThanComponents = key.subtype() instanceof ItemIdentity.ByPluginData
                || key.subtype() instanceof ItemIdentity.ByCustomData || key.subtype() instanceof String;
        return identifiedByMoreThanComponents && stacks.hasPackModel(stack) ? stacks.withoutPackModel(stack) : stack;
    }

    /** The tiles, in order: what the item catalog carries. */
    List<Tile<S>> tiles() {
        return List.copyOf(tiles.values());
    }

    /** How many items found no room under the limit. */
    int dropped() {
        return dropped;
    }

    ItemIdentity.Rules rules() {
        return rules;
    }

    /**
     * A stack from a recipe as this player should see it: the tile's costume when the item has
     * a tile, with the recipe's own count. A plain stack is returned as it is.
     */
    S show(S stack) {
        int count = stacks.count(stack);
        S one = count == 1 ? stack : stacks.withCount(stack, 1);
        ItemIdentity.Key key = ItemIdentity.key(stacks.facts(one), rules);
        if (key.subtype() == null) {
            return stack;
        }
        Tile<S> tile = tiles.get(key);
        S shown = tile != null ? tile.stack() : seesModels ? one : unmodelled(one, key);
        return count == 1 ? shown : stacks.withCount(shown, count);
    }

    /** One slot's stacks as this player should see them: each item once, at most {@code limit}. */
    List<S> showSlot(Collection<S> choices, int limit) {
        List<S> out = new ArrayList<>();
        Set<S> seen = new HashSet<>();
        for (S choice : choices) {
            S shown = show(choice);
            if (seen.add(shown)) {
                if (out.size() >= limit) {
                    break;
                }
                out.add(shown);
            }
        }
        return out;
    }
}
