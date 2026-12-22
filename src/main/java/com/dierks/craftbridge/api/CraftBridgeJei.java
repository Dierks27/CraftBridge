package com.dierks.craftbridge.api;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.util.Collection;
import java.util.List;
import java.util.function.Function;

/**
 * What players running the CraftBridge-Client mod see in JEI: a tile for each of your custom
 * items, and your recipes with the real ingredients in their slots. CraftBridge already finds
 * most of it by reading the server's recipes; a plugin uses this to fill in what cannot be read
 * from there.
 *
 * <p>Look it up on enable, after declaring {@code softdepend: [CraftBridge]} in plugin.yml, and
 * do nothing when it is missing:
 * <pre>{@code
 * CraftBridgeJei jei = Bukkit.getServicesManager().load(CraftBridgeJei.class);
 * if (jei != null) {
 *     jei.registerIdentity(this, List.of(new NamespacedKey(this, "food")));
 *     jei.registerItems(this, player -> everyItemAs(player));
 *     jei.describeRecipe(this, new NamespacedKey(this, "brownie"),
 *             List.of(List.of(batter), List.of(chocolate), List.of(chocolate)));
 * }
 * }</pre>
 *
 * <p>Every signature uses JDK and Bukkit types only, so a plugin with no compile dependency on
 * CraftBridge can call it by reflection (load the class through CraftBridge's class loader).
 * Players without the mod are sent nothing, and nothing here changes how a recipe matches or
 * what an item is: it is display only.
 *
 * <p>This interface is the whole API. It only grows (new methods get defaults), so a plugin
 * built against it keeps working with later CraftBridge versions.
 */
public interface CraftBridgeJei {

    /** Bumped when a method is added. 1 = CraftBridge 0.20.0. */
    int API_VERSION = 1;

    /**
     * Name the persistent-data keys that say which of your items a stack is, e.g. the key
     * holding {@code "pizza"}. A stack carrying one is then the same item to JEI whatever else
     * differs: with or without the resource pack's model, renamed on an anvil, damaged. So
     * "show recipe" on the one in a player's hand finds the recipes of the one in the list.
     *
     * <p>Without this, a named item is told apart by its custom name, and an unnamed one by its
     * custom data as a whole, which is right unless that data also holds something that differs
     * from stack to stack (an owner, a counter).
     *
     * @param plugin the plugin the keys belong to; they are forgotten while it is disabled
     * @param keys   replaces the keys this plugin named before; empty to name none
     */
    void registerIdentity(Plugin plugin, Collection<NamespacedKey> keys);

    /**
     * Add items to JEI's list, among them the ones no recipe makes (crops, seeds, drops).
     *
     * <p>The function is asked on the server thread each time the list is sent to a player, and
     * returns the items <em>as that player should see them</em>: with your resource pack's item
     * model for a player whose pack loaded, without it for one whose pack did not. What it
     * returns is also how the same item is drawn wherever it appears in a recipe sent to that
     * player, so one function is all the "look" a plugin has to supply.
     *
     * @param plugin the plugin the items belong to; they leave the list while it is disabled
     * @param items  replaces the function this plugin registered before; null to register none.
     *               A function that throws is skipped for that player and logged
     */
    void registerItems(Plugin plugin, Function<Player, ? extends Collection<ItemStack>> items);

    /**
     * Say what a registered recipe's slots really take, for a recipe that had to be registered
     * with plain materials because the plugin checks the items itself. JEI then shows "Batter",
     * not the bone meal it is built on.
     *
     * <p>The slots are in the recipe's own order: for a shapeless recipe one entry per
     * ingredient, in the order they were added; for a shaped recipe one entry per cell of its
     * shape, row by row; for a furnace, smoker, blast furnace or campfire recipe exactly one. An
     * empty entry leaves that slot as the registered recipe has it. A description that does not
     * fit the recipe is ignored and logged once.
     *
     * <p>A recipe registered with {@code RecipeChoice.ExactChoice} needs no description: the
     * exact stacks are read from the recipe.
     *
     * @param plugin the plugin the recipe belongs to; the description is ignored while it is disabled
     * @param recipe the key the recipe is registered under
     * @param slots  replaces an earlier description of this recipe; null to remove it. At most
     *               9 slots of at most 64 stacks each
     * @throws IllegalArgumentException when there are more slots or stacks than that
     */
    void describeRecipe(Plugin plugin, NamespacedKey recipe, List<? extends Collection<ItemStack>> slots);

    /**
     * Send the list and the recipes again to every player with the mod. Call it when what you
     * registered changes while the server runs (registrations made in {@code onEnable} need no
     * call). Requests close together are combined into one send, about half a second after the
     * last of them, together with the recipe sync if recipes changed in the same moment.
     */
    void requestRefresh();
}
