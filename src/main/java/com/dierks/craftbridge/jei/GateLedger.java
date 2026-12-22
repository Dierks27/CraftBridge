package com.dierks.craftbridge.jei;

import java.util.Arrays;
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
 * <p>A connection about to enter the world starts out differently ({@link #forJoin}): it has the
 * recipe sync ready to go out directly ahead of the first recipe packet, the one a client's JEI
 * starts on. Until the player is watched ({@link #hold}) nothing else is done to that connection
 * and nothing it is sent counts as seen.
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

    /** False only for a connection that is entering the world and whose player is not watched yet. */
    private volatile boolean watched;
    /** The packet to send ahead of the first recipe packet; taken by the network thread. */
    private Object lead;
    /** What {@link #lead} carries, kept until it is known whether the client needs it again. */
    private volatile byte[] leadData;
    /** The last recipe packet that went out was the one the lead went ahead of. */
    private volatile boolean led;

    public GateLedger(boolean hold) {
        this.hold = hold;
        this.watched = true;
    }

    /**
     * For a connection that is about to enter the world.
     *
     * @param lead the packet with the recipe sync, sent directly ahead of the first recipe packet
     * @param data the bytes it carries, to tell later whether they are still current
     */
    public static GateLedger forJoin(Object lead, byte[] data) {
        GateLedger ledger = new GateLedger(false);
        ledger.watched = false;
        ledger.leadData = data;
        ledger.lead = lead;
        return ledger;
    }

    /** From here on this connection is watched, and its recipe packets are held or only noted. */
    public void hold(boolean hold) {
        this.hold = hold;
        this.watched = true;
    }

    /**
     * A recipe packet is on its way out: what has to go ahead of it, once, or null for nothing.
     * The recipe packet itself then passes, whatever it is, and is not a reason to sync again.
     */
    public synchronized Object takeLead() {
        Object ahead = lead;
        if (ahead != null) {
            lead = null;
            led = true;
        }
        return ahead;
    }

    /** The lead could not be sent after all: the client does not have the sync. */
    public void leadLost() {
        led = false;
    }

    /**
     * Whether the client joined with exactly this sync in front of its recipe packet, and has
     * been sent no recipe packet without a sync since: then it needs nothing more. Answered with
     * true at most once; the copy kept to answer it is let go of.
     */
    public boolean takeJoinedWith(byte[] data) {
        boolean current = led && Arrays.equals(leadData, data);
        led = false;
        leadData = null;
        return current;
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
        HELD,
        /** The server's, to a player who is not watched (yet): send it, and nothing more. */
        UNWATCHED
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
        led = false; // JEI drops the recipes it joined with on a recipe packet that no sync came before
        if (!watched) {
            return Verdict.UNWATCHED;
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
