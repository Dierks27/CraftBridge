package com.dierks.craftbridge.jei.nms;

import com.dierks.craftbridge.jei.GateLedger;
import com.dierks.craftbridge.jei.RecipeGateHandler;
import com.dierks.craftbridge.jei.RecipePacketGate;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPipeline;
import net.minecraft.network.HandlerNames;
import net.minecraft.network.protocol.game.ClientboundUpdateRecipesPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.crafting.RecipeManager;
import org.bukkit.craftbukkit.entity.CraftPlayer;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The {@link RecipePacketGate} on Paper: one small outbound handler in the player's Netty
 * pipeline, placed directly before {@code packet_handler} (the connection itself), which is where
 * a packet is still the packet object the server sent and not yet bytes.
 *
 * <p>Names this depends on, and where they were read: {@code ServerPlayer#connection}
 * ({@code ServerGamePacketListenerImpl}), its public final {@code connection}
 * ({@code net.minecraft.network.Connection}) and that class's public {@code channel};
 * {@code HandlerNames.PACKET_HANDLER}; {@code Connection#doSendPacket} hands the packet object
 * itself to {@code channel.write}/{@code writeAndFlush}. Paper 26.2 build 107 (source) and 26.3
 * build 277 (bytecode). If a build renames one, the constructor fails, one WARN is logged and
 * the recipe sync runs without the gate.
 *
 * <p>The handler itself is {@link RecipeGateHandler}, which knows nothing of the server; this class
 * finds the connection, puts the handler in and takes it out again.
 */
public final class PaperRecipePacketGate implements RecipePacketGate {

    private static final String NAME = "craftbridge_recipe_gate";
    /**
     * The longest {@link #releaseAll} waits for the network threads to catch up with the server
     * thread. Normally a few milliseconds; a second or so after a reload that changed a hundred
     * recipes. When it runs out the handlers are taken out anyway.
     */
    private static final long SETTLE_MS = 3000;

    /** Server thread only. */
    private final Map<UUID, Watch> watches = new HashMap<>();
    private final AtomicBoolean seen = new AtomicBoolean();

    private record Watch(Player player, Channel channel, RecipeGateHandler handler) {
    }

    /**
     * Looks up everything {@link #watch} reaches into, so that a Paper build which renamed or hid
     * any of it is found out here, once, at startup (the plugin logs it and runs without the
     * gate) and not player by player later.
     */
    public PaperRecipePacketGate() {
        try {
            Class<?> listener = ServerPlayer.class.getField("connection").getType();
            Class<?> connection = listener.getField("connection").getType();
            if (!Channel.class.isAssignableFrom(connection.getField("channel").getType())
                    || HandlerNames.PACKET_HANDLER == null) {
                throw new IllegalStateException("the connection's channel is not where it was");
            }
        } catch (NoSuchFieldException ex) {
            throw new IllegalStateException("no such field: " + ex.getMessage(), ex);
        }
    }

    @Override
    public boolean watch(Player player, boolean hold) {
        try {
            Channel channel = ((CraftPlayer) player).getHandle().connection.connection.channel;
            Watch current = watches.get(player.getUniqueId());
            if (current != null && current.channel() == channel && channel.pipeline().get(NAME) == current.handler()) {
                current.handler().ledger().hold(hold);
                return true;
            }
            if (current != null) {
                stop(current); // an earlier connection of the same player
            }
            ChannelPipeline pipeline = channel.pipeline();
            ChannelHandler stale = pipeline.get(NAME);
            if (stale != null) {
                pipeline.remove(stale); // left by an earlier load of this plugin
            }
            RecipeGateHandler handler = new RecipeGateHandler(ClientboundUpdateRecipesPacket.class, new GateLedger(hold), seen);
            pipeline.addBefore(HandlerNames.PACKET_HANDLER, NAME, handler);
            watches.put(player.getUniqueId(), new Watch(player, channel, handler));
            return true;
        } catch (RuntimeException | LinkageError ex) {
            // No such handler in the pipeline (the connection is closing), or a player that is
            // not a real connection. Unwatched means nothing is held for them.
            watches.remove(player.getUniqueId());
            return false;
        }
    }

    @Override
    public boolean watching(Player player) {
        return watches.containsKey(player.getUniqueId());
    }

    @Override
    public boolean holding(Player player) {
        Watch watch = watches.get(player.getUniqueId());
        return watch != null && watch.handler().ledger().holding();
    }

    @Override
    public void allow(Player player, Object packet) {
        Watch watch = watches.get(player.getUniqueId());
        if (watch != null) {
            watch.handler().ledger().allow(packet);
        }
    }

    @Override
    public boolean takeSeen() {
        return seen.getAndSet(false);
    }

    @Override
    public void release(Player player) {
        Watch watch = watches.remove(player.getUniqueId());
        if (watch != null) {
            stop(watch);
        }
    }

    @Override
    public void releaseAll() {
        List<Watch> all = List.copyOf(watches.values());
        watches.clear();
        // The plugin is being disabled, often in the middle of a reload: the plugins disabled just
        // before it have removed their recipes in this same tick, and most of those packets are
        // still on their way to the handlers. Taken out now, the handlers would let them through.
        RecipeGateHandler.awaitWritten(all.stream().map(Watch::channel).toList(), SETTLE_MS);
        for (Watch watch : all) {
            stop(watch);
        }
    }

    @Override
    public void forget(Player player) {
        Watch watch = watches.remove(player.getUniqueId());
        if (watch != null) {
            watch.handler().ledger().hold(false);
        }
    }

    /** Take the handler out and, if it held a packet back that was never made up for, send the recipes now. */
    private static void stop(Watch watch) {
        GateLedger ledger = watch.handler().ledger();
        ledger.hold(false); // from here on everything passes, whether or not the removal below works
        try {
            ChannelPipeline pipeline = watch.channel().pipeline();
            if (pipeline.get(NAME) == watch.handler()) {
                pipeline.remove(watch.handler());
            }
        } catch (RuntimeException ignored) {
            // The connection closed under us: there is no pipeline left to tidy.
        }
        if (!ledger.owed() || !watch.channel().isActive()) {
            return;
        }
        try {
            ServerPlayer handle = ((CraftPlayer) watch.player()).getHandle();
            if (handle.connection == null || handle.connection.connection.channel != watch.channel()) {
                return; // that connection is gone; a new one was sent the recipes when it joined
            }
            RecipeManager recipes = MinecraftServer.getServer().getRecipeManager();
            handle.connection.send(new ClientboundUpdateRecipesPacket(
                    recipes.getSynchronizedItemProperties(), recipes.getSynchronizedStonecutterRecipes()));
            handle.getRecipeBook().sendInitialRecipeBook(handle);
        } catch (RuntimeException | LinkageError ignored) {
            // Nothing more can be done from here; the player gets the recipes on their next join.
        }
    }
}
