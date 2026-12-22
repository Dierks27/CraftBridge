package com.dierks.craftbridge.config;

import com.dierks.craftbridge.sort.SortCategoryRules;
import com.dierks.craftbridge.sort.SortTrigger;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Typed, validated view of {@code config.yml}. Built once per (re)load; nothing here
 * changes at runtime, so features can cache the instance they were given.
 */
public final class CraftBridgeConfig {

    private final JavaPlugin plugin;
    private final FileConfiguration raw;
    /** Settings already warned about, so a bad value read often is reported once. */
    private final java.util.Set<String> warned = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Top-level sections the plugin expects; a config from an older version may lack some. */
    private static final List<String> SECTIONS = List.of("features", "sorting", "linked-workbench",
            "combo-chest", "golem-chests", "custom-items", "resource-pack", "bedrock", "jei");

    public CraftBridgeConfig(JavaPlugin plugin) {
        this.plugin = plugin;
        this.raw = plugin.getConfig();
        reportMissingSections();
    }

    /**
     * A config.yml carried over from an older version is missing whatever sections were added
     * since. Every accessor falls back to a built-in default, so nothing throws and nothing
     * stops working — but say so once at boot, because "the Combo Chest is not craftable"
     * should not be something an admin has to work out from a stack trace.
     */
    private void reportMissingSections() {
        List<String> missing = new ArrayList<>();
        for (String section : SECTIONS) {
            // get(path, null) reads the file alone. isConfigurationSection(path) would fall back
            // to the jar's defaults and call every section present, so this never fired.
            if (!(raw.get(section, null) instanceof ConfigurationSection)) {
                missing.add(section);
            }
        }
        if (!missing.isEmpty()) {
            plugin.getLogger().info("config.yml has no " + String.join(", ", missing)
                    + " section; using the built-in defaults for those. Copy the section from the"
                    + " jar's config.yml (or delete config.yml and restart) to customise it.");
        }
    }

    public FileConfiguration raw() {
        return raw;
    }

    public boolean debug() {
        return raw.getBoolean("debug", false);
    }

    // ---- feature switches ---------------------------------------------------

    public boolean sortingEnabled() {
        return raw.getBoolean("features.sorting", true);
    }

    public boolean recipesEnabled() {
        return raw.getBoolean("features.recipes", true);
    }

    public boolean linkedWorkbenchEnabled() {
        return raw.getBoolean("features.linked-workbench", true);
    }

    public boolean jeiTransferEnabled() {
        return raw.getBoolean("features.jei-transfer", true);
    }

    public boolean jeiRecipeSyncEnabled() {
        return raw.getBoolean("features.jei-recipe-sync", true);
    }

    /** The link to the optional CraftBridge-Client mod. Off means every client uses phantom slots. */
    public boolean clientLinkEnabled() {
        return raw.getBoolean("features.client-link", true);
    }

    /** Recipe types to sync to JEI, in priority order (later ones are dropped first if the payload is too big). */
    public List<String> jeiRecipeSyncTypes() {
        List<String> types = raw.getStringList("jei.recipe-sync.types");
        return types.isEmpty()
                ? List.of("minecraft:crafting", "minecraft:smelting", "minecraft:blasting", "minecraft:smoking",
                        "minecraft:campfire_cooking", "minecraft:stonecutting", "minecraft:smithing",
                        "minecraft:brewing")
                : types;
    }

    /**
     * {@code jei.recipe-sync.coalesce-recipe-packets}: hold back the recipe packets the server
     * sends a JEI client by itself, so its JEI restarts once per burst of recipe changes instead
     * of once per recipe. On unless config.yml says false. The setting is not in the bundled
     * config.yml (it is a switch for a problem, not something to tune); the README names it.
     */
    public boolean jeiCoalesceRecipePackets() {
        return raw.getBoolean("jei.recipe-sync.coalesce-recipe-packets", true);
    }

    // ---- sorting --------------------------------------------------------------

    public SortTrigger sortDefaultTrigger() {
        String name = raw.getString("sorting.default-trigger", "DOUBLE_CLICK_OUTSIDE");
        try {
            return SortTrigger.valueOf(name.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("sorting.default-trigger '" + name + "' is not a trigger; using DOUBLE_CLICK_OUTSIDE.");
            return SortTrigger.DOUBLE_CLICK_OUTSIDE;
        }
    }

    public long sortDoubleClickMillis() {
        return Math.max(100, raw.getLong("sorting.double-click-ms", 400));
    }

    public boolean sortPlayerInventoryAllowed() {
        return raw.getBoolean("sorting.player-inventory.allowed", true);
    }

    public boolean sortPlayerInventoryDefault() {
        return raw.getBoolean("sorting.player-inventory.default", false);
    }

    public boolean sortFeedbackDefault() {
        return raw.getBoolean("sorting.feedback-default", true);
    }

    public boolean sortRespectProtection() {
        return raw.getBoolean("sorting.respect-protection", true);
    }

    /** The ordered category list; falls back to the built-in defaults if the section is missing. */
    public SortCategoryRules sortCategories() {
        List<SortCategoryRules.Category> categories = new ArrayList<>();
        List<?> entries = raw.getList("sorting.categories");
        if (entries != null) {
            for (Object entry : entries) {
                if (entry instanceof java.util.Map<?, ?> map) {
                    Object name = map.get("name");
                    Object match = map.get("match");
                    List<String> patterns = new ArrayList<>();
                    if (match instanceof List<?> list) {
                        for (Object o : list) {
                            if (o != null) {
                                patterns.add(o.toString());
                            }
                        }
                    }
                    if (name != null && !patterns.isEmpty()) {
                        categories.add(new SortCategoryRules.Category(name.toString(), patterns));
                    }
                } else if (entry instanceof ConfigurationSection section) {
                    categories.add(new SortCategoryRules.Category(
                            section.getString("name", "?"), section.getStringList("match")));
                }
            }
        }
        if (categories.isEmpty()) {
            plugin.getLogger().warning("sorting.categories is empty or malformed; using built-in category order.");
            return SortCategoryRules.defaults();
        }
        return new SortCategoryRules(categories);
    }

    // ---- linked workbench -----------------------------------------------------

    /** How the head display is rendered over the table. All live-tunable via /craftbridge workbench display. */
    public record WorkbenchDisplay(ItemDisplay.ItemDisplayTransform transform, float scale,
                                   double offsetX, double offsetY, double offsetZ, float yawOffset) {
        @Override
        public String toString() {
            return "transform=" + transform + " scale=" + scale + " offset=(" + offsetX + ", " + offsetY + ", " + offsetZ
                    + ") yaw-offset=" + yawOffset;
        }
    }

    public int workbenchRadius() {
        return radius(com.dierks.craftbridge.workbench.BlockKind.WORKBENCH);
    }

    public int radius(com.dierks.craftbridge.workbench.BlockKind kind) {
        return Math.max(1, Math.min(32, raw.getInt(kind.configSection() + ".radius", 8)));
    }

    /**
     * Base64 {@code textures} value for a kind's head, or "" for none. An unset or blank
     * value means "the built-in look for this block"; {@code none} turns the head off and
     * shows {@code display-item} instead.
     */
    public String headTexture(com.dierks.craftbridge.workbench.BlockKind kind) {
        String configured = raw.getString(kind.configSection() + ".head-texture", "");
        if (configured == null || configured.isBlank()) {
            return kind.defaultHeadTexture();
        }
        return configured.trim().equalsIgnoreCase("none") ? "" : configured.trim();
    }

    /** Item shown by the display (and used as the place-item) when a kind has no head texture. */
    public Material displayMaterial(com.dierks.craftbridge.workbench.BlockKind kind) {
        String name = raw.getString(kind.configSection() + ".display-item",
                kind == com.dierks.craftbridge.workbench.BlockKind.COMBO_CHEST ? "CHEST" : "PLAYER_HEAD");
        Material m = Material.matchMaterial(name == null ? "" : name);
        return m != null && m.isItem() ? m : Material.CHEST;
    }

    public WorkbenchDisplay displayFor(com.dierks.craftbridge.workbench.BlockKind kind) {
        String base = kind.configSection() + ".display.";
        // Both kinds default to a head model now, so both use the head geometry; a kind
        // switched to display-item ("head-texture: none") wants scale ~1.16 at y 0.5.
        ItemDisplay.ItemDisplayTransform transform;
        String t = raw.getString(base + "transform", "NONE");
        try {
            transform = ItemDisplay.ItemDisplayTransform.valueOf(t.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning(base + "transform '" + t + "' is not valid; using NONE.");
            transform = ItemDisplay.ItemDisplayTransform.NONE;
        }
        return new WorkbenchDisplay(transform,
                (float) raw.getDouble(base + "scale", 2.02),
                raw.getDouble(base + "offset-x", 0.5),
                raw.getDouble(base + "offset-y", 1.005),
                raw.getDouble(base + "offset-z", 0.5),
                (float) raw.getDouble(base + "yaw-offset", 0));
    }

    /** What the display over a Linked Workbench or Combo Chest shows. */
    public enum DisplayMode {
        /** The block's model from CraftBridge's resource pack, shown only to players who loaded it. */
        MODEL,
        /** The textured head (or display-item), shown to everyone. */
        HEAD
    }

    /**
     * The look actually used: {@link #configuredDisplayMode}, except that the model falls back to
     * the head while no way to send the pack is set up (resource-pack off, or neither a url nor
     * the built-in host), so a server upgraded without uploading the pack keeps its heads.
     */
    public DisplayMode displayMode(com.dierks.craftbridge.workbench.BlockKind kind) {
        DisplayMode mode = configuredDisplayMode(kind);
        if (mode == DisplayMode.MODEL && !resourcePackDeliverable()) {
            return DisplayMode.HEAD;
        }
        return mode;
    }

    /** Whether the settings name a way to send the pack: enabled, with a url or the built-in host. */
    public boolean resourcePackDeliverable() {
        return resourcePackEnabled() && (!resourcePackUrl().isEmpty() || resourcePackHostEnabled());
    }

    /** {@code <kind>.display.mode} as written; anything but "head" is the model. */
    public DisplayMode configuredDisplayMode(com.dierks.craftbridge.workbench.BlockKind kind) {
        String path = kind.configSection() + ".display.mode";
        String mode = raw.getString(path, "model");
        if (mode != null && mode.trim().equalsIgnoreCase("head")) {
            return DisplayMode.HEAD;
        }
        if (mode != null && !mode.trim().equalsIgnoreCase("model") && warned.add(path)) {
            // Read on every chunk load (the display sweep), so said once per load of the config.
            plugin.getLogger().warning(path + " '" + mode + "' is not model or head; using model.");
        }
        return DisplayMode.MODEL;
    }

    /** {@code <kind>.display.model-scale}: the model's size over the real block (mode: model). */
    public float modelScale(com.dierks.craftbridge.workbench.BlockKind kind) {
        double scale = raw.getDouble(kind.configSection() + ".display.model-scale", 1.002);
        return (float) Math.max(0.5, Math.min(2.0, scale));
    }

    /**
     * {@code <kind>.display.invisible-block}: an invisible barrier under the display (true, the
     * default), so the model can be any shape, or the vanilla block as before 0.16 (false).
     */
    public boolean invisibleBlock(com.dierks.craftbridge.workbench.BlockKind kind) {
        return raw.getBoolean(kind.configSection() + ".display.invisible-block", true);
    }

    /** The block a placed block of this kind stands on now: {@link #invisibleBlock} decides. */
    public org.bukkit.Material worldBlock(com.dierks.craftbridge.workbench.BlockKind kind) {
        return kind.worldBlock(invisibleBlock(kind));
    }

    public boolean workbenchRespectProtection() {
        return raw.getBoolean("linked-workbench.respect-protection", true);
    }

    /** Show nearby storage in the player's empty inventory slots (packet-only) while a linked table is open. */
    public boolean workbenchPhantomSlots() {
        return raw.getBoolean("linked-workbench.phantom-slots", true);
    }

    /** Empty slots left free of phantoms so JEI can still shuffle items out of the grid. */
    public int workbenchPhantomReserve() {
        return Math.max(0, Math.min(9, raw.getInt("linked-workbench.phantom-reserve-empty-slots", 2)));
    }

    public WorkbenchDisplay workbenchDisplay() {
        return displayFor(com.dierks.craftbridge.workbench.BlockKind.WORKBENCH);
    }

    public boolean recipeEnabled(com.dierks.craftbridge.workbench.BlockKind kind) {
        return recipeEnabled(kind.configSection());
    }

    public List<String> recipeShape(com.dierks.craftbridge.workbench.BlockKind kind) {
        return recipeShape(kind.configSection(), kind.defaultRecipeShape());
    }

    public Map<Character, Material> recipeIngredients(com.dierks.craftbridge.workbench.BlockKind kind) {
        return recipeIngredients(kind.configSection(), kind.defaultRecipeIngredients());
    }

    /** {@code <section>.recipe.enabled}, for any block or item with a configurable recipe. */
    public boolean recipeEnabled(String section) {
        return raw.getBoolean(section + ".recipe.enabled", true);
    }

    public List<String> recipeShape(String section, List<String> defaults) {
        List<String> shape = raw.getStringList(section + ".recipe.shape");
        return shape.isEmpty() ? defaults : shape;
    }

    public Map<Character, Material> recipeIngredients(String section, Map<Character, Material> defaults) {
        Map<Character, Material> out = new LinkedHashMap<>();
        // Not getConfigurationSection: when the file lacks the map it creates a new, empty one
        // in the live config instead of returning null, and the next saveConfig() (any
        // "/craftbridge ... display" tweak) wrote that "ingredients: {}" to disk.
        if (!(raw.get(section + ".recipe.ingredients", null) instanceof ConfigurationSection map)) {
            return defaults;
        }
        for (String key : map.getKeys(false)) {
            String name = map.getString(key, "");
            Material material = Material.matchMaterial(name);
            if (key.length() != 1 || material == null) {
                plugin.getLogger().warning(section + ".recipe.ingredients." + key + " = '" + name + "' is not valid; ignored.");
                continue;
            }
            out.put(key.charAt(0), material);
        }
        return out;
    }

    // ---- golem chests ----------------------------------------------------------------

    /** Golem chests: the marker item, its recipe, and the keep-one-per-slot rule on marked containers. */
    public boolean golemChestsEnabled() {
        return raw.getBoolean("golem-chests.enabled", true);
    }

    /** The particle a marked container shows to a player holding the marker; null turns them off. */
    public org.bukkit.Particle golemParticle() {
        String name = raw.getString("golem-chests.particle", "WAX_ON");
        if (name == null || name.isBlank() || name.equalsIgnoreCase("none")) {
            return null;
        }
        try {
            org.bukkit.Particle particle = org.bukkit.Particle.valueOf(name.trim().toUpperCase(Locale.ROOT));
            if (particle.getDataType() == Void.class) {
                return particle;
            }
            plugin.getLogger().warning("golem-chests.particle " + particle + " needs extra data (a colour, a"
                    + " block...); pick one that does not, such as WAX_ON or HAPPY_VILLAGER. Using WAX_ON.");
        } catch (IllegalArgumentException ex) {
            plugin.getLogger().warning("golem-chests.particle '" + name + "' is not a particle; using WAX_ON.");
        }
        return org.bukkit.Particle.WAX_ON;
    }

    /** How far (in blocks) from a player holding the marker marked containers show their particles. */
    public int golemRadius() {
        return Math.max(1, Math.min(32, raw.getInt("golem-chests.radius", 16)));
    }

    // ---- resource pack ---------------------------------------------------------------

    /** {@code resource-pack.enabled}: offer the pack to Java players at all. */
    public boolean resourcePackEnabled() {
        return raw.getBoolean("resource-pack.enabled", true);
    }

    /** {@code resource-pack.required}: kick players who decline. */
    public boolean resourcePackRequired() {
        return raw.getBoolean("resource-pack.required", true);
    }

    /**
     * {@code resource-pack.id}: the pack's id on the client. Fixed, so a new build (same id, new
     * hash) replaces the pack instead of stacking a second one.
     */
    public java.util.UUID resourcePackId() {
        String id = raw.getString("resource-pack.id", "");
        if (id != null && !id.isBlank()) {
            try {
                return java.util.UUID.fromString(id.trim());
            } catch (IllegalArgumentException ex) {
                if (warned.add("resource-pack.id")) {
                    plugin.getLogger().warning("resource-pack.id '" + id + "' is not a UUID; using "
                            + com.dierks.craftbridge.pack.PackFiles.JAVA_PACK_ID + ".");
                }
            }
        }
        return com.dierks.craftbridge.pack.PackFiles.JAVA_PACK_ID;
    }

    /** {@code resource-pack.priority}: pack source ids, highest first; a conflict goes to the higher one. */
    public List<String> resourcePackPriority() {
        return raw.getStringList("resource-pack.priority");
    }

    /**
     * {@code resource-pack.host.public-url}, trimmed: the whole address the built-in web server is
     * reached at (e.g. {@code http://mc.lilahcraft.com:8765}); blank uses public-address and port.
     */
    public String resourcePackPublicUrl() {
        String url = raw.getString("resource-pack.host.public-url", "");
        return url == null ? "" : url.trim();
    }

    /** The MiniMessage text on the client's download prompt; blank for none. */
    public String resourcePackPrompt() {
        return raw.getString("resource-pack.prompt", "");
    }

    /** {@code resource-pack.url}, trimmed; blank when the pack is not hosted elsewhere. */
    public String resourcePackUrl() {
        String url = raw.getString("resource-pack.url", "");
        return url == null ? "" : url.trim();
    }

    /** {@code resource-pack.host.enabled}: run the built-in web server (only while url is blank). */
    public boolean resourcePackHostEnabled() {
        return raw.getBoolean("resource-pack.host.enabled", false);
    }

    public int resourcePackHostPort() {
        int port = raw.getInt("resource-pack.host.port", 8765);
        return port < 1 || port > 65535 ? 8765 : port;
    }

    /** {@code resource-pack.host.public-address}, trimmed; blank when unset. */
    public String resourcePackPublicAddress() {
        String address = raw.getString("resource-pack.host.public-address", "");
        return address == null ? "" : address.trim();
    }

    /** {@code bedrock.show-displays}: show model displays to Bedrock players (GeyserDisplayEntity). */
    public boolean bedrockShowDisplays() {
        return raw.getBoolean("bedrock.show-displays", false);
    }

    /**
     * {@code bedrock.geyser-folder}, trimmed: Geyser's data folder when it runs elsewhere on this
     * machine (a proxy), where {@code /craftbridge geyser export} copies its files; blank when unset.
     */
    public String bedrockGeyserFolder() {
        String folder = raw.getString("bedrock.geyser-folder", "");
        return folder == null ? "" : folder.trim();
    }

    // ---- custom items ----------------------------------------------------------------

    /** {@code custom-items.placeable}: false (the default) refuses to place custom items built on blocks. */
    public boolean customItemsPlaceable() {
        return raw.getBoolean("custom-items.placeable", false);
    }

    // ---- middle-click sorting --------------------------------------------------------

    /** Whether players may middle-click to sort at all (it needs the CraftBridge-Client mod). */
    public boolean sortMiddleClickAllowed() {
        return raw.getBoolean("sorting.middle-click.allowed", true);
    }

    /** The per-player default of the middle-click toggle in /sort settings. */
    public boolean sortMiddleClickDefault() {
        return raw.getBoolean("sorting.middle-click.default", true);
    }
}
