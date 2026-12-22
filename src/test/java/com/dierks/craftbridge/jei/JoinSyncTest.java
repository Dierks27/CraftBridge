package com.dierks.craftbridge.jei;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A join: the recipe sync goes out directly ahead of the first recipe packet, the one a client's
 * JEI starts on, and nothing that goes wrong with it may cost the client that packet (JEI would
 * never start). The handler is the one the plugin puts into the connection, on Netty's in-memory
 * channel.
 */
class JoinSyncTest {

    private record RecipePacket(int recipes) {
    }

    private record OtherPacket(String what) {
    }

    /** The sync as a packet. */
    private record Sync(String what) {
    }

    private static final byte[] SET = {1, 2, 3};

    private final AtomicBoolean seen = new AtomicBoolean();
    private final GateLedger ledger = GateLedger.forJoin(new Sync("set"), SET);
    private final EmbeddedChannel channel = TestConnection.open(new RecipeGateHandler(RecipePacket.class, ledger, seen));

    private static List<Object> sent(EmbeddedChannel channel) {
        List<Object> out = new ArrayList<>();
        for (Object packet; (packet = channel.readOutbound()) != null; ) {
            out.add(packet);
        }
        return out;
    }

    /** What the server sends as it puts a player into the world, as far as it matters here. */
    private void join() {
        channel.writeOutbound(new OtherPacket("login"), new OtherPacket("abilities"), new RecipePacket(1),
                new OtherPacket("recipe book"));
    }

    @Test
    void theSyncGoesOutDirectlyAheadOfTheRecipePacketOfTheJoin() {
        join();
        assertEquals(List.of(new OtherPacket("login"), new OtherPacket("abilities"), new Sync("set"),
                new RecipePacket(1), new OtherPacket("recipe book")), sent(channel));
        assertFalse(seen.get(), "the join is not a reason to send the recipes again");
        assertTrue(ledger.takeJoinedWith(SET.clone()), "so nothing more is needed when the channel is registered");
        assertFalse(ledger.takeJoinedWith(SET.clone()), "answered once: a later sync is a sync");
    }

    @Test
    void itIsSentOnce() {
        join();
        sent(channel);
        channel.writeOutbound(new RecipePacket(2));
        assertEquals(List.of(new RecipePacket(2)), sent(channel));
    }

    /** JEI drops the synced recipes on a recipe packet that no sync came before. */
    @Test
    void aRecipePacketAfterTheJoinMeansTheClientNeedsTheSyncAgain() {
        join();
        channel.writeOutbound(new RecipePacket(2));
        assertEquals(1, sent(channel).stream().filter(p -> p.equals(new RecipePacket(2))).count(), "not held: not watched");
        assertFalse(seen.get(), "nor reported");
        assertFalse(ledger.takeJoinedWith(SET));
    }

    @Test
    void recipesThatChangedSinceMeanTheClientNeedsTheSyncAgain() {
        join();
        assertFalse(ledger.takeJoinedWith(new byte[]{1, 2, 4}));
    }

    @Test
    void aClientThatHasNotBeenSentTheRecipePacketYetHasNotJoinedWithTheSync() {
        channel.writeOutbound(new OtherPacket("login"));
        assertFalse(ledger.takeJoinedWith(SET));
    }

    @Test
    void onceWatchedTheConnectionIsLikeAnyOtherWatchedOne() {
        join();
        sent(channel);
        ledger.takeJoinedWith(SET);
        ledger.hold(true);
        channel.writeOutbound(new RecipePacket(2));
        assertEquals(List.of(), sent(channel), "held");
        assertTrue(ledger.owed());
        assertTrue(seen.get());
        RecipePacket own = new RecipePacket(3);
        ledger.allow(own);
        channel.writeOutbound(own);
        assertEquals(List.of(own), sent(channel));
    }

    @Test
    void theRecipePacketIsSentWhateverHappensToTheSync() {
        for (RuntimeException thrown : new RuntimeException[]{null, new IllegalStateException("thrown")}) {
            GateLedger lost = GateLedger.forJoin(new Sync("cannot be sent"), SET);
            EmbeddedChannel connection = TestConnection.open(new ChannelOutboundHandlerAdapter() {
                @Override
                public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) throws Exception {
                    if (msg instanceof Sync) {
                        if (thrown != null) {
                            throw thrown;
                        }
                        promise.setFailure(new IllegalStateException("failed"));
                        return;
                    }
                    super.write(ctx, msg, promise);
                }
            }, new RecipeGateHandler(RecipePacket.class, lost, seen));
            connection.writeOutbound(new RecipePacket(1));
            assertEquals(List.of(new RecipePacket(1)), sent(connection));
            assertFalse(lost.takeJoinedWith(SET), "and the client is synced later, as before");
        }
    }

    @Test
    void onlyAFabricClientIsSentIt() {
        assertTrue(RecipeSyncFeature.isFabric("fabric"));
        assertTrue(RecipeSyncFeature.isFabric("Feather Fabric"));
        assertFalse(RecipeSyncFeature.isFabric("vanilla"));
        assertFalse(RecipeSyncFeature.isFabric("neoforge"));
        assertFalse(RecipeSyncFeature.isFabric("Geyser"));
        assertFalse(RecipeSyncFeature.isFabric(null));
    }
}
