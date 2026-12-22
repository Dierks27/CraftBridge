package com.dierks.craftbridge.jei;

import io.papermc.paper.connection.PlayerConfigurationConnection;
import org.bukkit.entity.Player;

/**
 * Stands in a JEI client's connection and sees every recipe packet the server sends it.
 *
 * <p>Why this exists: JEI on Fabric starts again, from nothing, on every recipe packet, which
 * takes it a quarter of a second or more, and Paper sends one to every player for each single
 * {@code Bukkit.addRecipe} and {@code Bukkit.removeRecipe}. A plugin that reloads a hundred
 * recipes one at a time therefore froze a JEI client for most of a minute (192 restarts in the
 * report that led here). JEI 26.3 also throws the synced recipes away on a recipe packet that was
 * not preceded by a sync, so the client ended up with none.
 *
 * <p>For a watched player a recipe packet that is not CraftBridge's own is noted
 * ({@link #takeSeen()}, which makes the recipe sync send the current set once things are quiet)
 * and, when asked to hold, not sent at all. The one packet CraftBridge sends after the sync
 * ({@link #allow}) passes, so the client restarts JEI once per burst, with the sync in hand.
 * Recipe book and tag packets are never touched, and players who are not watched (vanilla
 * clients, Bedrock players) get every packet as before.
 *
 * <p>It also puts the recipe sync in front of the recipe packet of a join ({@link #leadJoin}).
 *
 * <p>The implementation touches server internals and Netty and is loaded by name, so a Paper
 * build it does not fit costs only this: the plugin then runs without it.
 */
public interface RecipePacketGate {

    /**
     * Start watching this player's connection, or change whether its packets are held.
     *
     * @param hold true to hold back the server's own recipe packets, false to only note them
     * @return false when the connection could not be watched; nothing is held then
     */
    boolean watch(Player player, boolean hold);

    /**
     * This connection is about to enter the world: send it this payload directly ahead of the
     * first recipe packet the server sends it. That packet is part of the join, goes out before
     * any plugin is told of the player, and is the one a client's JEI starts on; with the sync
     * in front of it JEI starts with the server's recipes, instead of with the client's own and a
     * message that the server provides none.
     *
     * <p>Nothing is held back or put off, and the player is not watched before {@link #watch}.
     *
     * @return false when it could not be arranged; the join is then as it would be without
     */
    boolean leadJoin(PlayerConfigurationConnection connection, String channel, byte[] payload);

    /**
     * Whether {@link #leadJoin} got this very payload to this player and no recipe packet has
     * followed without a sync, so that they need no other. True at most once for a connection.
     */
    boolean joinedWith(Player player, byte[] payload);

    /** Whether this player's connection is being watched. */
    boolean watching(Player player);

    /** Whether the server's own recipe packets are being held back for this player right now. */
    boolean holding(Player player);

    /** The next time this very packet is sent to this player it passes. */
    void allow(Player player, Object packet);

    /** True once after a watched player was sent (or kept from) a recipe packet that was not CraftBridge's. */
    boolean takeSeen();

    /**
     * Stop watching this player. If a recipe packet was held back and never made up for, the
     * current recipes are sent now, so nobody is left without them.
     */
    void release(Player player);

    /**
     * {@link #release} for everyone, once every connection has caught up with what the server has
     * sent it so far: a packet sent a moment ago may not have reached the gate yet, and would
     * slip through as the gate is taken out. Waits briefly for that; meant for when the plugin
     * is disabled, not for the middle of a tick's work.
     */
    void releaseAll();

    /** The player left: drop what is kept for them. */
    void forget(Player player);
}
