package com.dierks.craftbridge.link;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What makes two stacks of the same item the same custom item, and what makes them different.
 *
 * <p>A server's custom item is a vanilla item a plugin dressed up, and not every part of the
 * costume is part of what the item <em>is</em>. A food carries a tag saying "pizza" whether or
 * not it also carries the model a player with the resource pack sees; a textured head carries a
 * profile whose id need not match between two copies. So a stack is told apart, in this order,
 * by:
 * <ol>
 *   <li><b>the persistent-data keys a plugin named</b> ({@link LinkProtocol#IDENTITY_PDC}), when
 *       the stack carries one: its values and nothing else, not even a name an anvil put on;</li>
 *   <li><b>its custom name</b>, when it has one: a "Personal Computer" is a Personal Computer
 *       wherever it came from (this is all a server before 0.20 asks for);</li>
 *   <li><b>its custom data</b>, when the server said unnamed stacks of this item are told apart
 *       that way ({@link LinkProtocol#IDENTITY_DATA}): the plugin's tag decides, the look does
 *       not;</li>
 *   <li>every component that differs from the plain item, so items told apart by nothing but a
 *       texture are still told apart. Nothing at all means a plain item.</li>
 * </ol>
 *
 * <p>The server decides which of these apply and says so per catalog entry
 * ({@link #mark}); the client only follows ({@link Rules#of}). A catalog from an older server
 * names no rules, and what is left is exactly the old behaviour: the name, or else everything.
 *
 * <p>Like {@link LinkProtocol} this is pure and <b>the two codebases keep identical copies</b>:
 * each side describes a stack through {@link Facts} with its own item classes.
 */
public final class ItemIdentity {

    private ItemIdentity() {
    }

    /** What a side can say about one stack. Asked only for what a rule needs. */
    public interface Facts {

        /** The item's registry id, e.g. {@code minecraft:bone_meal}. */
        String item();

        /** The value of this persistent-data key ({@code namespace:key}) as text, or null when the stack has none. */
        String pdc(String key);

        /** The custom name as plain text, or null when the stack has none (an item name is not one). */
        String customName();

        /** Something equal for two stacks with the same custom data, or null when the stack has none. */
        Object data();

        /** Something equal for two stacks with the same components, or null for a plain stack. */
        Object patch();

        /**
         * {@link #patch} without the components that only change how the stack is drawn (its
         * item model), or null when nothing else sets it apart. Only the side that writes the
         * rules asks.
         */
        Object patchWithoutLook();
    }

    /** One catalog entry's item and the keys the server marked it with. */
    public record Marked(String item, List<String> distinguishingKeys) {
    }

    /**
     * The rules in force: read from a catalog on the client, worked out by {@link #mark} on the
     * server.
     *
     * @param pdcKeys   persistent-data keys that name an item wherever they appear, in order
     * @param dataItems items whose unnamed stacks are told apart by custom data alone
     */
    public record Rules(List<String> pdcKeys, Set<String> dataItems) {

        /** No rules: the name, or else every component. What every catalog before 0.20 means. */
        public static final Rules LEGACY = new Rules(List.of(), Set.of());

        public Rules {
            pdcKeys = List.copyOf(pdcKeys);
            dataItems = Set.copyOf(dataItems);
        }

        /** The rules a catalog's entries state. Entries this side does not know are skipped. */
        public static Rules of(Collection<Marked> entries) {
            Set<String> pdcKeys = new LinkedHashSet<>();
            Set<String> dataItems = new HashSet<>();
            for (Marked entry : entries) {
                for (String key : entry.distinguishingKeys()) {
                    if (key == null) {
                        continue;
                    }
                    if (key.startsWith(LinkProtocol.IDENTITY_PDC) && key.length() > LinkProtocol.IDENTITY_PDC.length()) {
                        pdcKeys.add(key.substring(LinkProtocol.IDENTITY_PDC.length()));
                    } else if (key.equals(LinkProtocol.IDENTITY_DATA)) {
                        dataItems.add(entry.item());
                    }
                }
            }
            return new Rules(new ArrayList<>(pdcKeys), dataItems);
        }
    }

    /** A stack named by a plugin's own persistent data. */
    public record ByPluginData(String values) {
    }

    /** A stack told apart by its custom data alone. */
    public record ByCustomData(Object data) {
    }

    /** An item and what sets a stack of it apart; {@code subtype} is null for a plain stack. */
    public record Key(String item, Object subtype) {
    }

    /** What sets this stack apart from a plain one of its item, or null when nothing does. */
    public static Object subtype(Facts stack, Rules rules) {
        if (!rules.pdcKeys().isEmpty()) {
            StringBuilder named = null;
            for (String key : rules.pdcKeys()) {
                String value = stack.pdc(key);
                if (value != null) {
                    named = named == null ? new StringBuilder() : named.append(';');
                    named.append(key).append('=').append(value);
                }
            }
            if (named != null) {
                return new ByPluginData(named.toString());
            }
        }
        String name = stack.customName();
        if (name != null) {
            return name;
        }
        if (rules.dataItems().contains(stack.item())) {
            Object data = stack.data();
            if (data != null) {
                return new ByCustomData(data);
            }
        }
        return stack.patch();
    }

    public static Key key(Facts stack, Rules rules) {
        return new Key(stack.item(), subtype(stack, rules));
    }

    /**
     * The server's half: the keys each catalog entry is marked with, in the entries' order.
     *
     * <p>An entry carrying a key a plugin named gets that key. Otherwise an unnamed entry with
     * custom data is marked {@link LinkProtocol#IDENTITY_DATA}, so a held copy matches its tile
     * whether or not it wears the pack's model, unless that would fold two different items into
     * one: when two entries of an item share their custom data and differ in more than their
     * look, the custom data is not what tells that item's stacks apart, and every entry of the
     * item is left to the old rule.
     *
     * @param pdcKeys the persistent-data keys plugins named ({@code namespace:key})
     */
    public static List<List<String>> mark(List<? extends Facts> entries, Collection<String> pdcKeys) {
        List<List<String>> marks = new ArrayList<>(entries.size());
        // Per item and custom data: the first entry's look-free patch, to compare the rest with.
        Map<Key, Object> seen = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        boolean[] byData = new boolean[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            Facts entry = entries.get(i);
            List<String> named = new ArrayList<>();
            for (String key : pdcKeys) {
                if (entry.pdc(key) != null) {
                    named.add(LinkProtocol.IDENTITY_PDC + key);
                }
            }
            marks.add(named);
            if (!named.isEmpty() || entry.customName() != null) {
                continue;
            }
            Object data = entry.data();
            if (data == null) {
                continue;
            }
            byData[i] = true;
            Key group = new Key(entry.item(), data);
            Object look = new Wrapped(entry.patchWithoutLook());
            Object first = seen.putIfAbsent(group, look);
            if (first != null && !first.equals(look)) {
                ambiguous.add(entry.item());
            }
        }
        for (int i = 0; i < entries.size(); i++) {
            if (byData[i] && !ambiguous.contains(entries.get(i).item())) {
                marks.get(i).add(LinkProtocol.IDENTITY_DATA);
            }
        }
        List<List<String>> out = new ArrayList<>(marks.size());
        for (List<String> mark : marks) {
            out.add(List.copyOf(mark));
        }
        return out;
    }

    /** So a null (nothing but the look differs) can sit in a map and be compared. */
    private record Wrapped(Object value) {
    }
}
