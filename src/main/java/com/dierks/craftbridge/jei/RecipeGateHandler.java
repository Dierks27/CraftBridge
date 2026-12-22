package com.dierks.craftbridge.jei;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;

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

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
        if (recipePacket.isInstance(msg) && held(msg)) {
            // Not sent. Whoever waits on this write is told it is done; a void promise ignores that.
            promise.trySuccess();
            return;
        }
        super.write(ctx, msg, promise);
    }

    private boolean held(Object packet) {
        try {
            GateLedger.Verdict verdict = ledger.passes(packet);
            if (verdict != GateLedger.Verdict.OWN) {
                seen.set(true);
            }
            return verdict == GateLedger.Verdict.HELD;
        } catch (RuntimeException | Error ex) {
            return false;
        }
    }
}
