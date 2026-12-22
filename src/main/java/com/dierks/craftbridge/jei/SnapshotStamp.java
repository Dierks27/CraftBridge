package com.dierks.craftbridge.jei;

/**
 * What the server's recipe set looked like when the payload was encoded: how many recipes it
 * had, and the {@linkplain RecipeSyncEncoder#changeToken() object the server replaces on every
 * change}.
 *
 * <p>Both, because neither is enough alone. Up to 0.20.1 only the count was kept, and a plugin
 * reload (every recipe removed and added back within one tick) leaves the count as it was: the
 * payload was never sent again, and a JEI 26.3 client, which had dropped its synced recipes on
 * the first recipe packet of the reload, stayed without them. The token is compared by identity
 * and may be null on a server that has none to give; the count then still catches what it can.
 */
record SnapshotStamp(int count, Object token) {

    /** No payload encoded yet: everything is newer than this. */
    static final SnapshotStamp NONE = new SnapshotStamp(-1, null);

    /** Whether the server's recipes have changed since this was taken. */
    boolean stale(int liveCount, Object liveToken) {
        return this == NONE || count != liveCount || token != liveToken;
    }
}
