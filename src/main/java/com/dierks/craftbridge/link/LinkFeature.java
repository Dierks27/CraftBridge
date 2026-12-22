package com.dierks.craftbridge.link;

import com.dierks.craftbridge.CraftBridgePlugin;
import com.dierks.craftbridge.items.CustomItemRegistry;
import com.dierks.craftbridge.pack.ResourcePackFeature;
import com.dierks.craftbridge.recipes.CustomRecipe;
import com.dierks.craftbridge.recipes.RecipeFeature;
import com.dierks.craftbridge.sort.SortFeature;
import com.dierks.craftbridge.util.Items;
import com.dierks.craftbridge.util.Text;
import com.dierks.craftbridge.workbench.BlockKind;
import com.dierks.craftbridge.workbench.ComboChestMenu;
import com.dierks.craftbridge.workbench.LinkedSession;
import com.dierks.craftbridge.workbench.PullPlanner;
import com.dierks.craftbridge.workbench.StoragePull;
import com.dierks.craftbridge.workbench.StorageScanner;
import com.dierks.craftbridge.workbench.WorkbenchFeature;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.inventory.CraftingInventory;
import org.bukkit.inventory.CraftingRecipe;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.plugin.messaging.Messenger;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The server half of the link to the CraftBridge-Client mod.
 *
 * <p>A server can only show JEI as much storage as fits in the 36 slots of the open crafting
 * menu, because that is where JEI looks. This feature removes that ceiling for players who
 * have the mod: it sends them what is in range directly, turns their phantom slots off
 * (they no longer need faked items), and fills the grid for them when they press JEI's [+].
 *
 * <p><b>The client is not trusted with anything.</b> Its request names a recipe and, for a
 * display with no registered recipe, what each slot would accept. Everything else — what the
 * player is carrying, what is in the chests, whether they may open those chests, how much may
 * be taken — is the server's own reading, done here at the moment of the request. The worst a
 * modified client can do is ask for a recipe it could have asked for by clicking.
 *
 * <p>Players without the mod are untouched: no hello arrives, nothing is sent to them, and
 * their phantom slots and {@code jei:recipe_transfer} path work exactly as before.
 */
public final class LinkFeature implements CraftBridgePlugin.Feature, PluginMessageListener, Listener {

    /** How often a live session's storage is re-read and any change sent on. */
    private static final int PUSH_TICKS = 20;
    /** Encoded item blobs are the same bytes every time; keep the recent ones rather than re-encoding. */
    private static final int BLOB_CACHE_LIMIT = 4096;
    /** How long after a resource pack answer the items are sent again: other plugins hear it first. */
    private static final int PACK_RESEND_TICKS = 20;

    private static final List<String> INCOMING = List.of(LinkProtocol.CHANNEL_HELLO, LinkProtocol.CHANNEL_RESYNC,
            LinkProtocol.CHANNEL_STORAGE_ACK, LinkProtocol.CHANNEL_PULL_REQUEST,
            LinkProtocol.CHANNEL_TRANSFER_REQUEST, LinkProtocol.CHANNEL_SORT_REQUEST);
    private static final List<String> OUTGOING = List.of(LinkProtocol.CHANNEL_HELLO, LinkProtocol.CHANNEL_STORAGE,
            LinkProtocol.CHANNEL_TRANSFER_RESULT, LinkProtocol.CHANNEL_SESSION_END,
            LinkProtocol.CHANNEL_ITEM_CATALOG, LinkProtocol.CHANNEL_RECIPES);

    private final CraftBridgePlugin plugin;
    private final Map<UUID, Linked> linked = new HashMap<>();
    /**
     * What a client was sent ahead of recipe packets ({@link #catalogsAheadOfRecipePackets}); the
     * send that ends the same burst of changes skips an identical one.
     */
    private final Map<UUID, List<byte[]>> sentAhead = new HashMap<>();

    /** Why a catalog is being sent, which decides whether an identical one may be skipped. */
    private enum Timing { NOW, AHEAD_OF_RECIPE_PACKETS, END_OF_BURST }

    private record Outgoing(String channel, byte[] payload) {
    }
    /** Per-player message budgets; kept for players who have not (yet) said hello too. */
    private final Map<UUID, InboundGuard> guards = new HashMap<>();
    /**
     * Players with a Combo Chest open. Its terminal GUI stays as it is for everyone; a player
     * with the mod also gets the storage panel beside it, fed by the same snapshot, delta and
     * pull messages as a Linked Workbench, over the Combo Chest's own sources.
     */
    private final Map<UUID, ComboView> combos = new HashMap<>();
    /** Players already told this session that their mod speaks another protocol version. */
    private final java.util.Set<UUID> toldMismatch = new java.util.HashSet<>();
    private final Map<ItemStack, byte[]> blobCache = new LinkedHashMap<>();
    private ItemBlobs blobs;
    /** Builds each player's item catalog and recipes; null until enabled. */
    private JeiDisplays displays;
    /** Players whose items are about to be sent again because their client answered a resource pack. */
    private final java.util.Set<UUID> packResends = new java.util.HashSet<>();
    /** Null when the menu ids could not be read: middle-click sorting is then never offered. */
    private MenuIds menus;
    private int task = -1;

    /** An open Combo Chest: its menu (which knows its sources) and the view it opened in. */
    private record ComboView(ComboChestMenu menu, InventoryView view) {
    }

    /** One player who has the mod and has said hello. */
    private static final class Linked {
        final String modVersion;
        final SnapshotTracker sent = new SnapshotTracker();
        boolean sessionOpen;
        /**
         * Set once the client has confirmed it received a snapshot <em>and is showing it</em>.
         * Until then the player keeps their phantom slots: a handshake only proves the mod is
         * loaded, and a mod that cannot display what it was sent must leave the player with
         * the server's own view rather than with nothing at all.
         */
        boolean displaying;

        Linked(String modVersion) {
            this.modVersion = modVersion;
        }
    }

    public LinkFeature(CraftBridgePlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public String name() {
        return "client-link";
    }

    @Override
    public void enable() {
        blobs = ItemBlobs.create(plugin);
        if (blobs == null) {
            return; // already logged; the plugin runs on without the link
        }
        displays = new JeiDisplays(plugin, blobs, this::blob, plugin.jeiRegistrations());
        // Everything that changes a catalog asks ClientRefresh: a saved or deleted recipe or
        // custom item, another plugin's requestRefresh, another plugin's recipes changing. It
        // calls back once per burst, before the recipe sync sends the recipe packet that makes
        // a client's JEI start again and read the catalog.
        plugin.clientRefresh().catalogs(this::resendCatalogs);
        menus = MenuIds.create(plugin);
        Messenger messenger = plugin.getServer().getMessenger();
        for (String channel : INCOMING) {
            messenger.registerIncomingPluginChannel(plugin, channel, this);
        }
        for (String channel : OUTGOING) {
            messenger.registerOutgoingPluginChannel(plugin, channel);
        }
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::pushAll, PUSH_TICKS, PUSH_TICKS)
                .getTaskId();
        plugin.getLogger().info("CraftBridge client link: speaking protocol v" + LinkProtocol.VERSION
                + " on " + LinkProtocol.CHANNEL_HELLO + " (players without the mod are unaffected).");
        // After /craftbridge reload: next tick, once the command has finished and every feature is up.
        plugin.getServer().getScheduler().runTask(plugin, this::relinkOnlineClients);
    }

    /**
     * A linked player's client answered a resource pack. Whether they see the pack's models
     * decides how their items are drawn, so their catalog and recipes are sent again, a moment
     * later: the plugins that dress items by pack status hear the same event and act on it first.
     */
    @EventHandler
    public void onPackStatus(PlayerResourcePackStatusEvent event) {
        Player player = event.getPlayer();
        switch (event.getStatus()) {
            case ACCEPTED, DOWNLOADED -> {
                return; // still on its way
            }
            default -> {
            }
        }
        UUID id = player.getUniqueId();
        if (!linked.containsKey(id) || packResends.contains(id)) {
            return; // not linked, or a re-send for an earlier answer is already on its way
        }
        // The client decides how often it answers a pack, and each re-send is a whole catalog:
        // budgeted like every other thing a client can make the server do.
        if (!guards.computeIfAbsent(id, key -> new InboundGuard()).allow(InboundGuard.Kind.PACK_ANSWER, System.nanoTime())) {
            return;
        }
        packResends.add(id);
        plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
            packResends.remove(id);
            if (task != -1 && player.isOnline() && linked.containsKey(id)) {
                sendCatalog(player);
            }
        }, PACK_RESEND_TICKS);
    }

    /**
     * Send every linked player the catalog and the exact recipes again: the recipes or the
     * custom items changed, and the burst of changes is over ({@code ClientRefresh}).
     */
    private void resendCatalogs() {
        if (task == -1 || blobs == null || linked.isEmpty()) {
            return; // disabled, or nobody to tell
        }
        for (UUID id : List.copyOf(linked.keySet())) {
            Player player = plugin.getServer().getPlayer(id);
            if (player != null && player.isOnline()) {
                sendCatalog(player, Timing.END_OF_BURST);
            }
        }
        sentAhead.clear();
    }

    /**
     * CraftBridge's own recipes changed and the server is about to send everyone its recipe
     * packet. A linked client that is not having those packets held back (it does not take the
     * recipe sync: another mod loader, or the recipe sync is off) restarts JEI on that packet at
     * once, so it is sent the new catalog first, as every version before 0.20.2 did. Clients
     * whose packets are held get theirs with the recipe sync, once.
     */
    public void catalogsAheadOfRecipePackets() {
        if (task == -1 || blobs == null || linked.isEmpty()) {
            return; // disabled, or nobody to tell
        }
        for (UUID id : List.copyOf(linked.keySet())) {
            Player player = plugin.getServer().getPlayer(id);
            if (player != null && player.isOnline() && !plugin.holdsRecipePackets(player)) {
                sendCatalog(player, Timing.AHEAD_OF_RECIPE_PACKETS);
            }
        }
    }

    /**
     * Pick up clients that are already connected. A client says hello once per connection, so
     * after {@code /craftbridge reload} (which builds a fresh feature with an empty
     * {@link #linked} map) nobody would be linked again until they rejoined. A client that
     * registered {@code craftbridge:hello} is running the mod; answering it with a ServerHello
     * and the catalog, exactly as if it had just said hello, puts it back where it was. It
     * starts with its phantom slots on until it acknowledges a snapshot again, as on join.
     */
    private void relinkOnlineClients() {
        if (task == -1 || blobs == null) {
            return; // disabled again before this ran
        }
        int relinked = 0;
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (!linked.containsKey(player.getUniqueId())
                    && player.getListeningPluginChannels().contains(LinkProtocol.CHANNEL_HELLO)) {
                // The reload changed recipes too, so the catalog is already on its way with the
                // recipe sync, once (ClientRefresh); only when nothing is pending is it sent here.
                link(player, "unknown (re-linked after a reload)", !plugin.clientRefresh().pending());
                relinked++;
            }
        }
        if (relinked > 0) {
            plugin.getLogger().info("CraftBridge client link: re-linked " + relinked
                    + " connected client(s) after the reload.");
        }
    }

    @Override
    public void disable() {
        if (task != -1) {
            plugin.getServer().getScheduler().cancelTask(task);
            task = -1;
        }
        HandlerList.unregisterAll(this);
        plugin.clientRefresh().catalogs(null);
        sentAhead.clear();
        // A reload owes every linked client a goodbye, but at shutdown Paper has already
        // flipped isEnabled() to false and sending would throw. The client reads the
        // disconnect as the end of its session anyway, so there is nothing to say.
        if (plugin.isEnabled()) {
            for (UUID id : List.copyOf(linked.keySet())) {
                Player player = plugin.getServer().getPlayer(id);
                if (player != null && player.isOnline()) {
                    send(player, LinkProtocol.CHANNEL_SESSION_END,
                            LinkProtocol.encode(new LinkProtocol.SessionEnd("the server plugin is reloading")));
                }
            }
        }
        // Then, and only then, our channels -- ours alone, and this listener's alone. Left
        // registered, a reload's new instance would register a second listener beside this
        // one and every message would be answered twice.
        if (blobs != null) {
            Messenger messenger = plugin.getServer().getMessenger();
            for (String channel : INCOMING) {
                messenger.unregisterIncomingPluginChannel(plugin, channel, this);
            }
            for (String channel : OUTGOING) {
                messenger.unregisterOutgoingPluginChannel(plugin, channel);
            }
        }
        linked.clear();
        combos.clear();
        guards.clear();
        packResends.clear();
        toldMismatch.clear();
        blobCache.clear();
    }

    /**
     * True when this player's client is showing storage itself, so the server should not also
     * fake items into their inventory slots. The two mechanisms answer the same question and
     * running both would show every item twice.
     */
    public boolean handlesStorageItself(Player player) {
        Linked link = linked.get(player.getUniqueId());
        return link != null && link.displaying;
    }

    /** A Linked Workbench just opened: send the snapshot now rather than on the next poll. */
    public void sessionOpened(Player player) {
        push(player, true);
    }

    /** A Linked Workbench just closed: tell the client to drop its view of the storage. */
    public void sessionEnded(Player player, String reason) {
        Linked link = linked.get(player.getUniqueId());
        if (link == null || !link.sessionOpen) {
            return;
        }
        link.sessionOpen = false;
        send(player, LinkProtocol.CHANNEL_SESSION_END, LinkProtocol.encode(new LinkProtocol.SessionEnd(reason)));
    }

    /**
     * A Combo Chest just opened. A player with the mod gets its storage in the panel beside the
     * terminal GUI; for everyone else this costs nothing, since {@link #push} returns at once
     * for a player who has not said hello.
     */
    public void comboOpened(Player player, ComboChestMenu menu) {
        combos.put(player.getUniqueId(), new ComboView(menu, player.getOpenInventory()));
        push(player, true);
    }

    /** That Combo Chest closed: tell the client to drop its view of the storage. */
    public void comboClosed(Player player, ComboChestMenu menu) {
        ComboView open = combos.get(player.getUniqueId());
        if (open != null && open.menu() == menu) {
            combos.remove(player.getUniqueId());
            sessionEnded(player, "the Combo Chest was closed");
        }
    }

    /** The Combo Chest's own GUI moved items (a pull or a deposit there): update the panel now. */
    public void comboChanged(Player player, ComboChestMenu menu) {
        ComboView open = combos.get(player.getUniqueId());
        if (open != null && open.menu() == menu) {
            push(player, false);
        }
    }

    /** The player's open Combo Chest, but only while its view is the one they actually have open. */
    private ComboView liveCombo(Player player) {
        ComboView open = combos.get(player.getUniqueId());
        return open != null && player.getOpenInventory() == open.view() ? open : null;
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        combos.remove(event.getPlayer().getUniqueId());
        linked.remove(event.getPlayer().getUniqueId());
        sentAhead.remove(event.getPlayer().getUniqueId());
        guards.remove(event.getPlayer().getUniqueId());
        toldMismatch.remove(event.getPlayer().getUniqueId());
        packResends.remove(event.getPlayer().getUniqueId());
    }

    // ---- incoming --------------------------------------------------------------------

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] message) {
        if (!Bukkit.isPrimaryThread()) {
            Bukkit.getScheduler().runTask(plugin, () -> onPluginMessageReceived(channel, player, message));
            return;
        }
        if (!player.isOnline()) {
            return; // queued from off the main thread and the player left meanwhile
        }
        InboundGuard guard = guards.computeIfAbsent(player.getUniqueId(), id -> new InboundGuard());
        long now = System.nanoTime();
        if (!guard.allow(channel, now)) {
            if (guard.shouldReportDrop(now)) {
                plugin.debug("CraftBridge client link: " + player.getName() + " is sending " + channel
                        + " faster than any stock client does; dropping the excess.");
            }
            return;
        }
        try {
            switch (channel) {
                case LinkProtocol.CHANNEL_HELLO -> onHello(player, LinkProtocol.decodeClientHello(message));
                case LinkProtocol.CHANNEL_RESYNC -> onResync(player);
                case LinkProtocol.CHANNEL_STORAGE_ACK ->
                        onStorageAck(player, LinkProtocol.decodeStorageAck(message));
                case LinkProtocol.CHANNEL_PULL_REQUEST ->
                        onPullRequest(player, LinkProtocol.decodePullRequest(message));
                case LinkProtocol.CHANNEL_TRANSFER_REQUEST ->
                        onTransferRequest(player, LinkProtocol.decodeTransferRequest(message));
                case LinkProtocol.CHANNEL_SORT_REQUEST ->
                        onSortRequest(player, LinkProtocol.decodeSortRequest(message));
                default -> {
                }
            }
        } catch (IllegalArgumentException ex) {
            if (!InboundGuard.isVersionMismatch(message)) {
                // A truncated or garbled payload of the right version (or a handler refusing a
                // bad value). Not something the player can fix, and not a reason to drop the
                // link or chat at them: ignore this one message.
                plugin.debug("CraftBridge client link: bad " + channel + " from " + player.getName()
                        + " (" + message.length + " bytes): " + ex.getMessage());
                return;
            }
            // The two halves are from different releases. Say so once, to the person who can
            // fix it, rather than trying to guess what the payload meant.
            // Once per session: the mod retries its hello a few times before it gives up.
            linked.remove(player.getUniqueId());
            if (toldMismatch.add(player.getUniqueId())) {
                player.sendMessage(Text.msg("<yellow>CraftBridge: " + ex.getMessage()));
                plugin.getLogger().info("CraftBridge client link: " + player.getName() + " on " + channel
                        + ": " + ex.getMessage());
            }
        } catch (RuntimeException ex) {
            plugin.debug("CraftBridge client link: unreadable " + channel + " from " + player.getName()
                    + " (" + message.length + " bytes): " + ex);
        }
    }

    private void onHello(Player player, LinkProtocol.ClientHello hello) {
        link(player, hello.modVersion(), true);
    }

    /**
     * Start (or restart) the link with a player whose client runs the mod.
     *
     * @param catalogNow false when the catalog is about to be sent to everyone anyway
     */
    private void link(Player player, String modVersion, boolean catalogNow) {
        linked.put(player.getUniqueId(), new Linked(modVersion));
        plugin.getLogger().info("CraftBridge client link: " + player.getName() + " has the mod (version "
                + modVersion + "); phantom slots stay on until it confirms it is showing storage.");
        // No FLAG_PHANTOM_SLOTS_OFF yet: the phantoms are still there, and stay there until the
        // client acknowledges a snapshot. Saying otherwise here is what would let a mod that
        // cannot display anything leave the player with nothing.
        send(player, LinkProtocol.CHANNEL_HELLO, LinkProtocol.encode(new LinkProtocol.ServerHello(
                plugin.getPluginMeta().getVersion(), helloFlags(player))));
        if (catalogNow) {
            sendCatalog(player);
        }
        push(player, true);
    }

    /**
     * The flags this player's hello carries. {@link LinkProtocol#FLAG_SORT} only when a
     * middle-click would really sort for them: sorting on, middle-click allowed, the
     * {@code craftbridge.sort} permission and their own toggle. Without it the mod leaves
     * middle-click alone, so it never swallows a click the server would refuse.
     */
    private int helloFlags(Player player) {
        SortFeature sort = plugin.feature(SortFeature.class);
        int flags = menus != null && sort != null && sort.middleClickOffered(player) ? LinkProtocol.FLAG_SORT : 0;
        // Always: a client that does not see this flag drops the recipes it kept from before.
        return flags | LinkProtocol.FLAG_RECIPES;
    }

    /**
     * Something a hello flag depends on changed (the player's sort settings): say hello again.
     * The client only takes the flags from a repeated ServerHello, so nothing else is reset.
     */
    public void refreshHello(Player player) {
        if (linked.containsKey(player.getUniqueId())) {
            send(player, LinkProtocol.CHANNEL_HELLO, LinkProtocol.encode(new LinkProtocol.ServerHello(
                    plugin.getPluginMeta().getVersion(), helloFlags(player))));
        }
    }

    private void onResync(Player player) {
        push(player, true);
    }

    /**
     * The client has a snapshot and says whether it is putting it in front of the player. Only
     * that second half earns the removal of their phantom slots.
     */
    private void onStorageAck(Player player, LinkProtocol.StorageAck ack) {
        Linked link = linked.get(player.getUniqueId());
        if (link == null || link.displaying == ack.displaying()) {
            return;
        }
        link.displaying = ack.displaying();
        plugin.getLogger().info("CraftBridge client link: " + player.getName() + " confirmed snapshot #"
                + ack.sequence() + (ack.displaying()
                ? " and is showing it; phantom slots off." : " but is not showing it; phantom slots stay on."));
        WorkbenchFeature workbench = plugin.feature(WorkbenchFeature.class);
        // Phantom slots belong to a Linked Workbench. At a Combo Chest there are none to take
        // away or give back; the flag alone decides what the next workbench opens with.
        if (workbench == null || workbench.phantoms() == null || workbench.sessions().of(player) == null) {
            return;
        }
        if (ack.displaying()) {
            workbench.phantoms().end(player, true);
        } else {
            workbench.phantoms().start(player); // hand the view back
        }
    }

    // ---- storage ---------------------------------------------------------------------

    /**
     * Re-read every live session and send on what changed. A poll rather than an event: a
     * hopper filling a chest is not something the plugin is told about, and the phantom slots
     * this replaces re-scanned on every click for the same reason. The message that comes out
     * of it is a delta, so a quiet second costs nothing on the wire.
     */
    private void pushAll() {
        if (linked.isEmpty()) {
            return;
        }
        for (UUID id : List.copyOf(linked.keySet())) {
            Player player = plugin.getServer().getPlayer(id);
            if (player != null && player.isOnline()) {
                push(player, false);
            }
        }
    }

    private void push(Player player, boolean full) {
        Linked link = linked.get(player.getUniqueId());
        if (link == null || blobs == null) {
            return;
        }
        WorkbenchFeature workbench = plugin.feature(WorkbenchFeature.class);
        List<StorageScanner.Source> sources = storageOf(workbench, player);
        if (sources == null) {
            if (link.sessionOpen) {
                link.sessionOpen = false;
                send(player, LinkProtocol.CHANNEL_SESSION_END,
                        LinkProtocol.encode(new LinkProtocol.SessionEnd("the workbench was closed")));
            }
            return;
        }

        Map<SnapshotTracker.ItemKey, Integer> current = new LinkedHashMap<>();
        for (Map.Entry<ItemStack, Integer> entry : workbench.scanner().aggregate(sources).entrySet()) {
            current.put(new SnapshotTracker.ItemKey(blob(entry.getKey())), entry.getValue());
        }

        if (full || !link.sessionOpen) {
            int sequence = link.sent.advanceTo(current);
            byte[] payload = LinkProtocol.encode(new LinkProtocol.Storage(sequence, true, entries(current)));
            send(player, LinkProtocol.CHANNEL_STORAGE, payload);
            link.sessionOpen = true;
            plugin.getLogger().info("CraftBridge client link: sent " + player.getName() + " a full snapshot #"
                    + sequence + " of " + current.size() + " item type(s), " + payload.length + " bytes.");
            return;
        }
        List<LinkProtocol.Entry> changes = link.sent.diff(current);
        if (changes.isEmpty()) {
            return;
        }
        int sequence = link.sent.advanceTo(current);
        byte[] payload = LinkProtocol.encode(new LinkProtocol.Storage(sequence, false, changes));
        send(player, LinkProtocol.CHANNEL_STORAGE, payload);
        plugin.debug("CraftBridge client link: sent " + player.getName() + " delta #" + sequence + " of "
                + changes.size() + " change(s), " + payload.length + " bytes.");
    }

    /**
     * The storage this player's client should be showing: their Linked Workbench's, or else
     * the Combo Chest they have open, or null for neither.
     */
    private List<StorageScanner.Source> storageOf(WorkbenchFeature workbench, Player player) {
        if (workbench == null) {
            return null;
        }
        LinkedSession session = workbench.sessions().of(player);
        if (session != null) {
            return sources(workbench, player, session);
        }
        ComboView combo = liveCombo(player);
        return combo == null ? null : combo.menu().currentSources();
    }

    private List<StorageScanner.Source> sources(WorkbenchFeature workbench, Player player, LinkedSession session) {
        return workbench.scanner().scan(player, session.record().location(), plugin.config().workbenchRadius());
    }

    private static List<LinkProtocol.Entry> entries(Map<SnapshotTracker.ItemKey, Integer> counts) {
        List<LinkProtocol.Entry> out = new ArrayList<>(counts.size());
        counts.forEach((key, count) -> out.add(new LinkProtocol.Entry(key.bytes(), count)));
        return out;
    }

    private byte[] blob(ItemStack key) {
        byte[] cached = blobCache.get(key);
        if (cached != null) {
            return cached;
        }
        byte[] encoded = blobs.encode(key);
        if (blobCache.size() >= BLOB_CACHE_LIMIT) {
            blobCache.clear();
        }
        blobCache.put(key.clone(), encoded);
        return encoded;
    }

    // ---- the item catalog ------------------------------------------------------------

    /**
     * Every custom item on this server, and its recipes as they really are: CraftBridge's own
     * blocks, its own recipes' results, every custom item defined in {@code /recipe items},
     * what other plugins listed through {@code CraftBridgeJei}, and the results and exact
     * ingredients of every other plugin's recipes. They are vanilla items carrying plugin data
     * rather than registry entries of their own, so JEI has no tile for them and nothing to
     * look a recipe up from until it is told they exist.
     *
     * <p>The catalog is the <em>only</em> thing that puts such an item in JEI's list. Syncing
     * a recipe is not enough on its own: an item nobody told the client about has no tile, no
     * search entry and no [+], however perfectly its recipe arrived. That is why the list has
     * to reach past CraftBridge's own handful of items — a mailbox another plugin registered a
     * recipe for is an item a player is meant to be able to make, and it belongs here.
     *
     * <p>Built per player and per send ({@link JeiDisplays}): how an item is drawn depends on
     * whether that player's client loaded the resource pack. It is one pass over the recipe
     * list, and the blobs it encodes are the ones {@link #blobCache} already holds after the
     * first player. The recipes go only to a client that listens for them; an older mod gets
     * the catalog as 0.19 built it and nothing it does not know.
     */
    private void sendCatalog(Player player) {
        sendCatalog(player, Timing.NOW);
    }

    private void sendCatalog(Player player, Timing timing) {
        if (displays == null) {
            return;
        }
        List<ItemStack> own = new ArrayList<>();
        WorkbenchFeature workbench = plugin.feature(WorkbenchFeature.class);
        if (workbench != null) {
            for (BlockKind kind : BlockKind.values()) {
                own.add(workbench.items().placeItem(kind, 1));
            }
            if (workbench.golems() != null) {
                own.add(workbench.golems().markerItem(1));
            }
        }
        RecipeFeature recipes = plugin.feature(RecipeFeature.class);
        if (recipes != null) {
            for (CustomRecipe recipe : recipes.store().all().values()) {
                own.add(recipe.result());
            }
            // Every defined custom item too, not only those some recipe makes: an item that is
            // only an ingredient, or that has no recipe yet, still needs a JEI tile of its own.
            own.addAll(recipes.customItems().allStacks());
        }
        ResourcePackFeature pack = plugin.feature(ResourcePackFeature.class);
        boolean takesRecipes = player.getListeningPluginChannels().contains(LinkProtocol.CHANNEL_RECIPES);
        JeiDisplays.Built built;
        try {
            built = displays.build(player, own, pack != null && pack.seesModels(player), takesRecipes);
        } catch (RuntimeException | LinkageError ex) {
            plugin.getLogger().warning("CraftBridge client link: could not build " + player.getName()
                    + "'s item catalog (" + ex + "); their JEI keeps what it had.");
            return;
        }
        if (built.catalogDropped() > 0) {
            plugin.getLogger().warning("CraftBridge client link: the item catalog is full (" + JeiDisplays.CATALOG_LIMIT
                    + " items, " + JeiDisplays.CATALOG_BYTES / 1024 + " KiB); " + built.catalogDropped()
                    + " custom item(s) will not appear in JEI.");
        }
        List<Outgoing> out = new ArrayList<>();
        int items = 0;
        if (built.catalog() != null) {
            items = built.catalog().entries().size();
            out.add(new Outgoing(LinkProtocol.CHANNEL_ITEM_CATALOG, LinkProtocol.encode(built.catalog())));
        }
        int sent = 0;
        int bytes = 0;
        if (built.recipes() != null) {
            if (built.recipes().dropped() > 0) {
                plugin.getLogger().warning("CraftBridge client link: " + built.recipes().dropped()
                        + " recipe(s) did not fit in what is sent to JEI and keep their plain look there.");
            }
            for (LinkProtocol.Recipes part : built.recipes().parts()) {
                byte[] payload = LinkProtocol.encode(part);
                if (payload.length > Messenger.MAX_MESSAGE_SIZE) {
                    continue; // cannot happen under PART_BYTES; never hand Bukkit a payload it throws on
                }
                out.add(new Outgoing(LinkProtocol.CHANNEL_RECIPES, payload));
                bytes += payload.length;
            }
            sent = built.recipes().recipes();
        }
        List<byte[]> ahead = sentAhead.remove(player.getUniqueId());
        if (timing == Timing.END_OF_BURST && same(ahead, out)) {
            plugin.debug("CraftBridge client link: " + player.getName() + " was sent this catalog ahead of the"
                    + " recipe packets; not sent again.");
            return;
        }
        if (timing == Timing.AHEAD_OF_RECIPE_PACKETS) {
            List<byte[]> payloads = new ArrayList<>();
            for (Outgoing message : out) {
                payloads.add(message.payload());
            }
            sentAhead.put(player.getUniqueId(), payloads);
        }
        for (Outgoing message : out) {
            send(player, message.channel(), message.payload());
        }
        plugin.debug("CraftBridge client link: sent " + player.getName() + " " + items + " custom item(s)"
                + (takesRecipes ? " and " + sent + " recipe(s) with exact ingredients (" + bytes + " bytes)"
                : "; their mod does not take recipes"));
    }

    // ---- transfers -------------------------------------------------------------------

    private void onTransferRequest(Player player, LinkProtocol.TransferRequest request) {
        Linked link = linked.get(player.getUniqueId());
        if (link == null) {
            return; // never said hello: nothing to answer to
        }
        WorkbenchFeature workbench = plugin.feature(WorkbenchFeature.class);
        LinkedSession session = liveSession(workbench, player);
        if (session == null || !(session.view().getTopInventory() instanceof CraftingInventory crafting)) {
            refuse(player, request, "Open a Linked Workbench first.");
            return;
        }

        List<StorageScanner.Source> sources = sources(workbench, player, session);
        if (request.leaveOne()) {
            // "All but one": every container read for this request keeps one of each slot, the
            // same rule a golem chest always follows, so the supply below and the pulls agree.
            sources = StorageScanner.keepingOne(sources);
        }
        List<ItemStack> keys = new ArrayList<>();
        List<GridPlanner.Supply> supply = new ArrayList<>();
        index(player, workbench, sources, keys, supply);

        List<GridPlanner.Slot> slots = slotsOf(request, keys);
        if (slots == null) {
            refuse(player, request, "That recipe is not one this server knows.");
            return;
        }
        // Before anything is planned or taken: a slot the grid does not have (or one named
        // twice) would have its items pulled and then never placed. The stock client never
        // sends one, so this is a bad or modified client -- refuse the whole request.
        String badGrid = GridPlanner.gridProblem(slots);
        if (badGrid != null) {
            plugin.debug("CraftBridge client link: refused " + player.getName()
                    + "'s transfer request: " + badGrid);
            refuse(player, request, "That request does not fit a crafting grid.");
            return;
        }
        int[] maxStack = new int[keys.size()];
        for (int i = 0; i < keys.size(); i++) {
            maxStack[i] = Math.max(1, Math.min(keys.get(i).getMaxStackSize(), 64));
        }

        GridPlanner.Plan plan = GridPlanner.plan(slots, supply, maxStack, request.maxTransfer(),
                Math.max(0, request.craftCount()));
        if (!plan.ok()) {
            refuse(player, request, "Not enough in range: " + plan.failure() + ".");
            return;
        }

        // Clear first, by the same rules a close uses, so nothing already in the grid is lost
        // and anything that came from a chest goes back to that chest.
        workbench.sessions().drainGrid(player, session, true);
        ItemStack[] matrix = crafting.getMatrix();
        for (GridPlanner.Fill fill : plan.fills()) {
            if (fill.gridIndex() < 0 || fill.gridIndex() >= matrix.length) {
                continue; // cannot happen after gridProblem; never take what cannot be placed
            }
            ItemStack key = keys.get(fill.type());
            int taken = 0;
            if (fill.fromPlayer() > 0) {
                taken += takeFromPlayer(player, key, fill.fromPlayer());
            }
            if (fill.fromStorage() > 0) {
                for (StorageScanner.Pulled pulled : workbench.scanner().pull(sources, key, fill.fromStorage())) {
                    taken += pulled.stack().getAmount();
                    session.addOrigin(fill.gridIndex(), pulled.source().location(), pulled.stack().getAmount(), pulled.stack());
                }
            }
            if (taken > 0) {
                matrix[fill.gridIndex()] = key.clone().asQuantity(taken);
            }
        }
        crafting.setMatrix(matrix);
        player.updateInventory();

        send(player, LinkProtocol.CHANNEL_TRANSFER_RESULT,
                LinkProtocol.encode(new LinkProtocol.TransferResult(request.requestId(), true, "")));
        push(player, true); // the chests just changed, and by more than a delta is worth
    }

    /**
     * The player clicked an item in the storage panel. The same rules as clicking a phantom
     * slot, because it goes through the same {@link StoragePull}: a stack or half a stack to
     * the cursor, as many as fit into the inventory, and anything that fits nowhere back into
     * storage rather than onto the floor.
     */
    private void onPullRequest(Player player, LinkProtocol.PullRequest request) {
        Linked link = linked.get(player.getUniqueId());
        if (link == null) {
            return;
        }
        WorkbenchFeature workbench = plugin.feature(WorkbenchFeature.class);
        LinkedSession session = liveSession(workbench, player);
        ComboView combo = session == null && workbench != null ? liveCombo(player) : null;
        if (session == null && combo == null) {
            reply(player, request.requestId(), false, "Open a Linked Workbench or a Combo Chest first.");
            return;
        }
        ItemStack wanted = blobs.decode(request.item());
        if (Items.isEmpty(wanted)) {
            reply(player, request.requestId(), false, "That is not an item this server can read.");
            return;
        }
        PullPlanner.Mode mode;
        try {
            mode = PullPlanner.Mode.valueOf(request.mode());
        } catch (IllegalArgumentException unknown) {
            reply(player, request.requestId(), false, "Unknown click.");
            return;
        }
        if (mode != PullPlanner.Mode.ALL && !Items.isEmpty(player.getItemOnCursor())) {
            // Same guard the phantom path has: with something already on the cursor this
            // click was a place, not a take.
            reply(player, request.requestId(), false, "");
            return;
        }

        // At a Combo Chest the sources are the terminal's own (its radius, never its barrel),
        // and golem chests keep their last item either way: the scanner applies that.
        List<StorageScanner.Source> sources = session != null
                ? sources(workbench, player, session) : combo.menu().currentSources();
        int free = session != null ? StoragePull.freeInventorySlots(session.view()) : freeStorageSlots(player);
        ItemStack key = StorageScanner.keyOf(wanted);
        StoragePull.Result result = StoragePull.pull(player, workbench.scanner(), sources, key, mode,
                free, over -> putBack(player, sources, over));
        if (!result.happened()) {
            reply(player, request.requestId(), false, "No room, or none left in range.");
            push(player, true);
            return;
        }
        player.updateInventory();
        reply(player, request.requestId(), true, "");
        if (combo != null) {
            combo.menu().storageChanged(); // the terminal's own list shows the new counts too
        }
        push(player, true); // the chests just changed
    }

    /** Empty slots in the player's main inventory and hotbar: the room a pull at a Combo Chest has. */
    private static int freeStorageSlots(Player player) {
        int free = 0;
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (Items.isEmpty(stack)) {
                free++;
            }
        }
        return free;
    }

    /**
     * Middle-click sort from the mod. The client names only which screen (its menu id) and which
     * half of it; the id must be the menu open on the server right now, and everything else is
     * {@code /sort}'s rules ({@link SortFeature#sortFromClient}). Rate-limited by
     * {@link InboundGuard} like every other link message.
     */
    private void onSortRequest(Player player, LinkProtocol.SortRequest request) {
        SortFeature sort = plugin.feature(SortFeature.class);
        if (sort == null || menus == null) {
            reply(player, request.requestId(), false, ""); // a stale flag: nothing to say
            return;
        }
        // Compared, never valueOf'd: an IllegalArgumentException from here would read as a
        // bad packet at best.
        boolean playerSide = LinkProtocol.SORT_TARGET_PLAYER.equals(request.target());
        if (!playerSide && !LinkProtocol.SORT_TARGET_CONTAINER.equals(request.target())) {
            reply(player, request.requestId(), false, "");
            return;
        }
        int open;
        try {
            open = menus.openContainerId(player);
        } catch (RuntimeException | LinkageError ex) {
            // Server internals that moved fail on first use, not at load: switch sorting off
            // for everyone rather than fail every click.
            plugin.getLogger().warning("CraftBridge client link: middle-click sorting disabled; the open menu's"
                    + " id cannot be read on this server (" + ex + ").");
            menus = null;
            reply(player, request.requestId(), false, "");
            return;
        }
        if (request.containerId() != open) {
            reply(player, request.requestId(), false, ""); // that screen is gone; never sort its replacement
            return;
        }
        SortFeature.ClientSort result;
        try {
            result = sort.sortFromClient(player, playerSide);
        } catch (RuntimeException ex) {
            plugin.getLogger().warning("CraftBridge client link: middle-click sort for " + player.getName()
                    + " failed: " + ex);
            result = new SortFeature.ClientSort(false, "");
        }
        reply(player, request.requestId(), result.sorted(), result.message());
    }

    /**
     * The player's Linked Workbench session, but only while its menu is the one they actually
     * have open. A session can briefly outlive its menu (the close is handled a tick later on
     * death or teleport, or another plugin swapped the menu out), and a pull or transfer acting
     * on it then would fill a grid the player cannot see, or hand items to a player who is no
     * longer at the table.
     */
    private static LinkedSession liveSession(WorkbenchFeature workbench, Player player) {
        LinkedSession session = workbench == null ? null : workbench.sessions().of(player);
        return session != null && player.getOpenInventory() == session.view() ? session : null;
    }

    /** Anything that fits neither cursor nor inventory goes back where it came from. */
    private void putBack(Player player, List<StorageScanner.Source> sources, ItemStack stack) {
        WorkbenchFeature workbench = plugin.feature(WorkbenchFeature.class);
        ItemStack left = workbench == null ? stack : workbench.scanner().deposit(sources, stack);
        if (Items.isEmpty(left)) {
            return;
        }
        plugin.getLogger().warning("CraftBridge client link: " + Items.describe(left) + " x" + left.getAmount()
                + " fit neither " + player.getName() + "'s inventory nor nearby storage; dropping it at their feet.");
        player.getWorld().dropItemNaturally(player.getLocation(), left);
    }

    private void reply(Player player, int requestId, boolean ok, String message) {
        send(player, LinkProtocol.CHANNEL_TRANSFER_RESULT,
                LinkProtocol.encode(new LinkProtocol.TransferResult(requestId, ok, message)));
    }

    private void refuse(Player player, LinkProtocol.TransferRequest request, String why) {
        send(player, LinkProtocol.CHANNEL_TRANSFER_RESULT,
                LinkProtocol.encode(new LinkProtocol.TransferResult(request.requestId(), false, why)));
        push(player, true); // whatever the client believed, this is what is actually there
    }

    /** Build the item-type table: every distinct type the player carries or has in range. */
    private void index(Player player, WorkbenchFeature workbench, List<StorageScanner.Source> sources,
                       List<ItemStack> keys, List<GridPlanner.Supply> supply) {
        Map<ItemStack, int[]> counts = new LinkedHashMap<>();
        for (ItemStack stack : player.getInventory().getStorageContents()) {
            if (!Items.isEmpty(stack)) {
                counts.computeIfAbsent(StorageScanner.keyOf(stack), k -> new int[2])[0] += stack.getAmount();
            }
        }
        workbench.scanner().aggregate(sources).forEach((key, count) ->
                counts.computeIfAbsent(key, k -> new int[2])[1] += count);
        counts.forEach((key, both) -> {
            keys.add(key);
            supply.add(new GridPlanner.Supply(both[0], both[1]));
        });
    }

    /**
     * What each grid slot needs, as indices into {@code keys}. A registered recipe is looked up
     * by name and read from the server's own copy; a display with no recipe of its own is
     * described by the choices the client sent, which are only ever used to <em>match</em>
     * items the server has already counted.
     */
    private List<GridPlanner.Slot> slotsOf(LinkProtocol.TransferRequest request, List<ItemStack> keys) {
        if (request.recipeId() != null && !request.recipeId().isEmpty()) {
            NamespacedKey key = NamespacedKey.fromString(request.recipeId());
            Recipe recipe = key == null ? null : Bukkit.getRecipe(key);
            if (!(recipe instanceof CraftingRecipe crafting)) {
                return null;
            }
            return fromRecipe(crafting, keys, plugin.jeiRegistrations().described(key));
        }
        if (request.slots() == null || request.slots().isEmpty()) {
            return null;
        }
        List<GridPlanner.Slot> slots = new ArrayList<>();
        for (LinkProtocol.SlotChoices choices : request.slots()) {
            List<ItemStack> wanted = new ArrayList<>();
            for (byte[] blob : choices.choices()) {
                ItemStack decoded = blobs.decode(blob);
                if (decoded != null) {
                    wanted.add(StorageScanner.keyOf(decoded));
                }
            }
            slots.add(new GridPlanner.Slot(choices.gridIndex(), matching(keys, k -> wanted.stream().anyMatch(k::isSimilar))));
        }
        return slots;
    }

    /**
     * @param described how the recipe's plugin described its slots ({@code CraftBridgeJei.describeRecipe}),
     *                  or null. A described slot is filled only with the items it was described
     *                  with: the registered choice of such a recipe is a bare material (its plugin
     *                  checks the items itself when the craft is made), and filling "Batter" with
     *                  any bone meal in range would lay out a grid that crafts nothing
     */
    private List<GridPlanner.Slot> fromRecipe(CraftingRecipe recipe, List<ItemStack> keys,
                                              JeiRegistrations.Described described) {
        List<GridPlanner.Slot> slots = new ArrayList<>();
        if (recipe instanceof ShapedRecipe shaped) {
            String[] shape = shaped.getShape();
            Map<Character, RecipeChoice> choices = shaped.getChoiceMap();
            int width = 0;
            for (String line : shape) {
                width = Math.max(width, line.length());
            }
            boolean fits = described != null && described.slots().size() == width * shape.length;
            for (int row = 0; row < shape.length; row++) {
                String line = shape[row];
                for (int col = 0; col < line.length(); col++) {
                    RecipeChoice choice = choices.get(line.charAt(col));
                    if (choice != null) {
                        List<ItemStack> told = fits ? described.slots().get(row * width + col) : List.of();
                        slots.add(new GridPlanner.Slot(row * 3 + col, matching(keys, accepts(choice, told))));
                    }
                }
            }
            return slots;
        }
        if (recipe instanceof ShapelessRecipe shapeless) {
            List<RecipeChoice> choices = shapeless.getChoiceList();
            boolean fits = described != null && described.slots().size() == choices.size();
            for (int i = 0; i < choices.size() && i < 9; i++) {
                RecipeChoice choice = choices.get(i);
                if (choice != null) {
                    List<ItemStack> told = fits ? described.slots().get(i) : List.of();
                    slots.add(new GridPlanner.Slot(i, matching(keys, accepts(choice, told))));
                }
            }
            return slots;
        }
        return null;
    }

    /** {@link #accepts(RecipeChoice)}, narrowed to the stacks a plugin described the slot with, if it did. */
    private java.util.function.Predicate<ItemStack> accepts(RecipeChoice choice, List<ItemStack> told) {
        java.util.function.Predicate<ItemStack> registered = accepts(choice);
        if (told.isEmpty()) {
            return registered;
        }
        // The slot's own rules: the keys plugins named, and custom data for everything unnamed.
        List<ItemIdentity.Facts> wanted = new ArrayList<>();
        java.util.Set<String> items = new java.util.HashSet<>();
        for (ItemStack stack : told) {
            ItemIdentity.Facts facts = blobs.facts(stack);
            wanted.add(facts);
            items.add(facts.item());
        }
        ItemIdentity.Rules rules = new ItemIdentity.Rules(plugin.jeiRegistrations().identityKeys(), items);
        return key -> {
            if (!choice.test(key)) {
                return false;
            }
            ItemIdentity.Facts have = blobs.facts(key);
            ItemIdentity.Key haveKey = ItemIdentity.key(have, rules);
            for (ItemIdentity.Facts want : wanted) {
                ItemIdentity.Key wantKey = ItemIdentity.key(want, rules);
                if (wantKey.subtype() == null) {
                    // Described as the plain item: anything of that item no plugin has tagged,
                    // and then only what the registered choice would take anyway.
                    if (want.item().equals(have.item()) && have.data() == null && registered.test(key)) {
                        return true;
                    }
                } else if (wantKey.equals(haveKey)) {
                    return true;
                }
            }
            return false;
        };
    }

    /**
     * Whether a stored item may be pulled to satisfy this ingredient.
     *
     * <p>{@code choice.test} alone is not enough. A vanilla or datapack recipe hands back a
     * material-only choice, which happily accepts a CraftBridge custom item that merely
     * shares its base material — so pressing [+] on "8 dried kelp -> dried kelp block" would
     * quietly consume the player's Burned Zombie Flesh out of a chest. The item is gone and
     * nothing says why.
     *
     * <p>So a stamped item is only ever offered to a slot whose choice is actually
     * discriminating: one that rejects the plain, unstamped version of the same material. An
     * exact or predicate choice built for that custom item passes this; a plain material
     * choice does not. Unstamped items are unaffected, so ordinary transfers behave exactly
     * as before.
     */
    private static java.util.function.Predicate<ItemStack> accepts(RecipeChoice choice) {
        return key -> {
            if (!choice.test(key)) {
                return false;
            }
            if (!CustomItemRegistry.isStamped(key)) {
                return true;
            }
            return discriminates(choice, key.getType());
        };
    }

    /** True when the choice rejects a plain item of this material, i.e. it wants more than a type. */
    private static boolean discriminates(RecipeChoice choice, Material material) {
        try {
            return !choice.test(new ItemStack(material));
        } catch (RuntimeException ex) {
            // A choice that cannot be probed is treated as undiscriminating: refusing to pull
            // a stamped item is always the safe direction, because nothing is destroyed.
            return false;
        }
    }

    /** The indices of every item type the test accepts, in table order. */
    private static int[] matching(List<ItemStack> keys, java.util.function.Predicate<ItemStack> test) {
        List<Integer> hits = new ArrayList<>();
        for (int i = 0; i < keys.size(); i++) {
            if (test.test(keys.get(i))) {
                hits.add(i);
            }
        }
        int[] out = new int[hits.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = hits.get(i);
        }
        return out;
    }

    /** Take up to {@code wanted} of this item out of the player's inventory; returns how many. */
    private static int takeFromPlayer(Player player, ItemStack key, int wanted) {
        ItemStack ask = key.clone().asQuantity(wanted);
        int notTaken = player.getInventory().removeItem(ask).values().stream()
                .mapToInt(ItemStack::getAmount).sum();
        return wanted - notTaken;
    }

    /** Whether {@code out} is byte for byte what was sent before. */
    private static boolean same(List<byte[]> before, List<Outgoing> out) {
        if (before == null || before.size() != out.size()) {
            return false;
        }
        for (int i = 0; i < out.size(); i++) {
            if (!java.util.Arrays.equals(before.get(i), out.get(i).payload())) {
                return false;
            }
        }
        return true;
    }

    private void send(Player player, String channel, byte[] payload) {
        // isEnabled() as well as isOnline(): sessionEnded() is reached during shutdown from
        // WorkbenchFeature's teardown, which runs before this feature's own disable(), and
        // sendPluginMessage refuses once Paper has disabled the plugin.
        // And the channel must still be registered: a send that races a disable must be a no-op,
        // not a ChannelNotRegisteredException thrown into whatever called us.
        if (player.isOnline() && plugin.isEnabled()
                && plugin.getServer().getMessenger().isOutgoingChannelRegistered(plugin, channel)) {
            player.sendPluginMessage(plugin, channel, payload);
        }
    }
}
