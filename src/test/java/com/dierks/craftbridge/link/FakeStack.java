package com.dierks.craftbridge.link;

import java.util.Arrays;
import java.util.Map;
import java.util.TreeMap;

/**
 * A stand-in item stack for the identity tests: an item, an optional custom name, plugin data,
 * an optional pack model, and one more component ("other") for everything else a stack can
 * carry (lore, a head's profile, damage).
 */
record FakeStack(String item, String name, Map<String, String> pdc, String model, String other, int count) {

    static FakeStack plain(String item) {
        return new FakeStack(item, null, Map.of(), null, null, 1);
    }

    /** An unnamed item carrying plugin data, given as key, value, key, value. */
    static FakeStack tagged(String item, String... pdc) {
        Map<String, String> data = new TreeMap<>();
        for (int i = 0; i < pdc.length; i += 2) {
            data.put(pdc[i], pdc[i + 1]);
        }
        return new FakeStack(item, null, data, null, null, 1);
    }

    static FakeStack named(String item, String name) {
        return new FakeStack(item, name, Map.of(), null, null, 1);
    }

    FakeStack model(String model) {
        return new FakeStack(item, name, pdc, model, other, count);
    }

    FakeStack other(String other) {
        return new FakeStack(item, name, pdc, model, other, count);
    }

    FakeStack rename(String name) {
        return new FakeStack(item, name, pdc, model, other, count);
    }

    FakeStack count(int count) {
        return new FakeStack(item, name, pdc, model, other, count);
    }

    /** A one-byte-per-field blob, enough to tell stacks apart on the wire. */
    byte[] blob() {
        return toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    ItemIdentity.Facts facts() {
        return new ItemIdentity.Facts() {
            @Override
            public String item() {
                return item;
            }

            @Override
            public String pdc(String key) {
                return pdc.get(key);
            }

            @Override
            public String customName() {
                return name;
            }

            @Override
            public Object data() {
                return pdc.isEmpty() ? null : pdc;
            }

            @Override
            public Object patch() {
                return name == null && pdc.isEmpty() && model == null && other == null
                        ? null : Arrays.asList(name, pdc, model, other);
            }

            @Override
            public Object patchWithoutLook() {
                return name == null && pdc.isEmpty() && other == null ? null : Arrays.asList(name, pdc, other);
            }
        };
    }
}
