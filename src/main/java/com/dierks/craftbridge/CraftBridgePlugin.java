package com.dierks.craftbridge;

import com.dierks.craftbridge.command.CraftBridgeCommand;
import com.dierks.craftbridge.config.ConfigMigrator;
import com.dierks.craftbridge.config.CraftBridgeConfig;
import com.dierks.craftbridge.gui.MenuListener;
import com.dierks.craftbridge.integration.ContainerAccess;
import com.dierks.craftbridge.jei.ClientRefresh;
import com.dierks.craftbridge.jei.JeiTransferFeature;
import com.dierks.craftbridge.jei.RecipePacketGate;
import com.dierks.craftbridge.jei.RecipeSyncFeature;
import com.dierks.craftbridge.link.JeiRegistrations;
import com.dierks.craftbridge.link.LinkFeature;
import com.dierks.craftbridge.api.CraftBridgeJei;
import com.dierks.craftbridge.api.CraftBridgePack;
import com.dierks.craftbridge.pack.PackSources;
import com.dierks.craftbridge.pack.ResourcePackFeature;
import com.dierks.craftbridge.recipes.RecipeFeature;
import com.dierks.craftbridge.sort.SortFeature;
import com.dierks.craftbridge.workbench.WorkbenchFeature;
import org.bukkit.command.PluginCommand;
import org.bukkit.event.HandlerList;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

/**
 * CraftBridge entry point. Each feature is an independent {@link Feature} that is only
 * constructed when its master switch in {@code config.yml} is on, so a feature that
 * misbehaves on the live server can be turned off without touching the others.
 */
public final class CraftBridgePlugin extends JavaPlugin {

    private CraftBridgeConfig config;
    private ContainerAccess containerAccess;
    private final List<Feature> features = new ArrayList<>();
    /** Other plugins' pack sources and the glyph characters; kept across /craftbridge reload. */
    private PackSources packSources;
    /** What other plugins registered for JEI (items, recipe slots, identity keys); kept across reload. */
    private final JeiRegistrations jeiRegistrations = new JeiRegistrations();
    /**
     * When clients are sent the recipes and the item catalog again: once per burst of changes.
     * The plugin's own, so that a request made while /craftbridge reload rebuilds the features is kept.
     */
    private final ClientRefresh clientRefresh = new ClientRefresh((doing, ex) ->
            getLogger().log(Level.WARNING, "Bringing JEI clients up to date failed while " + doing, ex));
    /** Holds back the server's own recipe packets for JEI clients; null when it does not load on this server. */
    private RecipePacketGate recipeGate;
    private boolean recipeGateTried;
    /** Set at ServerLoadEvent: every plugin has enabled (and registered its pack art). */
    private boolean serverLoaded;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        migrateConfig();
        this.config = new CraftBridgeConfig(this);
        this.containerAccess = new ContainerAccess(this);
        // Before any plugin that soft-depends on CraftBridge enables, so it finds the service.
        this.packSources = new PackSources(this);
        getServer().getServicesManager().register(CraftBridgePack.class, packSources, this, ServicePriority.Normal);
        getServer().getServicesManager().register(CraftBridgeJei.class, jeiRegistrations, this, ServicePriority.Normal);

        getServer().getPluginManager().registerEvents(new MenuListener(this), this);
        // Another plugin's items or recipes changed (CraftBridgeJei.requestRefresh): its catalog is
        // sent again with everything else that changed in the same burst, once.
        jeiRegistrations.onRefresh(() -> clientRefresh.request(ClientRefresh.CATALOGS));
        getServer().getScheduler().runTaskTimer(this, clientRefresh::tick, 1L, 1L);

        PluginCommand root = getCommand("craftbridge");
        if (root != null) {
            CraftBridgeCommand executor = new CraftBridgeCommand(this);
            root.setExecutor(executor);
            root.setTabCompleter(executor);
        }

        watchOnlineJeiClients();
        enableFeatures();
        settleRecipeGate();
        getLogger().info("CraftBridge " + getPluginMeta().getVersion() + " enabled with: " + enabledFeatureNames());
    }

    @Override
    public void onDisable() {
        disableFeatures();
        if (recipeGate != null) {
            recipeGate.releaseAll(); // nobody is left waiting for a recipe packet this plugin held back
        }
        getServer().getServicesManager().unregisterAll(this);
    }

    private void enableFeatures() {
        if (config.sortingEnabled()) {
            features.add(new SortFeature(this));
        }
        if (config.recipesEnabled()) {
            features.add(new RecipeFeature(this));
        }
        if (config.linkedWorkbenchEnabled()) {
            features.add(new WorkbenchFeature(this));
        }
        // Always: it is the server's one pack, which other plugins add their art to. After the
        // workbench, whose displays it shows or hides, and after the recipes: the custom items'
        // art goes into the pack it builds.
        features.add(new ResourcePackFeature(this));
        if (config.jeiTransferEnabled()) {
            features.add(new JeiTransferFeature(this));
        }
        if (config.jeiRecipeSyncEnabled()) {
            features.add(new RecipeSyncFeature(this));
        }
        if (config.clientLinkEnabled()) {
            features.add(new LinkFeature(this));
        }
        for (Feature feature : features) {
            try {
                feature.enable();
            } catch (RuntimeException ex) {
                getLogger().severe("Feature " + feature.name() + " failed to enable: " + ex);
                ex.printStackTrace();
            }
        }
    }

    private void disableFeatures() {
        for (Feature feature : features) {
            try {
                feature.disable();
            } catch (RuntimeException ex) {
                getLogger().warning("Feature " + feature.name() + " failed to disable cleanly: " + ex);
            }
        }
        features.clear();
        HandlerList.unregisterAll(this);
    }

    /** {@code /craftbridge reload}: re-read config.yml and rebuild every feature. */
    public void reloadEverything() {
        disableFeatures();
        // disableFeatures() drops every listener this plugin owns, the menu listener included.
        // Only a reload has a plugin to put it back on: at shutdown Paper has already flipped
        // isEnabled() to false and registering here would throw.
        getServer().getPluginManager().registerEvents(new MenuListener(this), this);
        migrateConfig(); // re-reads config.yml afterwards
        this.config = new CraftBridgeConfig(this);
        this.containerAccess = new ContainerAccess(this);
        watchOnlineJeiClients();
        enableFeatures();
        settleRecipeGate();
        getLogger().info("CraftBridge reloaded with: " + enabledFeatureNames());
    }

    /**
     * Players are online while the features are (re)built: the server's own {@code /reload}, a
     * plugin manager loading CraftBridge late, or {@code /craftbridge reload}. Hold the recipe
     * packets of those who take the recipe sync from here on, before any feature registers a
     * recipe, and not only from the first sync the new recipe sync feature sends them: by then
     * this plugin and every plugin enabled after it have registered their recipes, a recipe
     * packet each. The recipe sync feature asks for one send as it enables, which makes up for
     * what is held; {@link #settleRecipeGate} lets everyone go if it did not come up.
     */
    private void watchOnlineJeiClients() {
        if (!config.jeiRecipeSyncEnabled() || getServer().getOnlinePlayers().isEmpty()) {
            return;
        }
        RecipePacketGate gate = recipeGate();
        if (gate != null) {
            RecipeSyncFeature.watchListening(gate, getServer().getOnlinePlayers(), config.jeiCoalesceRecipePackets());
        }
    }

    /**
     * The gate outlives the features so that a reload's own recipe changes are held like any
     * other. If no working recipe sync came up to send what was held, let it all go.
     */
    private void settleRecipeGate() {
        RecipeSyncFeature sync = feature(RecipeSyncFeature.class);
        if (recipeGate != null && (sync == null || !sync.isActive())) {
            recipeGate.releaseAll();
        }
    }

    /**
     * Bring an older config.yml up to this jar's shape before anything reads it: new settings
     * added, the admin's values untouched, the old file kept beside it. See {@link ConfigMigrator}.
     * A failure here is logged and the plugin runs on the file as it is, as it always has.
     */
    private void migrateConfig() {
        try (Reader bundled = getTextResource("config.yml")) {
            if (bundled == null) {
                getLogger().warning("The jar has no config.yml to migrate against; config.yml was left as it is.");
            } else {
                ConfigMigrator.migrate(new File(getDataFolder(), "config.yml").toPath(), bundled, getLogger());
            }
        } catch (IOException | RuntimeException ex) {
            getLogger().log(Level.WARNING, "config.yml could not be migrated; running on it as it is", ex);
        } finally {
            // getConfig() may already hold the file as it was before the migration.
            reloadConfig();
        }
    }

    public String enabledFeatureNames() {
        if (features.isEmpty()) {
            return "(no features enabled)";
        }
        List<String> names = new ArrayList<>();
        for (Feature f : features) {
            names.add(f.name());
        }
        return String.join(", ", names);
    }

    /** The enabled feature of this type, or null when it is switched off. */
    public <T extends Feature> T feature(Class<T> type) {
        for (Feature f : features) {
            if (type.isInstance(f)) {
                return type.cast(f);
            }
        }
        return null;
    }

    /** The pack sources and glyphs other plugins use (the {@link CraftBridgePack} service). */
    public PackSources packSources() {
        return packSources;
    }

    /** What other plugins registered for JEI (the {@link CraftBridgeJei} service). */
    public JeiRegistrations jeiRegistrations() {
        return jeiRegistrations;
    }

    /** Where every "clients need the recipes or the catalog again" goes; see {@link ClientRefresh}. */
    public ClientRefresh clientRefresh() {
        return clientRefresh;
    }

    /**
     * Whether the recipe packets the server sends this player by itself are being held back, to
     * be made up for by one packet after the next recipe sync. False for everyone the gate does
     * not watch: vanilla and Bedrock clients, and clients that do not take the recipe sync.
     */
    public boolean holdsRecipePackets(org.bukkit.entity.Player player) {
        return recipeGate != null && recipeGate.holding(player);
    }

    /**
     * The gate that holds back the server's own recipe packets for JEI clients, or null when its
     * server-internals class does not load on this Paper build (logged once; the recipe sync then
     * works as before, without it).
     */
    public RecipePacketGate recipeGate() {
        if (!recipeGateTried) {
            recipeGateTried = true;
            try {
                recipeGate = (RecipePacketGate) Class.forName("com.dierks.craftbridge.jei.nms.PaperRecipePacketGate")
                        .getDeclaredConstructor().newInstance();
            } catch (Throwable t) {
                getLogger().warning("JEI recipe sync: recipe packets cannot be coalesced on this Paper build (" + t
                        + "). JEI clients are still sent the full recipe sync after every change, but restart"
                        + " JEI once for each recipe packet the server sends.");
                recipeGate = null;
            }
        }
        return recipeGate;
    }

    /** Whether ServerLoadEvent has fired: every plugin has enabled. */
    public boolean serverLoaded() {
        return serverLoaded;
    }

    public void markServerLoaded() {
        serverLoaded = true;
    }

    public CraftBridgeConfig config() {
        return config;
    }

    /** The plugin's jar, where the resource packs are built from. */
    public File jarFile() {
        return getFile();
    }

    public ContainerAccess containerAccess() {
        return containerAccess;
    }

    /** Log at DEBUG, or at INFO when {@code debug: true} is set in config.yml. */
    public void debug(String message) {
        if (config != null && config.debug()) {
            getLogger().info("[debug] " + message);
        } else {
            getSLF4JLogger().debug(message);
        }
    }

    /** A toggleable unit of functionality. */
    public interface Feature {
        String name();

        void enable();

        void disable();
    }
}
