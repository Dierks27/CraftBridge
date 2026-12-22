package com.dierks.craftbridge.link;

import com.dierks.craftbridge.CraftBridgePlugin;
import com.dierks.craftbridge.util.Items;
import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.BlastingRecipe;
import org.bukkit.inventory.CampfireRecipe;
import org.bukkit.inventory.CookingRecipe;
import org.bukkit.inventory.FurnaceRecipe;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.SmokingRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Builds, for one player, the two things their JEI is sent about the server's custom items:
 * the item catalog (one tile each) and the recipes with the exact stacks every slot takes.
 *
 * <p><b>Why the recipes are sent at all.</b> {@code fabric:recipe_sync} carries every recipe
 * through vanilla's own serializers, and those keep a result's components but reduce an
 * ingredient to its item type: a Brownie arrives as "bone meal + brick + brick", because
 * Batter and Chocolate are dressed-up bone meal and brick. Here the stacks are read from the
 * server's copy of the recipe ({@link RecipeChoice.ExactChoice} keeps them), or from what the
 * recipe's plugin said through {@code CraftBridgeJei.describeRecipe} when it had to register
 * plain materials, and sent whole.
 *
 * <p>Only recipes outside the {@code minecraft} namespace are read: vanilla's are already
 * right on the client. Everything is bounded, and a recipe or a plugin that throws costs that
 * one entry, never the list.
 */
final class JeiDisplays {

    /**
     * How many custom items the catalog will carry. A textured head costs the best part of a
     * kilobyte, and this whole thing goes out in one custom payload, so a server with a
     * recipe-heavy plugin gets a bounded list and a warning rather than a refused packet.
     */
    static final int CATALOG_LIMIT = 512;
    /** What the catalog carried before 0.20, and still carries for a mod from before then. */
    static final int LEGACY_CATALOG_LIMIT = 256;
    /** And how many bytes of item blobs, well inside the 1 MiB custom-payload ceiling. */
    static final int CATALOG_BYTES = 768 * 1024;
    /** A backstop on the recipe walk itself, so a misbehaving iterator cannot hang the join. */
    static final int RECIPE_SCAN_LIMIT = 20_000;
    /** The most recipes sent to one player. */
    static final int RECIPE_LIMIT = 2048;
    /** The most stacks shown for one slot: enough for a tag's worth of planks. */
    static final int SLOT_CHOICES = 32;
    /** Each part of the recipes stays near this size, a quarter of the payload ceiling. */
    static final int PART_BYTES = 256 * 1024;
    /** And there are at most this many parts: 2 MiB of recipes is the most a join costs. */
    static final int MAX_PARTS = 8;

    /** One recipe as read from the server, before it is dressed for a player. */
    record Raw(NamespacedKey key, String kind, int width, int height, List<List<ItemStack>> slots,
               ItemStack result, int cookTime, float experience) {
    }

    /** What to send one player. {@code catalog} is null when there is nothing to list. */
    record Built(LinkProtocol.ItemCatalog catalog, int catalogDropped, RecipeParts.Packed recipes) {
    }

    private final CraftBridgePlugin plugin;
    private final ItemBlobs blobs;
    private final Function<ItemStack, byte[]> blob;
    private final JeiRegistrations registrations;
    /** Recipes whose description did not fit, each reported once. */
    private final Set<NamespacedKey> misdescribed = new HashSet<>();
    /** Plugins whose item function threw, each reported once. */
    private final Set<String> failedFunctions = new HashSet<>();

    JeiDisplays(CraftBridgePlugin plugin, ItemBlobs blobs, Function<ItemStack, byte[]> blob,
                JeiRegistrations registrations) {
        this.plugin = plugin;
        this.blobs = blobs;
        this.blob = blob;
        this.registrations = registrations;
    }

    /**
     * @param own         CraftBridge's own custom items (its blocks, its recipes' results, every
     *                    defined custom item)
     * @param seesModels  whether this player's client loaded the server's resource pack
     * @param withRecipes false for a client that does not take recipes (a mod before 0.5.0),
     *                    which is sent the catalog exactly as CraftBridge 0.19 built it
     */
    Built build(Player player, List<ItemStack> own, boolean seesModels, boolean withRecipes) {
        List<Raw> recipes = readRecipes();
        if (!withRecipes) {
            return new Built(legacyCatalog(own, recipes), 0, null);
        }
        List<ItemStack> listed = listedFor(player);

        List<ItemStack> found = new ArrayList<>();
        for (ItemStack stack : own) {
            if (!Items.isEmpty(stack)) {
                found.add(stack.asOne());
            }
        }
        for (Raw raw : recipes) {
            if (isDressedUp(raw.result())) {
                found.add(raw.result().asOne());
            }
        }
        // After every result: an item that is only ever an ingredient is the last to lose its
        // tile when the list is full.
        for (Raw raw : recipes) {
            for (List<ItemStack> slot : raw.slots()) {
                for (ItemStack stack : slot) {
                    if (isDressedUp(stack)) {
                        found.add(stack.asOne());
                    }
                }
            }
        }

        Map<ItemStack, ItemIdentity.Facts> factsCache = new HashMap<>();
        DisplayPlan<ItemStack> plan = new DisplayPlan<>(new BukkitStacks(factsCache), listed, found,
                registrations.identityKeys(), seesModels, CATALOG_LIMIT);

        List<LinkProtocol.CatalogEntry> entries = new ArrayList<>();
        int bytes = 0;
        int dropped = plan.dropped();
        for (DisplayPlan.Tile<ItemStack> tile : plan.tiles()) {
            byte[] encoded;
            try {
                encoded = blob.apply(tile.stack());
            } catch (RuntimeException ex) {
                dropped++; // an item the codec will not write is one item, not the catalog
                continue;
            }
            if (bytes + encoded.length > CATALOG_BYTES) {
                dropped++;
                continue;
            }
            bytes += encoded.length;
            entries.add(new LinkProtocol.CatalogEntry(encoded, name(tile.stack()), tile.distinguishingKeys()));
        }
        LinkProtocol.ItemCatalog catalog = entries.isEmpty() ? null : new LinkProtocol.ItemCatalog(entries);
        return new Built(catalog, dropped, pack(recipes, plan));
    }

    /**
     * The catalog for a mod from before 0.5.0: CraftBridge's own items and every dressed-up
     * recipe result, each distinct stack once, with no keys. That mod tells unnamed items apart
     * by every component and looks its tiles' recipes up among the synced ones, so its tiles
     * have to be the stacks those recipes make, in the look they make them in: choosing a look
     * for the player here would leave such a tile with no recipe. It gets what it always got.
     */
    private LinkProtocol.ItemCatalog legacyCatalog(List<ItemStack> own, List<Raw> recipes) {
        Set<ItemStack> stacks = new java.util.LinkedHashSet<>();
        for (ItemStack stack : own) {
            if (!Items.isEmpty(stack)) {
                stacks.add(stack.asOne());
            }
        }
        for (Raw raw : recipes) {
            if (isDressedUp(raw.result())) {
                stacks.add(raw.result().asOne());
            }
        }
        List<LinkProtocol.CatalogEntry> entries = new ArrayList<>();
        for (ItemStack stack : stacks) {
            if (entries.size() >= LEGACY_CATALOG_LIMIT) {
                break;
            }
            try {
                entries.add(new LinkProtocol.CatalogEntry(blob.apply(stack), Items.describe(stack), List.of()));
            } catch (RuntimeException ex) {
                // an item the codec will not write is one item, not the catalog
            }
        }
        return entries.isEmpty() ? null : new LinkProtocol.ItemCatalog(entries);
    }

    // ---- items -----------------------------------------------------------------------

    /** What plugins listed for this player, each stack once. A function that throws is skipped. */
    private List<ItemStack> listedFor(Player player) {
        List<ItemStack> listed = new ArrayList<>();
        registrations.itemFunctions().forEach((owner, function) -> {
            try {
                Collection<ItemStack> stacks = function.apply(player);
                if (stacks == null) {
                    return;
                }
                int taken = 0;
                for (ItemStack stack : stacks) {
                    if (taken >= JeiRegistrations.ITEMS_PER_PLUGIN) {
                        break;
                    }
                    if (!Items.isEmpty(stack)) {
                        listed.add(stack.asOne());
                        taken++;
                    }
                }
            } catch (RuntimeException | LinkageError ex) {
                if (failedFunctions.add(owner)) {
                    plugin.getLogger().warning("CraftBridge client link: " + owner + "'s item list for JEI threw ("
                            + ex + "); its items are left out until it stops.");
                }
            }
        });
        return listed;
    }

    /**
     * Is this a plugin's invention rather than an ordinary item? A recipe whose result is a
     * plain torch needs no entry: JEI has a tile for a torch already, and adding a second one
     * would only clutter the list. Only a stack the server dressed up (a name, lore, plugin
     * data, a head texture, a model) is something JEI cannot know about on its own.
     */
    static boolean isDressedUp(ItemStack stack) {
        if (Items.isEmpty(stack)) {
            return false;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        if (meta.hasDisplayName() || meta.hasItemName() || meta.hasLore() || meta.hasCustomModelData()
                || meta.hasItemModel()) {
            return true;
        }
        if (!meta.getPersistentDataContainer().isEmpty()) {
            return true;
        }
        return meta instanceof SkullMeta skull && skull.getPlayerProfile() != null;
    }

    /** The name the catalog lists a stack under: its custom name, its item name, or its material. */
    private static String name(ItemStack stack) {
        ItemMeta meta = stack.getItemMeta();
        if (meta != null && !meta.hasDisplayName() && meta.hasItemName()) {
            return PlainTextComponentSerializer.plainText().serialize(meta.itemName());
        }
        return Items.describe(stack);
    }

    /** {@link DisplayPlan}'s view of a Bukkit stack. */
    private final class BukkitStacks implements DisplayPlan.Stacks<ItemStack> {
        private final Map<ItemStack, ItemIdentity.Facts> cache;

        BukkitStacks(Map<ItemStack, ItemIdentity.Facts> cache) {
            this.cache = cache;
        }

        @Override
        public ItemIdentity.Facts facts(ItemStack stack) {
            return cache.computeIfAbsent(stack, blobs::facts);
        }

        @Override
        public boolean hasPackModel(ItemStack stack) {
            if (!stack.isDataOverridden(DataComponentTypes.ITEM_MODEL)) {
                return false;
            }
            Key model = stack.getData(DataComponentTypes.ITEM_MODEL);
            // A minecraft: model is in every client; anything else comes from a resource pack.
            return model != null && !Key.MINECRAFT_NAMESPACE.equals(model.namespace());
        }

        @Override
        public ItemStack withoutPackModel(ItemStack stack) {
            ItemStack plain = stack.clone();
            plain.resetData(DataComponentTypes.ITEM_MODEL);
            return plain;
        }

        @Override
        public int count(ItemStack stack) {
            return stack.getAmount();
        }

        @Override
        public ItemStack withCount(ItemStack stack, int count) {
            return stack.asQuantity(count);
        }
    }

    // ---- recipes ---------------------------------------------------------------------

    /** Every recipe on the server that is not vanilla's and is of a kind JEI is shown. */
    List<Raw> readRecipes() {
        List<Raw> out = new ArrayList<>();
        try {
            Iterator<Recipe> recipes = Bukkit.recipeIterator();
            // Bounded independently of the iterator: a next() that throws without advancing
            // would otherwise spin here forever, and this runs on the main thread.
            for (int seen = 0; seen < RECIPE_SCAN_LIMIT && recipes.hasNext(); seen++) {
                try {
                    // A recipe another plugin registered badly throws from next(), not from
                    // hasNext(), so one bad entry must not cost us the rest of the list.
                    Recipe recipe = recipes.next();
                    if (!(recipe instanceof Keyed keyed) || NamespacedKey.MINECRAFT.equals(keyed.getKey().getNamespace())) {
                        continue;
                    }
                    Raw raw = read(keyed.getKey(), recipe);
                    if (raw != null) {
                        out.add(raw);
                    }
                } catch (RuntimeException ex) {
                    // skip this one
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            // Whatever we gathered before it went wrong is still worth sending.
            plugin.debug("CraftBridge client link: stopped reading the server's recipes (" + ex + ")");
        }
        return out;
    }

    /**
     * One recipe with the stacks each slot takes, or null for a kind that is not shown (a
     * stonecutter, a smithing table, a special recipe) or one with nothing to show. A kind
     * that is not shown still contributes its result to the catalog: see {@link #resultOnly}.
     */
    private Raw read(NamespacedKey key, Recipe recipe) {
        ItemStack result = recipe.getResult();
        if (Items.isEmpty(result)) {
            return null;
        }
        String kind;
        int width = 0;
        int height = 0;
        int cookTime = 0;
        float experience = 0;
        List<RecipeChoice> choices = new ArrayList<>();
        if (recipe instanceof ShapedRecipe shaped) {
            kind = LinkProtocol.KIND_SHAPED;
            String[] shape = shaped.getShape();
            Map<Character, RecipeChoice> byChar = shaped.getChoiceMap();
            height = shape.length;
            for (String row : shape) {
                width = Math.max(width, row.length());
            }
            for (String row : shape) {
                for (int col = 0; col < width; col++) {
                    choices.add(col < row.length() ? byChar.get(row.charAt(col)) : null);
                }
            }
        } else if (recipe instanceof ShapelessRecipe shapeless) {
            kind = LinkProtocol.KIND_SHAPELESS;
            choices.addAll(shapeless.getChoiceList());
        } else if (recipe instanceof CookingRecipe<?> cooking) {
            if (recipe instanceof FurnaceRecipe) {
                kind = LinkProtocol.KIND_SMELTING;
            } else if (recipe instanceof SmokingRecipe) {
                kind = LinkProtocol.KIND_SMOKING;
            } else if (recipe instanceof BlastingRecipe) {
                kind = LinkProtocol.KIND_BLASTING;
            } else if (recipe instanceof CampfireRecipe) {
                kind = LinkProtocol.KIND_CAMPFIRE;
            } else {
                return resultOnly(key, result);
            }
            choices.add(cooking.getInputChoice());
            cookTime = Math.max(0, cooking.getCookingTime());
            experience = Math.max(0, cooking.getExperience());
        } else {
            return resultOnly(key, result);
        }
        if (choices.isEmpty() || choices.size() > LinkProtocol.MAX_RECIPE_SLOTS || width > 3 || height > 3) {
            return resultOnly(key, result);
        }

        JeiRegistrations.Described described = registrations.described(key);
        if (described != null && described.slots().size() != choices.size()) {
            if (misdescribed.add(key)) {
                plugin.getLogger().warning("CraftBridge client link: " + described.plugin().getName() + " described "
                        + key + " with " + described.slots().size() + " slot(s), but the registered recipe has "
                        + choices.size() + "; showing it as registered.");
            }
            described = null;
        }
        List<List<ItemStack>> slots = new ArrayList<>(choices.size());
        for (int i = 0; i < choices.size(); i++) {
            List<ItemStack> told = described == null ? List.of() : described.slots().get(i);
            slots.add(told.isEmpty() ? stacksOf(choices.get(i)) : told);
        }
        return new Raw(key, kind, width, height, slots, result.clone(), cookTime, experience);
    }

    /** A recipe of a kind that is not shown: kept for its result, with no slots. */
    private static Raw resultOnly(NamespacedKey key, ItemStack result) {
        return new Raw(key, "", 0, 0, List.of(), result.clone(), 0, 0);
    }

    /** The stacks a choice takes: an exact choice's own stacks, a material choice's plain items. */
    static List<ItemStack> stacksOf(RecipeChoice choice) {
        List<ItemStack> out = new ArrayList<>();
        if (choice instanceof RecipeChoice.ExactChoice exact) {
            for (ItemStack stack : exact.getChoices()) {
                if (!Items.isEmpty(stack)) {
                    out.add(stack.asOne());
                }
            }
        } else if (choice instanceof RecipeChoice.MaterialChoice material) {
            for (Material type : inOrder(material.getChoices())) {
                if (type.isItem() && !type.isAir()) {
                    out.add(new ItemStack(type));
                }
            }
        }
        // Anything else (an empty choice, a kind of choice a later Paper adds) lists nothing,
        // and a recipe with nothing to show in any slot is left out.
        return out;
    }

    /**
     * The materials in an order of their own. A choice made from a tag ("any wool") lists them in
     * whatever order a set gives them, another one each time the server starts; the client took
     * that for changed recipes and restarted JEI on the first join after every server start.
     */
    static List<Material> inOrder(Collection<Material> choices) {
        return choices.stream().filter(Objects::nonNull).sorted().toList();
    }

    /** Dress the recipes for this player and pack them into parts. */
    private RecipeParts.Packed pack(List<Raw> recipes, DisplayPlan<ItemStack> plan) {
        // Recipes with a custom item in them first: if the limit bites, the ones the client
        // already shows correctly from the synced copy are the ones to lose.
        List<RecipeParts.Display> custom = new ArrayList<>();
        List<RecipeParts.Display> plain = new ArrayList<>();
        for (Raw raw : recipes) {
            if (raw.kind().isEmpty()) {
                continue;
            }
            try {
                boolean dressed = isDressedUp(raw.result());
                boolean any = false;
                List<List<byte[]>> slots = new ArrayList<>(raw.slots().size());
                for (List<ItemStack> slot : raw.slots()) {
                    List<byte[]> encoded = new ArrayList<>();
                    for (ItemStack stack : plan.showSlot(slot, SLOT_CHOICES)) {
                        dressed |= isDressedUp(stack);
                        encoded.add(blob.apply(stack));
                    }
                    any |= !encoded.isEmpty();
                    slots.add(encoded);
                }
                if (!any) {
                    continue; // nothing readable in any slot: the client's own copy is no worse
                }
                (dressed ? custom : plain).add(new RecipeParts.Display(raw.key().toString(), raw.kind(),
                        raw.width(), raw.height(), slots, blob.apply(plan.show(raw.result())), raw.cookTime(),
                        Math.round(raw.experience() * 1000f)));
            } catch (RuntimeException ex) {
                plugin.debug("CraftBridge client link: left " + raw.key() + " out of the recipes (" + ex + ")");
            }
        }
        List<RecipeParts.Display> all = new ArrayList<>(custom);
        all.addAll(plain);
        int over = Math.max(0, all.size() - RECIPE_LIMIT);
        if (over > 0) {
            all = all.subList(0, RECIPE_LIMIT);
        }
        RecipeParts.Packed packed = RecipeParts.pack(all, PART_BYTES, MAX_PARTS);
        return over == 0 ? packed : new RecipeParts.Packed(packed.parts(), packed.recipes(), packed.dropped() + over);
    }
}
