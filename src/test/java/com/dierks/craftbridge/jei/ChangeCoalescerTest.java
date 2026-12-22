package com.dierks.craftbridge.jei;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A burst of changes is acted on once, when it is over; the tick is passed in, so nothing sleeps. */
class ChangeCoalescerTest {

    private static final int A = 1;
    private static final int B = 2;

    /** How many times poll() says "now" from tick {@code from} to {@code to}, both included. */
    private static int fires(ChangeCoalescer coalescer, long from, long to) {
        int fired = 0;
        for (long tick = from; tick <= to; tick++) {
            if (coalescer.poll(tick) != 0) {
                fired++;
            }
        }
        return fired;
    }

    @Test
    void nothingChangedNothingToDo() {
        ChangeCoalescer coalescer = new ChangeCoalescer(10, 100);
        assertEquals(0, fires(coalescer, 0, 1000));
        assertFalse(coalescer.pending());
    }

    @Test
    void oneChangeIsActedOnOnceAfterTheQuietTime() {
        ChangeCoalescer coalescer = new ChangeCoalescer(10, 100);
        coalescer.touch(50, A);
        assertTrue(coalescer.pending());
        assertEquals(0, fires(coalescer, 50, 59), "not while it may still be going on");
        assertEquals(A, coalescer.poll(60));
        assertFalse(coalescer.pending());
        assertEquals(0, fires(coalescer, 61, 1000), "and only once");
    }

    @Test
    void aReloadsTwoHundredChangesInOneTickAreOneBurst() {
        ChangeCoalescer coalescer = new ChangeCoalescer(10, 100);
        for (int i = 0; i < 200; i++) {
            coalescer.touch(7, A);
        }
        assertEquals(1, fires(coalescer, 7, 500));
    }

    @Test
    void changesSpreadOverAFewTicksAreStillOneBurstCountedFromTheLast() {
        ChangeCoalescer coalescer = new ChangeCoalescer(10, 100);
        coalescer.touch(0, A);
        coalescer.touch(4, A);
        coalescer.touch(9, A);
        assertEquals(0, fires(coalescer, 0, 18));
        assertEquals(A, coalescer.poll(19));
    }

    @Test
    void theReasonsOfABurstComeBackTogether() {
        ChangeCoalescer coalescer = new ChangeCoalescer(10, 100);
        coalescer.touch(0, A);
        coalescer.touch(3, B);
        assertEquals(A | B, coalescer.poll(13));
        coalescer.touch(20, B);
        assertEquals(B, coalescer.poll(30), "the next burst starts clean");
    }

    @Test
    void changesThatNeverStopAreActedOnAtTheLongestWait() {
        ChangeCoalescer coalescer = new ChangeCoalescer(10, 100);
        int fired = 0;
        long firstFire = -1;
        for (long tick = 0; tick < 1000; tick++) {
            coalescer.touch(tick, A); // something changes every single tick
            if (coalescer.poll(tick) != 0) {
                fired++;
                if (firstFire < 0) {
                    firstFire = tick;
                }
            }
        }
        assertEquals(100, firstFire, "the first burst is cut off at the longest wait");
        assertTrue(fired >= 9 && fired <= 10, "about one every 100 ticks, not one a tick and not never: " + fired);
    }

    @Test
    void aChangeAfterABurstWasActedOnStartsAnother() {
        ChangeCoalescer coalescer = new ChangeCoalescer(10, 100);
        coalescer.touch(0, A);
        assertEquals(A, coalescer.poll(10));
        coalescer.touch(11, A);
        assertEquals(0, coalescer.poll(20));
        assertEquals(A, coalescer.poll(21));
    }

    @Test
    void aChangeForNoReasonIsNoChange() {
        ChangeCoalescer coalescer = new ChangeCoalescer(10, 100);
        coalescer.touch(0, 0);
        assertFalse(coalescer.pending());
        assertEquals(0, fires(coalescer, 0, 200));
    }

    @Test
    void theWaitsMustMakeSense() {
        assertThrows(IllegalArgumentException.class, () -> new ChangeCoalescer(0, 100));
        assertThrows(IllegalArgumentException.class, () -> new ChangeCoalescer(10, 5));
    }
}
