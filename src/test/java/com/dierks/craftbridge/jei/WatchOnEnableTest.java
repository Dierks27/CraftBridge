package com.dierks.craftbridge.jei;

import io.netty.channel.embedded.EmbeddedChannel;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The server's own {@code /reload} with a JEI client online. The plugin that comes back is a
 * new one whose gate watches nobody, and the plugins enabled after it register their recipes in
 * the same tick, a recipe packet each. Those are held only if the plugin starts watching the
 * clients that are online as it is enabled ({@link RecipeSyncFeature#watchListening}), and not
 * at the recipe sync's first send to them, which comes after all of that.
 *
 * <p>The players are stand-ins that answer the two questions asked of them; the connections are
 * Netty's in-memory channel with the plugin's own handler in them.
 */
class WatchOnEnableTest {

    private record RecipePacket(int id) {
    }

    private record Payload(String channel) {
    }

    /** A player who answers for their id, their name and the channels their client registered. */
    private static Player player(String name, String... channels) {
        UUID id = UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Set<String> listening = Set.of(channels);
        return (Player) Proxy.newProxyInstance(Player.class.getClassLoader(), new Class<?>[]{Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> id;
                    case "getName", "toString" -> name;
                    case "getListeningPluginChannels" -> listening;
                    case "hashCode" -> id.hashCode();
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    /** What the gate on Paper does, over in-memory connections: the same handler, put in on {@link #watch}. */
    private static final class Gate implements RecipePacketGate {
        final Map<UUID, EmbeddedChannel> connections = new HashMap<>();
        final Map<UUID, RecipeGateHandler> watches = new HashMap<>();
        final AtomicBoolean seen = new AtomicBoolean();

        EmbeddedChannel connect(Player player) {
            EmbeddedChannel channel = TestConnection.open();
            connections.put(player.getUniqueId(), channel);
            return channel;
        }

        @Override
        public boolean watch(Player player, boolean hold) {
            RecipeGateHandler current = watches.get(player.getUniqueId());
            if (current != null) {
                current.ledger().hold(hold);
                return true;
            }
            EmbeddedChannel channel = connections.get(player.getUniqueId());
            if (channel == null) {
                return false;
            }
            RecipeGateHandler handler = new RecipeGateHandler(RecipePacket.class, new GateLedger(hold), seen);
            channel.pipeline().addLast(handler);
            watches.put(player.getUniqueId(), handler);
            return true;
        }

        @Override
        public boolean leadJoin(io.papermc.paper.connection.PlayerConfigurationConnection connection, String channel,
                                byte[] payload) {
            throw new UnsupportedOperationException(); // nobody joins here
        }

        @Override
        public boolean joinedWith(Player player, byte[] payload) {
            return false;
        }

        @Override
        public boolean watching(Player player) {
            return watches.containsKey(player.getUniqueId());
        }

        @Override
        public boolean holding(Player player) {
            RecipeGateHandler handler = watches.get(player.getUniqueId());
            return handler != null && handler.ledger().holding();
        }

        @Override
        public void allow(Player player, Object packet) {
            watches.get(player.getUniqueId()).ledger().allow(packet);
        }

        @Override
        public boolean takeSeen() {
            return seen.getAndSet(false);
        }

        @Override
        public void release(Player player) {
            RecipeGateHandler handler = watches.remove(player.getUniqueId());
            if (handler != null) {
                connections.get(player.getUniqueId()).pipeline().remove(handler);
            }
        }

        @Override
        public void releaseAll() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void forget(Player player) {
            watches.remove(player.getUniqueId());
        }
    }

    private static List<Object> reached(EmbeddedChannel channel) {
        List<Object> out = new ArrayList<>();
        for (Object packet; (packet = channel.readOutbound()) != null; ) {
            out.add(packet);
        }
        return out;
    }

    private final Player jei = player("JeiOnFabric", "fabric:recipe_sync", "jei:channel", "craftbridge:hello");
    private final Player modOnly = player("ModOnNeoForge", "craftbridge:hello", "jei:channel");
    private final Player vanilla = player("Vanilla");
    private final Gate gate = new Gate(); // the plugin has just been enabled: it watches nobody
    private final EmbeddedChannel jeiConnection = gate.connect(jei);
    private final EmbeddedChannel modOnlyConnection = gate.connect(modOnly);
    private final EmbeddedChannel vanillaConnection = gate.connect(vanilla);
    private final List<EmbeddedChannel> everyone = List.of(jeiConnection, modOnlyConnection, vanillaConnection);
    private final ClientRefresh refresh = new ClientRefresh((doing, ex) -> {
        throw new AssertionError(doing, ex);
    });

    /** The plugins enabled after CraftBridge: one recipe at a time, and the server tells every player each time. */
    private void otherPluginsRegisterTheirRecipes(int recipes) {
        for (int i = 0; i < recipes; i++) {
            for (EmbeddedChannel connection : everyone) {
                connection.writeOutbound(new RecipePacket(i));
            }
        }
    }

    /** RecipeSyncFeature#watch and #flush, for the one client that takes the sync. */
    private void recipeSyncIsUp() {
        refresh.watcher(() -> {
            if (gate.takeSeen()) {
                refresh.request(ClientRefresh.RECIPES);
            }
        });
        refresh.recipes(() -> {
            gate.watch(jei, true);
            RecipePacket own = new RecipePacket(-1);
            gate.allow(jei, own);
            jeiConnection.writeOutbound(new Payload(RecipeSyncFeature.CHANNEL), own);
        });
    }

    @Test
    void aServerReloadIsOneSyncAndOneRecipePacketForAJeiClientThatWasOnlineThroughIt() {
        recipeSyncIsUp();
        // CraftBridgePlugin#onEnable with players online, before any feature is enabled.
        assertEquals(1, RecipeSyncFeature.watchListening(gate, List.of(jei, modOnly, vanilla), true),
                "only the client that takes the recipe sync");
        refresh.request(ClientRefresh.RECIPES);

        otherPluginsRegisterTheirRecipes(100); // still the tick of the reload
        assertEquals(List.of(), reached(jeiConnection), "held from the moment the plugin is enabled");
        for (int tick = 0; tick < 100; tick++) {
            refresh.tick();
        }

        assertEquals(List.of(new Payload(RecipeSyncFeature.CHANNEL), new RecipePacket(-1)), reached(jeiConnection),
                "the sync, then the one recipe packet its JEI restarts on");
        assertFalse(gate.watches.get(jei.getUniqueId()).ledger().owed(), "what was held is made up for");
        assertEquals(100, reached(vanillaConnection).size(), "a vanilla client gets every packet, as ever");
        assertEquals(100, reached(modOnlyConnection).size(), "and so does a client that does not take the sync");
        assertFalse(gate.watching(vanilla));
        assertFalse(gate.watching(modOnly));
    }

    /** What happened before: watched only from the first send, which comes after every plugin has enabled. */
    @Test
    void withoutWatchingAtEnableEveryOneOfThosePacketsReachesTheJeiClient() {
        recipeSyncIsUp();
        refresh.request(ClientRefresh.RECIPES);
        otherPluginsRegisterTheirRecipes(100);
        for (int tick = 0; tick < 100; tick++) {
            refresh.tick();
        }
        List<Object> got = reached(jeiConnection);
        assertEquals(102, got.size(), "a hundred JEI restarts, then the sync and one more");
        assertEquals(new Payload(RecipeSyncFeature.CHANNEL), got.get(100));
    }

    @Test
    void withHoldingSwitchedOffTheClientsAreWatchedButNothingIsHeld() {
        assertEquals(1, RecipeSyncFeature.watchListening(gate, List.of(jei, vanilla), false));
        assertTrue(gate.watching(jei));
        assertFalse(gate.holding(jei));
        otherPluginsRegisterTheirRecipes(3);
        assertEquals(3, reached(jeiConnection).size());
        assertTrue(gate.takeSeen(), "seen, so the sync follows the last of them");
    }

    @Test
    void aClientWhoseConnectionCannotBeWatchedIsNotCounted() {
        Player gone = player("ClosingConnection", "fabric:recipe_sync"); // the gate has no connection for them
        assertEquals(0, RecipeSyncFeature.watchListening(gate, List.of(gone), true));
        assertFalse(gate.watching(gone));
    }
}
