package com.dierks.craftbridge;

import com.dierks.craftbridge.command.CraftBridgeCommand;
import com.dierks.craftbridge.config.ConfigMigrator;
import com.dierks.craftbridge.config.CraftBridgeConfig;
import com.dierks.craftbridge.gui.MenuListener;
import com.dierks.craftbridge.integration.ContainerAccess;
import com.dierks.craftbridge.jei.JeiTransferFeature;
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

        PluginCommand root = getCommand("craftbridge");
        if (root != null) {
            CraftBridgeCommand executor = new CraftBridgeCommand(this);
            root.setExecutor(executor);
            root.setTabCompleter(executor);
        }

        enableFeatures();
        getLogger().info("CraftBridge " + getPluginMeta().getVersion() + " enabled with: " + enabledFeatureNames());
    }

    @Override
    public void onDisable() {
        disableFeatures();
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
        enableFeatures();
        getLogger().info("CraftBridge reloaded with: " + enabledFeatureNames());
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
