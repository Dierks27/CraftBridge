package com.dierks.craftbridge.jei;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.DefaultEventLoopGroup;
import io.netty.channel.local.LocalChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Taking the gate out of a connection, with a network thread of its own as on a server: the
 * test's thread is the server thread, which only hands packets over, and the connection's thread
 * runs them through the pipeline when it gets to them.
 *
 * <p>Found on a live server: on the server's own {@code /reload} the plugin disabled just before
 * CraftBridge removed its recipes, about a hundred recipe packets in one tick. CraftBridge was
 * disabled next and took its handlers out while more than half of those packets had not reached
 * them yet, and all of those went to the client.
 */
class GateReleaseTest {

    private record RecipePacket(int id) {
    }

    /** What got past the gate. Nothing goes further: the connection leads nowhere. */
    private static final class Wire extends ChannelOutboundHandlerAdapter {
        final List<Object> passed = new CopyOnWriteArrayList<>();

        @Override
        public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
            passed.add(msg);
            promise.trySuccess();
        }
    }

    private DefaultEventLoopGroup network;
    private Channel connection;
    private final Wire wire = new Wire();
    private final GateLedger ledger = new GateLedger(true);
    private final RecipeGateHandler gate = new RecipeGateHandler(RecipePacket.class, ledger, new AtomicBoolean());
    /** Held by the network thread while it is busy with something sent earlier. */
    private final CountDownLatch busy = new CountDownLatch(1);

    @BeforeEach
    void connect() throws InterruptedException {
        TestConnection.quietNetty();
        network = new DefaultEventLoopGroup(1);
        connection = new LocalChannel();
        connection.pipeline().addLast(wire, gate); // outbound: the gate first, then the wire
        network.register(connection).sync();
    }

    @AfterEach
    void close() throws InterruptedException {
        busy.countDown();
        network.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).sync();
    }

    /** One tick of a plugin taking its recipes out, sent while the network thread is still busy. */
    private void aReloadsPacketsAreOnTheirWay() {
        connection.eventLoop().execute(() -> {
            try {
                busy.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        for (int i = 0; i < 100; i++) {
            connection.write(new RecipePacket(i));
        }
    }

    /** What PaperRecipePacketGate#stop does. */
    private void takeTheGateOut() {
        ledger.hold(false);
        connection.pipeline().remove(gate);
    }

    @Test
    void theGateIsTakenOutOnlyOnceThePacketsAlreadySentHaveReachedIt() {
        aReloadsPacketsAreOnTheirWay();
        Thread networkGetsToThem = new Thread(busy::countDown);
        networkGetsToThem.start();

        assertTrue(RecipeGateHandler.awaitWritten(List.of(connection), 10_000));
        takeTheGateOut();

        assertEquals(List.of(), wire.passed, "all hundred were held");
        assertTrue(ledger.owed(), "so the one packet that makes up for them is sent");
    }

    @Test
    void takenOutAtOnceItLetsEveryPacketStillOnItsWayThrough() {
        aReloadsPacketsAreOnTheirWay();
        takeTheGateOut(); // no waiting: what releaseAll did before
        busy.countDown();
        assertTrue(RecipeGateHandler.awaitWritten(List.of(connection), 10_000));

        assertEquals(100, wire.passed.size(), "a hundred JEI restarts");
        assertFalse(ledger.owed(), "and nothing known to make up for");
    }

    @Test
    void aNetworkThreadThatDoesNotGetThereInTimeIsNotWaitedForForEver() {
        aReloadsPacketsAreOnTheirWay(); // and it stays busy
        assertFalse(RecipeGateHandler.awaitWritten(List.of(connection), 50));
    }

    @Test
    void aConnectionWithNothingOnItsWayCostsNoWait() {
        assertTrue(RecipeGateHandler.awaitWritten(List.of(connection), 10_000));
        assertTrue(RecipeGateHandler.awaitWritten(List.of(), 0), "and nobody to wait for is done at once");
    }
}
