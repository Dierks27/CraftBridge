package com.dierks.craftbridge.jei;

import io.netty.channel.ChannelFuture;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The gate in a connection, on Netty's own in-memory channel: which recipe packets reach the
 * client. The server's packet class is stood in for by {@link RecipePacket}; the handler is the
 * one the plugin puts in a player's pipeline.
 */
class RecipeGateTest {

    /** Stands in for the server's recipe packet. A record, like the real one: equal by content. */
    private record RecipePacket(int recipes) {
    }

    private record OtherPacket(String what) {
    }

    private final AtomicBoolean seen = new AtomicBoolean();

    private EmbeddedChannel connection(GateLedger ledger) {
        return new EmbeddedChannel(new RecipeGateHandler(RecipePacket.class, ledger, seen));
    }

    private static List<Object> sent(EmbeddedChannel channel) {
        List<Object> out = new ArrayList<>();
        for (Object packet; (packet = channel.readOutbound()) != null; ) {
            out.add(packet);
        }
        return out;
    }

    @Test
    void aReloadsRecipePacketsAreHeldAndTheOneAnnouncedPacketPasses() {
        GateLedger ledger = new GateLedger(true);
        EmbeddedChannel channel = connection(ledger);
        // What Paper does to every player for one /hcm reload: a recipe packet per add and per
        // remove, each followed by the recipe book.
        for (int i = 0; i < 190; i++) {
            channel.writeOutbound(new RecipePacket(1500), new OtherPacket("recipe book " + i));
        }
        List<Object> during = sent(channel);
        assertEquals(190, during.size(), "the recipe book packets all pass");
        assertTrue(during.stream().allMatch(p -> p instanceof OtherPacket), "and no recipe packet does");
        assertTrue(ledger.owed());
        assertTrue(seen.getAndSet(false), "the recipe sync is told to send the current set");

        // The flush: the sync payload, then CraftBridge's own recipe packet.
        RecipePacket own = new RecipePacket(1500);
        ledger.allow(own);
        channel.writeOutbound(new OtherPacket("fabric:recipe_sync"), own);
        List<Object> after = sent(channel);
        assertEquals(2, after.size());
        assertEquals(new OtherPacket("fabric:recipe_sync"), after.get(0));
        assertSame(own, after.get(1), "one recipe packet for the whole burst, straight after the sync");
        assertFalse(ledger.owed());
        assertFalse(seen.get(), "its own packet is not a reason to send again");
    }

    @Test
    void anAnnouncedPacketPassesOnceAndAnEqualOneDoesNot() {
        GateLedger ledger = new GateLedger(true);
        EmbeddedChannel channel = connection(ledger);
        RecipePacket own = new RecipePacket(7);
        ledger.allow(own);
        // The server builds an equal packet at the same moment (same recipes, another object).
        channel.writeOutbound(new RecipePacket(7));
        assertEquals(List.of(), sent(channel), "equal is not the same send");
        channel.writeOutbound(own);
        assertEquals(1, sent(channel).size());
        channel.writeOutbound(own);
        assertEquals(List.of(), sent(channel), "announced once, passes once");
    }

    @Test
    void whenOnlyWatchingEveryPacketPassesAndIsNoted() {
        GateLedger ledger = new GateLedger(false);
        EmbeddedChannel channel = connection(ledger);
        channel.writeOutbound(new RecipePacket(1), new RecipePacket(2));
        assertEquals(2, sent(channel).size());
        assertFalse(ledger.owed(), "nothing was held, so nothing is owed");
        assertTrue(seen.get(), "but a recipe packet went out with no sync before it");
    }

    @Test
    void lettingGoStopsTheHoldingAtOnce() {
        GateLedger ledger = new GateLedger(true);
        EmbeddedChannel channel = connection(ledger);
        channel.writeOutbound(new RecipePacket(1));
        assertEquals(List.of(), sent(channel));
        ledger.hold(false); // the recipe sync is being switched off
        channel.writeOutbound(new RecipePacket(2));
        assertEquals(List.of(new RecipePacket(2)), sent(channel));
        assertTrue(ledger.owed(), "the packet held before is still owed, and is sent when the gate is taken out");
    }

    @Test
    void aHeldWriteStillCompletesForWhoeverWaitsOnIt() {
        EmbeddedChannel channel = connection(new GateLedger(true));
        ChannelFuture write = channel.writeAndFlush(new RecipePacket(1));
        assertTrue(write.isSuccess(), "a listener on the write must not wait for ever");
        // The server sends most packets with a void promise, which cannot be completed.
        channel.writeAndFlush(new RecipePacket(2), channel.voidPromise());
        channel.checkException();
        assertEquals(List.of(), sent(channel));
    }

    @Test
    void manyAnnouncedPacketsThatNeverArriveDoNotPileUp() {
        GateLedger ledger = new GateLedger(true);
        EmbeddedChannel channel = connection(ledger);
        RecipePacket last = null;
        for (int i = 0; i < 100; i++) {
            last = new RecipePacket(i);
            ledger.allow(last); // announced for a connection that never sends them
        }
        channel.writeOutbound(last);
        assertEquals(1, sent(channel).size(), "the newest still passes");
    }
}
