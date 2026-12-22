package com.dierks.craftbridge.jei;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.util.concurrent.Future;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The {@link RecipePacketGate}'s place in one connection's Netty pipeline: every outgoing object
 * passes through {@link #write}, and only recipe packets are looked at ({@link GateLedger} says
 * what becomes of each).
 *
 * <p>Knows the packet only as a class handed in, so it needs no server internals and can be run
 * in a test on Netty's own {@code EmbeddedChannel}. It never holds anything that is not a recipe
 * packet, and passes that too if its bookkeeping throws: a mistake here may cost a JEI restart,
 * never a packet.
 */
public final class RecipeGateHandler extends ChannelOutboundHandlerAdapter {

    private final Class<?> recipePacket;
    private final GateLedger ledger;
    private final AtomicBoolean seen;

    /**
     * @param recipePacket the class of the server's recipe packet
     * @param seen         set whenever a recipe packet that is not CraftBridge's own comes through
     */
    public RecipeGateHandler(Class<?> recipePacket, GateLedger ledger, AtomicBoolean seen) {
        this.recipePacket = recipePacket;
        this.ledger = ledger;
        this.seen = seen;
    }

    public GateLedger ledger() {
        return ledger;
    }

    /** Whether this handler reports to that gate, and not to one of an earlier load of the plugin. */
    public boolean reportsTo(AtomicBoolean gatesSeen) {
        return seen == gatesSeen;
    }

    /**
     * Wait until the network thread of each of these connections has dealt with everything the
     * calling thread has sent it so far.
     *
     * <p>The server thread only hands a packet to the connection's network thread, which runs it
     * through the pipeline (and through this handler) a moment later. So "stop holding", said on
     * the server thread, would also let through the recipe packets that were sent before it and
     * have not reached the handler yet: with a hundred of them written in one tick, most of them.
     * Whoever takes a gate out waits here first. Never called from a network thread.
     *
     * @param millis the longest to wait, for all of them together
     * @return false when the time ran out first (or the wait was cut short); letting go then is
     *         as good as it gets
     */
    public static boolean awaitWritten(Collection<? extends Channel> channels, long millis) {
        List<Future<?>> marks = new ArrayList<>();
        for (Channel channel : channels) {
            try {
                if (!channel.eventLoop().inEventLoop()) {
                    marks.add(channel.eventLoop().submit(RecipeGateHandler::mark)); // runs after what is queued now
                }
            } catch (RuntimeException ex) {
                // Not on a network thread any more (closed and deregistered): nothing of its is waiting.
            }
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(millis);
        for (Future<?> mark : marks) {
            long left = deadline - System.nanoTime();
            try {
                if (left <= 0 || !mark.awaitUninterruptibly(left, TimeUnit.NANOSECONDS)) {
                    return false;
                }
            } catch (RuntimeException ex) {
                return false;
            }
        }
        return true;
    }

    private static void mark() {
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
        if (recipePacket.isInstance(msg) && !sentAhead(ctx) && held(msg)) {
            // Not sent. Whoever waits on this write is told it is done; a void promise ignores that.
            promise.trySuccess();
            return;
        }
        super.write(ctx, msg, promise);
    }

    /**
     * The first recipe packet of a connection that joined with a sync ready ({@link
     * GateLedger#forJoin}): send the sync now, directly ahead of it. Whatever goes wrong with the
     * sync, the recipe packet itself is sent; the client is then synced once it has registered
     * the channel, as one that joined without.
     */
    private boolean sentAhead(ChannelHandlerContext ctx) {
        Object lead = ledger.takeLead();
        if (lead == null) {
            return false;
        }
        try {
            ctx.write(lead).addListener(written -> {
                if (!written.isSuccess()) {
                    ledger.leadLost();
                }
            });
        } catch (RuntimeException | Error ex) {
            ledger.leadLost();
        }
        return true;
    }

    private boolean held(Object packet) {
        try {
            GateLedger.Verdict verdict = ledger.passes(packet);
            if (verdict == GateLedger.Verdict.SEEN || verdict == GateLedger.Verdict.HELD) {
                seen.set(true);
            }
            return verdict == GateLedger.Verdict.HELD;
        } catch (RuntimeException | Error ex) {
            return false;
        }
    }
}
