package com.dierks.craftbridge.jei;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** When the encoded recipe payload no longer matches the server's recipes. */
class SnapshotStampTest {

    @Test
    void aReloadThatEndsWithAsManyRecipesAsBeforeIsStillAChange() {
        // The 0.20.1 bug: /hcm reload removes and re-adds its recipes within one tick. The count
        // is the same before and after, which was all that was compared, so the payload was never
        // sent again and a JEI 26.3 client stayed without its synced recipes.
        Object before = new Object();
        Object after = new Object();
        SnapshotStamp taken = new SnapshotStamp(1587, before);
        assertTrue(taken.stale(1587, after), "same count, but the server rebuilt its recipes");
        assertFalse(taken.stale(1587, before));
    }

    @Test
    void aDifferentCountIsAChangeWhateverTheTokenSays() {
        Object token = new Object();
        assertTrue(new SnapshotStamp(1587, token).stale(1588, token));
        assertTrue(new SnapshotStamp(1587, null).stale(1586, null), "a server that gives no token");
        assertFalse(new SnapshotStamp(1587, null).stale(1587, null));
    }

    @Test
    void theTokenIsComparedByIdentity() {
        // Two equal objects are two different builds of the recipe set.
        assertTrue(new SnapshotStamp(3, new String("recipes")).stale(3, new String("recipes")));
    }

    @Test
    void beforeAnythingWasEncodedEverythingIsNewer() {
        assertTrue(SnapshotStamp.NONE.stale(-1, null));
        assertTrue(SnapshotStamp.NONE.stale(0, null));
    }
}
