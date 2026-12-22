package com.dierks.craftbridge.jei;

import com.dierks.craftbridge.CraftBridgePlugin;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.event.connection.PlayerConnectionValidateLoginEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRegisterChannelEvent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Make JEI on Fabric clients show the <em>server's</em> recipes.
 *
 * <p>JEI 26.2 gets its recipe list from Fabric API's recipe synchronisation
 * ({@code fabric-recipe-api-v1}): the server sends a {@code fabric:recipe_sync} payload —
 * a list of (serializer id, recipes encoded with that serializer's stream codec) — and
 * the Fabric client hands it to JEI through {@code ClientRecipeSynchronizedEvent}. On a
 * server that never sends it, JEI falls back to the recipe JSONs bundled with the
 * <em>client</em>, so custom recipes never appear. This feature speaks that protocol:
 * <ol>
 *   <li>register {@code fabric:recipe_sync} as an outgoing channel (Paper only delivers a
 *       plugin message to a client that announced the channel — Fabric clients with the
 *       recipe API do);</li>
 *   <li>on join, put the encoded recipe set directly in front of vanilla's
 *       {@code ClientboundUpdateRecipesPacket} ({@link JoinListener}), as a Fabric server
 *       does: JEI starts on that packet, and without the sync before it starts with the client's
 *       own recipes and says in chat that the server provides none. For a client this did not
 *       reach, send the set once its channel list is in and then the recipe packet again, which
 *       makes JEI start a second time;</li>
 *   <li>repeat for everyone whenever the server's recipe set changes, so JEI updates live —
 *       no rejoin, no {@code /jeiproxy handshake}. "Changes" is not only CraftBridge's own
 *       recipes: other plugins register theirs in their own {@code onEnable}, which can be
 *       after ours, and re-register them whenever they reload. So the snapshot is also rebuilt
 *       when the server finishes loading, and the recipe set is looked at every tick
 *       ({@link RecipeSyncEncoder#changeToken()}).</li>
 * </ol>
 *
 * <p><b>One send per burst.</b> A reload changes a hundred recipes in one tick. Nothing here
 * sends on a change: it asks {@link ClientRefresh}, which waits until the changes stop and then
 * has every client sent the current set once ({@link #flush}). The same happens when the server
 * sends a JEI client a recipe packet on its own ({@link RecipePacketGate}): JEI 26.3 drops its
 * synced recipes on a recipe packet that no sync came before, so every such packet has to be
 * followed by a sync and one more packet, or the client is left with the recipes bundled in its
 * own jar. With {@code jei.recipe-sync.coalesce-recipe-packets} (on unless config.yml says
 * otherwise) the server's own packets are held back for JEI clients instead, so a client's JEI
 * restarts once per burst rather than once per recipe.
 *
 * The payload must fit vanilla's 1 MiB custom-payload limit (Fabric's packet splitter is
 * Fabric-only); recipe types are dropped from the end of {@code jei.recipe-sync.types}
 * until it does.
 */
public final class RecipeSyncFeature implements CraftBridgePlugin.Feature, Listener {

    public static final String CHANNEL = "fabric:recipe_sync";
    /** Vanilla ClientboundCustomPayloadPacket.MAX_PAYLOAD_SIZE (and Bukkit's Messenger limit). */
    private static final int MAX_PAYLOAD = 1048576;

    /** A second look at the recipe set, in case the every-tick one is blind on some server build. */
    private static final long POLL_TICKS = 600L;

    private final CraftBridgePlugin plugin;
    private RecipeSyncEncoder encoder;
    private byte[] cachedPayload;
    private int cachedCount;
    private Map<String, Integer> cachedNamespaces = Map.of();
    /** The recipe set the payload was encoded from. */
    private SnapshotStamp snapshot = SnapshotStamp.NONE;
    /** The recipe set as the every-tick look last saw it. */
    private Object lastToken;
    private final Set<UUID> synced = new HashSet<>();
    /** Null when it could not be loaded on this server: recipe packets then go out as the server sends them. */
    private RecipePacketGate gate;
    private boolean holdPackets;
    private Listener joins;
    private int pollTask = -1;

    public RecipeSyncFeature(CraftBridgePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String name() {
        return "jei-recipe-sync";
    }

    @Override
    public void enable() {
        try {
            encoder = (RecipeSyncEncoder) Class.forName("com.dierks.craftbridge.jei.nms.PaperRecipeSyncEncoder")
                    .getDeclaredConstructor().newInstance();
            encodeNow();
        } catch (Throwable t) {
            plugin.getLogger().warning("JEI recipe sync disabled: the server-internals encoder failed to load on this Paper build ("
                    + t + "). JEI clients will only see the recipes bundled with their client.");
            encoder = null;
            return;
        }
        gate = plugin.recipeGate();
        holdPackets = plugin.config().jeiCoalesceRecipePackets();
        lastToken = token();
        plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, CHANNEL);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        joins = joinListener();
        plugin.clientRefresh().watcher(this::watch);
        plugin.clientRefresh().recipes(this::flush);
        plugin.getLogger().info("JEI recipe sync: " + describe() + " on " + CHANNEL
                + "; JEI clients get server recipes live" + (gate == null ? "."
                : holdPackets ? ", one recipe packet per burst of changes."
                : " (jei.recipe-sync.coalesce-recipe-packets is off: every recipe packet the server sends reaches them)."));
        warnAboutMissingPluginRecipes();
        pollTask = Bukkit.getScheduler().runTaskTimer(plugin, this::pollForChanges, POLL_TICKS, POLL_TICKS)
                .getTaskId();
        // Players already online (a /craftbridge reload): not sent here but with everything else
        // the reload changed, once. The reload has just removed and re-added CraftBridge's own
        // recipes, so a send is on its way anyway, and two would restart their JEI twice.
        // Their recipe packets are held already: the plugin started watching them before it
        // enabled any feature (CraftBridgePlugin#watchOnlineJeiClients), and this send is what
        // makes up for the packets held since.
        if (!Bukkit.getOnlinePlayers().isEmpty()) {
            plugin.clientRefresh().request(ClientRefresh.RECIPES);
        }
    }

    /**
     * Watch the connection of every player who takes the recipe sync, before they have been sent
     * one: the players who are online as the plugin is enabled. After the server's own
     * {@code /reload} that is a new plugin with a gate that watches nobody (the old one let
     * everyone go as it was disabled), and this plugin and those enabled after it go on to
     * register their recipes in the same tick, one recipe packet each to every player. Watched
     * only from the first sync, which comes after all of that, a JEI client got every one.
     *
     * <p>Must be followed by a request to {@link ClientRefresh}: {@link #flush} then sends each of
     * them the sync and the one recipe packet that makes up for those held, and lets go of anyone
     * it does not send to.
     *
     * @return how many are watched
     */
    public static int watchListening(RecipePacketGate gate, Iterable<? extends Player> online, boolean hold) {
        int n = 0;
        for (Player player : online) {
            if (player.getListeningPluginChannels().contains(CHANNEL) && gate.watch(player, hold)) {
                n++;
            }
        }
        return n;
    }

    /** Null when it cannot be had on this Paper build: clients are then synced once they are in the world. */
    private Listener joinListener() {
        try {
            Listener listener = new JoinListener();
            plugin.getServer().getPluginManager().registerEvents(listener, plugin);
            return listener;
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().warning("JEI recipe sync: cannot be sent as part of the join on this Paper build ("
                    + ex + "); JEI starts twice on a join instead.");
            return null;
        }
    }

    @Override
    public void disable() {
        if (pollTask != -1) {
            Bukkit.getScheduler().cancelTask(pollTask);
            pollTask = -1;
        }
        plugin.clientRefresh().watcher(null);
        plugin.clientRefresh().recipes(null);
        HandlerList.unregisterAll(this);
        if (joins != null) {
            HandlerList.unregisterAll(joins);
            joins = null;
        }
        plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin, CHANNEL);
        synced.clear();
        cachedPayload = null;
        // The gate stays where it is: it belongs to the plugin. A /craftbridge reload goes on to
        // remove and re-add CraftBridge's own recipes, and those packets are held like any
        // other until the rebuilt feature syncs everyone. The plugin releases it when no recipe
        // sync comes back (CraftBridgePlugin#settleRecipeGate) and when it is disabled.
    }

    public boolean isActive() {
        return encoder != null && cachedPayload != null;
    }

    /**
     * Puts the sync into the join itself. A listener of its own: should a Paper build change the
     * event it needs, the server refuses this one listener and the rest of the feature works on.
     *
     * <p>The event is the last thing said about a client that is through configuration. In the
     * same call the server then puts its player into the world: the login packet, the recipe
     * packet JEI starts on, and only after that the join event.
     *
     * <p>A client says which channels it takes only once it is in the world, too late for this.
     * What it has said by now is its brand, and a Fabric client says so. One without the recipe
     * API ignores a payload it does not know, as any client does. Everyone else is left alone, and
     * whoever turns out to take the sync without having been sent it here gets it when they
     * register the channel.
     */
    private final class JoinListener implements Listener {

        @EventHandler(priority = EventPriority.MONITOR)
        public void onEnteringWorld(PlayerConnectionValidateLoginEvent event) {
            // The event also comes once before configuration, with another kind of connection.
            if (gate != null && isActive() && event.isAllowed()
                    && event.getConnection() instanceof PlayerConfigurationConnection connection
                    && isFabric(connection.getClientBrandName())) {
                refreshIfStale();
                gate.leadJoin(connection, CHANNEL, cachedPayload);
            }
        }
    }

    /** Whether a client that calls itself this runs on Fabric. */
    static boolean isFabric(String brand) {
        return brand != null && brand.toLowerCase(Locale.ROOT).contains("fabric");
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        // The client's minecraft:register usually arrives before the join event, but give
        // it a tick; PlayerRegisterChannelEvent covers the late case. Always send the
        // current recipe set, never whatever was encoded when the plugin started.
        Bukkit.getScheduler().runTask(plugin, () -> {
            refreshIfStale();
            syncIfListening(event.getPlayer(), false);
        });
        // The client's minecraft:register can lag the join by a few ticks, more through a
        // proxy, so only complain once it has clearly not arrived.
        Bukkit.getScheduler().runTaskLater(plugin, () -> reportIfNotSynced(event.getPlayer()), 100L);
    }

    /**
     * Every plugin has enabled by the time this fires, so any recipe another plugin
     * registered in its own {@code onEnable} is in the set now (this is also what a
     * {@code /reload} fires).
     */
    @EventHandler
    public void onServerLoad(org.bukkit.event.server.ServerLoadEvent event) {
        if (!isActive()) {
            return;
        }
        refreshIfStale();
        plugin.getLogger().info("JEI recipe sync: server finished loading, snapshot is " + describe() + ".");
        warnAboutMissingPluginRecipes();
        // Players are online here only after a /reload, and then every plugin has just registered
        // its recipes again: one send for all of that, when it is over.
        if (!Bukkit.getOnlinePlayers().isEmpty()) {
            plugin.clientRefresh().request(ClientRefresh.RECIPES);
        }
    }

    @EventHandler
    public void onRegisterChannel(PlayerRegisterChannelEvent event) {
        if (CHANNEL.equals(event.getChannel())) {
            refreshIfStale();
            syncIfListening(event.getPlayer(), false);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        synced.remove(event.getPlayer().getUniqueId());
        if (gate != null) {
            gate.forget(event.getPlayer());
        }
    }

    /**
     * Every tick: has the recipe set changed, or was a JEI client sent a recipe packet that was
     * not ours? Either way the clients need the current sync again, once the burst is over.
     * This costs two field reads; the work is done in {@link #flush}.
     */
    private void watch() {
        if (encoder == null) {
            return;
        }
        Object token = token();
        boolean changed = token != lastToken;
        lastToken = token;
        if (gate != null && gate.takeSeen()) {
            changed = true;
        }
        if (changed) {
            plugin.clientRefresh().request(ClientRefresh.RECIPES);
        }
    }

    /**
     * The burst of changes is over ({@link ClientRefresh}): bring the payload up to date if the
     * recipes changed, and send every JEI client the sync and one recipe packet. Sent even when
     * nothing needed re-encoding, and even when re-encoding failed: this also runs because a
     * client was sent a recipe packet with no sync before it, and a JEI 26.3 client has dropped
     * its synced recipes on that packet.
     */
    private void flush() {
        if (!isActive()) {
            return;
        }
        if (Bukkit.getOnlinePlayers().isEmpty()) {
            return; // nobody to tell; whoever joins next is sent the set as it is then
        }
        boolean reencoded = refreshIfStale();
        int n = pushToEveryone();
        // A watched player who was not sent the sync (their client stopped listening) is still
        // owed the recipe packet that was held back.
        if (gate != null) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (!synced.contains(player.getUniqueId()) && gate.watching(player)) {
                    gate.release(player);
                }
            }
        }
        if (n > 0 || reencoded) {
            plugin.getLogger().info("JEI recipe sync: " + (reencoded ? "the recipes changed" : "the server re-sent its recipes")
                    + "; sent " + describe() + " to " + n + " JEI client(s), once.");
        }
    }

    private Object token() {
        try {
            return encoder.changeToken();
        } catch (RuntimeException | LinkageError ex) {
            return null;
        }
    }

    /** Force a resend to everyone with the snapshot as it stands. Returns how many got it. */
    public int pushToEveryone() {
        synced.clear();
        int n = 0;
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (syncIfListening(player, true)) {
                n++;
            }
        }
        return n;
    }

    /** {@code /craftbridge jei resync}: rebuild the snapshot from scratch and push it. */
    public int resyncNow() {
        if (!isActive()) {
            return 0;
        }
        encode("manual resync");
        return pushToEveryone();
    }

    /**
     * Re-encode when the server's recipe set no longer matches the snapshot — the cheap way
     * to notice that another plugin (or a datapack reload) added or removed recipes.
     */
    private boolean refreshIfStale() {
        if (encoder == null) {
            return false;
        }
        int live;
        try {
            live = encoder.liveRecipeCount();
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
        if (cachedPayload != null && !snapshot.stale(live, token())) {
            return false;
        }
        return encode(snapshot.count() == live
                ? "recipe set changed (rebuilt on the server, " + live + " as before)"
                : "recipe set changed (" + snapshot.count() + " -> " + live + " on the server)");
    }

    private void pollForChanges() {
        if (!isActive() || Bukkit.getOnlinePlayers().isEmpty()) {
            return;
        }
        // Not sent from here: asked for like every other change, so that this and the every-tick
        // look noticing the same change make one send between them.
        if (cachedPayload == null || stale()) {
            plugin.clientRefresh().request(ClientRefresh.RECIPES);
        }
    }

    /** Whether the server's recipes are no longer the ones the payload was encoded from. */
    private boolean stale() {
        try {
            return snapshot.stale(encoder.liveRecipeCount(), token());
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    /** Re-encode, keeping the previous payload if encoding fails. */
    private boolean encode(String why) {
        try {
            encodeNow();
            plugin.debug("JEI recipe sync: re-encoded (" + why + "): " + describe());
            return true;
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().warning("JEI recipe sync: re-encoding failed (" + ex
                    + "); clients keep the previous set.");
            return false;
        }
    }

    /** One line for the log and for {@code /craftbridge jei}. */
    public String describe() {
        if (cachedPayload == null) {
            return "no snapshot";
        }
        StringBuilder sb = new StringBuilder();
        sb.append(cachedCount).append(" recipe(s), ").append(cachedPayload.length / 1024).append(" KiB");
        if (!cachedNamespaces.isEmpty()) {
            sb.append(" [");
            boolean first = true;
            for (Map.Entry<String, Integer> e : cachedNamespaces.entrySet()) {
                if (!first) {
                    sb.append(", ");
                }
                sb.append(e.getKey()).append('=').append(e.getValue());
                first = false;
            }
            sb.append(']');
        }
        return sb.toString();
    }

    /**
     * {@code /craftbridge jei dump <key>}: the live recipe next to the same recipe after an
     * encode/decode round trip, so what the wire does to an ingredient is a fact rather than
     * a theory.
     */
    public List<String> dump(String recipeKey) {
        List<String> out = new ArrayList<>();
        org.bukkit.NamespacedKey key = org.bukkit.NamespacedKey.fromString(recipeKey);
        org.bukkit.inventory.Recipe live = key == null ? null : Bukkit.getRecipe(key);
        if (live == null) {
            out.add("No recipe '" + recipeKey + "' on this server.");
            return out;
        }
        out.addAll(RecipeDump.describe("on the server", live));
        if (!isActive()) {
            out.add("Recipe sync is not active, so there is nothing to round-trip.");
            return out;
        }
        RecipeSyncEncoder.RoundTrip trip = encoder.roundTrip(recipeKey);
        if (trip.error() != null) {
            out.add("round trip FAILED: " + trip.error());
            out.add("A recipe that cannot be encoded is left out of the payload entirely.");
            return out;
        }
        out.add("wire size: " + trip.bytes() + " bytes");
        out.addAll(RecipeDump.describe("as the client receives it", trip.decoded()));
        return out;
    }

    public int syncedPlayerCount() {
        return synced.size();
    }

    /**
     * Cross-check the payload against what the Bukkit API says the server has: every
     * crafting recipe a plugin registered should be in there. If one is not, say so loudly
     * with the namespace, because that is exactly the "my recipe never shows in JEI" bug.
     */
    private void warnAboutMissingPluginRecipes() {
        if (!isActive()) {
            return;
        }
        Map<String, Integer> live = new java.util.LinkedHashMap<>();
        try {
            java.util.Iterator<org.bukkit.inventory.Recipe> it = Bukkit.recipeIterator();
            while (it.hasNext()) {
                org.bukkit.inventory.Recipe recipe;
                try {
                    recipe = it.next();
                } catch (RuntimeException ex) {
                    continue;
                }
                if (!(recipe instanceof org.bukkit.inventory.ShapedRecipe)
                        && !(recipe instanceof org.bukkit.inventory.ShapelessRecipe)) {
                    continue; // only the crafting types the payload carries
                }
                if (recipe instanceof org.bukkit.Keyed keyed
                        && !"minecraft".equals(keyed.getKey().getNamespace())) {
                    live.merge(keyed.getKey().getNamespace(), 1, Integer::sum);
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            return;
        }
        for (Map.Entry<String, Integer> e : live.entrySet()) {
            int encoded = cachedNamespaces.getOrDefault(e.getKey(), 0);
            if (encoded < e.getValue()) {
                plugin.getLogger().warning("JEI recipe sync: " + e.getKey() + " has " + e.getValue()
                        + " crafting recipe(s) on the server but only " + encoded
                        + " made it into the payload; those will not show in JEI."
                        + " Check jei.recipe-sync.types covers their recipe type.");
            }
        }
        if (!live.isEmpty()) {
            plugin.debug("JEI recipe sync: plugin crafting recipes on the server: " + live);
        }
    }

    /**
     * @param again send it even to a client that joined with exactly this sync
     */
    private boolean syncIfListening(Player player, boolean again) {
        if (!isActive() || !player.isOnline() || synced.contains(player.getUniqueId())
                || !player.getListeningPluginChannels().contains(CHANNEL)) {
            return false;
        }
        if (gate != null && gate.joinedWith(player, cachedPayload) && !again) {
            // Their JEI started with this set as they joined. A second send would only start it again.
            gate.watch(player, holdPackets);
            synced.add(player.getUniqueId());
            plugin.getLogger().info("JEI recipe sync: " + player.getName() + " joined with it on " + CHANNEL
                    + " (" + describe() + ")");
            return true;
        }
        // The sync first, then the one recipe packet that makes JEI start again and use it. With
        // the gate that packet is announced, so it passes while the server's own are held back.
        boolean watched = gate != null && gate.watch(player, holdPackets);
        player.sendPluginMessage(plugin, CHANNEL, cachedPayload);
        try {
            encoder.resendRecipes(player, watched ? packet -> gate.allow(player, packet) : null);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("JEI recipe sync: could not re-send vanilla recipes to " + player.getName() + " (" + ex + ")");
        }
        synced.add(player.getUniqueId());
        // At INFO on purpose: this one line is the difference between "the payload went out"
        // and "the client never announced the channel", which is otherwise invisible.
        plugin.getLogger().info("JEI recipe sync: sent to " + player.getName() + " on " + CHANNEL
                + " (" + describe() + ")");
        return true;
    }

    /**
     * A few seconds after joining, say something if this player still has not been sent the
     * payload. A client that speaks JEI's own channels but not ours is the interesting case —
     * that is a JEI on a loader whose recipe sync is not {@code fabric:recipe_sync} (a
     * NeoForge client, say), and one line naming the channels it did register turns the next
     * mismatch into a diagnosis instead of a testing session.
     */
    private void reportIfNotSynced(Player player) {
        if (!isActive() || !player.isOnline() || synced.contains(player.getUniqueId())) {
            return;
        }
        Set<String> channels = new java.util.TreeSet<>(player.getListeningPluginChannels());
        boolean looksLikeJei = channels.stream().anyMatch(c -> c.startsWith("jei:"));
        String message = "JEI recipe sync: nothing sent to " + player.getName() + " — the client did not"
                + " register " + CHANNEL + ". Channels it did register: " + channels;
        if (looksLikeJei) {
            plugin.getLogger().warning(message + " (it speaks JEI's own channels, so this is a JEI"
                    + " client whose recipe sync uses a different channel — recipe sync needs a Fabric client.)");
        } else {
            plugin.debug(message);
        }
    }

    /** Encode with the configured type list, dropping types from the end until the payload fits. */
    private void encodeNow() {
        List<String> types = new ArrayList<>(new LinkedHashSet<>(plugin.config().jeiRecipeSyncTypes()));
        while (true) {
            Set<String> allowed = types.isEmpty() ? null : new LinkedHashSet<>(types);
            RecipeSyncEncoder.Encoded encoded = encoder.encode(allowed);
            for (String problem : encoded.problems()) {
                plugin.getLogger().warning("JEI recipe sync: left out " + problem
                        + " — it does not survive the wire, and one bad recipe makes the client"
                        + " discard the whole payload.");
            }
            if (encoded.bytes().length <= MAX_PAYLOAD) {
                cachedPayload = encoded.bytes();
                cachedCount = encoded.recipeCount();
                cachedNamespaces = encoded.byNamespace() == null ? Map.of() : encoded.byNamespace();
                try {
                    snapshot = new SnapshotStamp(encoder.liveRecipeCount(), token());
                } catch (RuntimeException | LinkageError ex) {
                    snapshot = SnapshotStamp.NONE;
                }
                return;
            }
            if (types.isEmpty()) {
                throw new IllegalStateException("even the full type list is above 1 MiB and there is nothing left to drop");
            }
            String dropped = types.removeLast();
            plugin.getLogger().warning("JEI recipe sync: payload is " + encoded.bytes().length
                    + " bytes, above the 1 MiB custom-payload limit; dropping recipe type " + dropped + ".");
            if (types.isEmpty()) {
                throw new IllegalStateException("payload does not fit even after dropping every recipe type");
            }
        }
    }
}
