package com.dierks.craftbridge.jei;

/**
 * Turns a burst of "something changed" calls into one "now act on it", once the burst is over.
 *
 * <p>A plugin reload removes and adds its recipes one at a time, a hundred or more in a single
 * tick, and each of those is a change. Acting on each one is what froze a JEI client for most
 * of a minute; acting on the first would send a half-built recipe set. So every change only
 * {@linkplain #touch marks} this, and {@link #poll} says "now" exactly once, when nothing has
 * changed for {@code quietTicks}. Changes that never stop cannot starve it: {@code maxWaitTicks}
 * after the first change of a burst it fires anyway, and whatever comes later starts the next
 * burst.
 *
 * <p>Each change carries the reasons it happened as bits, and the one "now" hands back every
 * reason of its burst, so two kinds of change in one burst are acted on together.
 *
 * <p>No Bukkit types and no clock of its own: the caller passes the tick, so the timing is a
 * unit test. Used from the server thread only.
 */
public final class ChangeCoalescer {

    private final int quietTicks;
    private final int maxWaitTicks;
    private int reasons;
    private long firstTouch;
    private long lastTouch;

    /**
     * @param quietTicks   how long nothing may change before the burst counts as over
     * @param maxWaitTicks the longest a burst is waited on, counted from its first change
     */
    public ChangeCoalescer(int quietTicks, int maxWaitTicks) {
        if (quietTicks < 1 || maxWaitTicks < quietTicks) {
            throw new IllegalArgumentException("quietTicks " + quietTicks + ", maxWaitTicks " + maxWaitTicks);
        }
        this.quietTicks = quietTicks;
        this.maxWaitTicks = maxWaitTicks;
    }

    /** Something changed at tick {@code now}, for these reasons (a bit set; 0 changes nothing). */
    public void touch(long now, int why) {
        if (why == 0) {
            return;
        }
        if (reasons == 0) {
            firstTouch = now;
        }
        reasons |= why;
        lastTouch = now;
    }

    /**
     * The reasons of the burst that is over at tick {@code now}, or 0 when there is nothing to
     * do (no change, or the burst is still going). A burst is handed back once.
     */
    public int poll(long now) {
        if (reasons == 0) {
            return 0;
        }
        if (now - lastTouch < quietTicks && now - firstTouch < maxWaitTicks) {
            return 0;
        }
        int due = reasons;
        reasons = 0;
        return due;
    }

    /** Whether a change is waiting for its burst to end. */
    public boolean pending() {
        return reasons != 0;
    }
}
