package com.dierks.craftbridge.jei;

import java.util.Iterator;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The decision the {@link RecipePacketGate} makes for one connection, apart from Netty and the
 * server's packet classes so that it is a unit test.
 *
 * <p>A recipe packet CraftBridge announced ({@link #allow}) passes, once. Any other recipe
 * packet is noted, and passes only while the gate is not holding. A held packet leaves a debt
 * ({@link #owed()}) that the next announced packet pays: it carries the same data, read later.
 *
 * <p>{@link #allow} is called on the server thread and {@link #passes} on the connection's
 * network thread; the packets reach {@link #passes} in the order they were sent.
 */
public final class GateLedger {

    /** More announced packets than this cannot be waiting on one connection; older ones are dropped. */
    private static final int ALLOWED_LIMIT = 8;

    private final Queue<Object> allowed = new ConcurrentLinkedQueue<>();
    private volatile boolean hold;
    private volatile boolean owed;

    public GateLedger(boolean hold) {
        this.hold = hold;
    }

    public void hold(boolean hold) {
        this.hold = hold;
    }

    public boolean holding() {
        return hold;
    }

    /** This very object is CraftBridge's own packet. */
    public void allow(Object packet) {
        while (allowed.size() >= ALLOWED_LIMIT) {
            allowed.poll();
        }
        allowed.add(packet);
    }

    /** What happens to a recipe packet on its way out. */
    public enum Verdict {
        /** CraftBridge's own: send it. */
        OWN,
        /** The server's, and the gate is only watching: send it, and say it was seen. */
        SEEN,
        /** The server's, held back: do not send it, and say it was seen. */
        HELD
    }

    public Verdict passes(Object packet) {
        // By identity: two recipe packets built a moment apart hold equal data and are not the same send.
        for (Iterator<Object> it = allowed.iterator(); it.hasNext(); ) {
            if (it.next() == packet) {
                it.remove();
                owed = false;
                return Verdict.OWN;
            }
        }
        if (!hold) {
            return Verdict.SEEN;
        }
        owed = true;
        return Verdict.HELD;
    }

    /** Whether a packet was held back and none of CraftBridge's has been sent since. */
    public boolean owed() {
        return owed;
    }
}
