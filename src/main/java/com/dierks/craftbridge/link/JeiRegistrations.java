package com.dierks.craftbridge.link;

import com.dierks.craftbridge.api.CraftBridgeJei;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * What other plugins told CraftBridge through {@link CraftBridgeJei}: the keys that name their
 * items, the items JEI should list, and what their recipes' slots really take.
 *
 * <p>Kept by the plugin rather than by the link feature, so a registration made in another
 * plugin's {@code onEnable} survives {@code /craftbridge reload} and does not depend on whether
 * the link is switched on. Nothing here talks to a player: the link reads it when it builds a
 * list. A disabled plugin's registrations stay stored and are simply not read, so a plugin
 * that is reloaded and registers again replaces its own entries.
 *
 * <p>Read and written on the server thread only, like every registration API in Bukkit.
 */
public final class JeiRegistrations implements CraftBridgeJei {

    /** The most items one plugin's function may contribute to a list; the rest are dropped. */
    static final int ITEMS_PER_PLUGIN = 1024;

    /** A recipe's slots as a plugin described them, and whose description it is. */
    record Described(Plugin plugin, List<List<ItemStack>> slots) {
    }

    private final Map<String, Plugin> plugins = new LinkedHashMap<>();
    private final Map<String, List<String>> identityKeys = new LinkedHashMap<>();
    private final Map<String, Function<Player, ? extends Collection<ItemStack>>> items = new LinkedHashMap<>();
    private final Map<NamespacedKey, Described> recipes = new LinkedHashMap<>();
    private Runnable refresh = () -> {
    };

    /** What {@link #requestRefresh()} runs; the plugin points it at its {@code ClientRefresh}. */
    public void onRefresh(Runnable refresh) {
        this.refresh = refresh == null ? () -> {
        } : refresh;
    }

    // ---- the API ---------------------------------------------------------------------

    @Override
    public void registerIdentity(Plugin plugin, Collection<NamespacedKey> keys) {
        String owner = remember(plugin);
        List<String> names = new ArrayList<>();
        if (keys != null) {
            for (NamespacedKey key : keys) {
                if (key != null && !names.contains(key.toString())) {
                    names.add(key.toString());
                }
            }
        }
        if (names.isEmpty()) {
            identityKeys.remove(owner);
        } else {
            identityKeys.put(owner, List.copyOf(names));
        }
    }

    @Override
    public void registerItems(Plugin plugin, Function<Player, ? extends Collection<ItemStack>> function) {
        String owner = remember(plugin);
        if (function == null) {
            items.remove(owner);
        } else {
            items.put(owner, function);
        }
    }

    @Override
    public void describeRecipe(Plugin plugin, NamespacedKey recipe, List<? extends Collection<ItemStack>> slots) {
        remember(plugin);
        Objects.requireNonNull(recipe, "recipe");
        if (slots == null) {
            recipes.remove(recipe);
            return;
        }
        if (slots.size() > LinkProtocol.MAX_RECIPE_SLOTS) {
            throw new IllegalArgumentException(recipe + ": " + slots.size() + " slots, but a recipe has at most "
                    + LinkProtocol.MAX_RECIPE_SLOTS);
        }
        List<List<ItemStack>> copy = new ArrayList<>(slots.size());
        for (Collection<ItemStack> slot : slots) {
            List<ItemStack> stacks = new ArrayList<>();
            if (slot != null) {
                if (slot.size() > LinkProtocol.MAX_SLOT_CHOICES) {
                    throw new IllegalArgumentException(recipe + ": a slot lists " + slot.size()
                            + " stacks, at most " + LinkProtocol.MAX_SLOT_CHOICES + " are shown");
                }
                for (ItemStack stack : slot) {
                    if (stack != null && !stack.isEmpty()) {
                        stacks.add(stack.asOne());
                    }
                }
            }
            copy.add(List.copyOf(stacks));
        }
        recipes.put(recipe, new Described(plugin, List.copyOf(copy)));
    }

    @Override
    public void requestRefresh() {
        refresh.run();
    }

    private String remember(Plugin plugin) {
        Objects.requireNonNull(plugin, "plugin");
        plugins.put(plugin.getName(), plugin);
        return plugin.getName();
    }

    // ---- what the link reads ---------------------------------------------------------

    /** Every key an enabled plugin named, in registration order, each once. */
    public List<String> identityKeys() {
        Set<String> keys = new LinkedHashSet<>();
        identityKeys.forEach((owner, names) -> {
            if (enabled(owner)) {
                keys.addAll(names);
            }
        });
        return List.copyOf(keys);
    }

    /** The item functions of the enabled plugins, by plugin name, in registration order. */
    Map<String, Function<Player, ? extends Collection<ItemStack>>> itemFunctions() {
        Map<String, Function<Player, ? extends Collection<ItemStack>>> out = new LinkedHashMap<>();
        items.forEach((owner, function) -> {
            if (enabled(owner)) {
                out.put(owner, function);
            }
        });
        return out;
    }

    /** How an enabled plugin described this recipe's slots, or null. */
    Described described(NamespacedKey recipe) {
        Described described = recipes.get(recipe);
        return described != null && described.plugin().isEnabled() ? described : null;
    }

    /** One line for {@code /craftbridge jei}: who registered what. */
    public String summary() {
        return identityKeys().size() + " identity key(s), " + itemFunctions().size() + " plugin(s) listing items, "
                + recipes.values().stream().filter(d -> d.plugin().isEnabled()).count() + " described recipe(s)";
    }

    private boolean enabled(String owner) {
        Plugin plugin = plugins.get(owner);
        return plugin != null && plugin.isEnabled();
    }
}
