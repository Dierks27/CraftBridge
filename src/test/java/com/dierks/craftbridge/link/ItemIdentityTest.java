package com.dierks.craftbridge.link;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What makes a held item "the same item" as a JEI tile. Both codebases keep a copy of
 * {@link ItemIdentity} and of this test: the server writes the rules, the client follows them,
 * and a held food has to land on its tile whichever look it has.
 */
class ItemIdentityTest {

    private static final String FOOD = "homecraftmanagement:food";

    private static ItemIdentity.Rules rulesFor(List<FakeStack> catalog, List<String> pdcKeys) {
        List<ItemIdentity.Facts> facts = new ArrayList<>();
        catalog.forEach(stack -> facts.add(stack.facts()));
        List<List<String>> marks = ItemIdentity.mark(facts, pdcKeys);
        List<ItemIdentity.Marked> marked = new ArrayList<>();
        for (int i = 0; i < catalog.size(); i++) {
            marked.add(new ItemIdentity.Marked(catalog.get(i).item(), marks.get(i)));
        }
        return ItemIdentity.Rules.of(marked);
    }

    private static ItemIdentity.Key key(FakeStack stack, ItemIdentity.Rules rules) {
        return ItemIdentity.key(stack.facts(), rules);
    }

    @Test
    void aHeldFoodMatchesItsTileWithOrWithoutThePackModel() {
        FakeStack pizza = FakeStack.tagged("minecraft:pumpkin_pie", FOOD, "pizza");
        ItemIdentity.Rules rules = rulesFor(List.of(pizza), List.of());
        assertEquals(key(pizza, rules), key(pizza.model("hcm:pizza"), rules));
        // And the other way round: the tile shows the pack look, the hand holds the plain one.
        ItemIdentity.Rules fromModelled = rulesFor(List.of(pizza.model("hcm:pizza")), List.of());
        assertEquals(key(pizza.model("hcm:pizza"), fromModelled), key(pizza, fromModelled));
    }

    @Test
    void twoFoodsOnTheSameBaseStayApart() {
        FakeStack batter = FakeStack.tagged("minecraft:bone_meal", FOOD, "batter");
        FakeStack dough = FakeStack.tagged("minecraft:bone_meal", FOOD, "dough");
        ItemIdentity.Rules rules = rulesFor(List.of(batter, dough), List.of());
        assertNotEquals(key(batter, rules), key(dough, rules));
        assertNull(key(FakeStack.plain("minecraft:bone_meal"), rules).subtype(), "plain bone meal is no custom item");
    }

    @Test
    void aNamedKeyDecidesEvenWhenTheRestOfTheDataDiffersOrTheItemWasRenamed() {
        FakeStack pizza = FakeStack.tagged("minecraft:pumpkin_pie", FOOD, "pizza");
        ItemIdentity.Rules rules = rulesFor(List.of(pizza), List.of(FOOD));
        assertEquals(new ItemIdentity.ByPluginData(FOOD + "=pizza"), key(pizza, rules).subtype());
        FakeStack bakedByLilah = FakeStack.tagged("minecraft:pumpkin_pie", FOOD, "pizza", "hcm:baker", "Lilah");
        assertEquals(key(pizza, rules), key(bakedByLilah, rules), "per-stack data does not split the item");
        assertEquals(key(pizza, rules), key(pizza.rename("Lilah's pizza"), rules), "nor does an anvil");
        assertEquals(key(pizza, rules), key(pizza.model("hcm:pizza").other("damaged"), rules));
        assertNotEquals(key(pizza, rules),
                key(FakeStack.tagged("minecraft:pumpkin_pie", FOOD, "brownie"), rules));
    }

    @Test
    void withoutANamedKeyPerStackDataStillSplitsAsItAlwaysDid() {
        FakeStack pizza = FakeStack.tagged("minecraft:pumpkin_pie", FOOD, "pizza");
        ItemIdentity.Rules rules = rulesFor(List.of(pizza), List.of());
        assertNotEquals(key(pizza, rules),
                key(FakeStack.tagged("minecraft:pumpkin_pie", FOOD, "pizza", "hcm:baker", "Lilah"), rules));
    }

    @Test
    void aNamedItemIsStillToldApartByItsNameAlone() {
        // The textured-head case the name rule exists for: the profile differs between the
        // recipe's copy and the one in the hand, the name does not.
        FakeStack pc = FakeStack.named("minecraft:player_head", "Personal Computer").other("profile-a");
        FakeStack held = FakeStack.named("minecraft:player_head", "Personal Computer").other("profile-b");
        ItemIdentity.Rules rules = rulesFor(List.of(pc), List.of(FOOD));
        assertEquals("Personal Computer", key(pc, rules).subtype());
        assertEquals(key(pc, rules), key(held, rules));
        assertEquals(List.of(), ItemIdentity.mark(List.of(pc.facts()), List.of(FOOD)).get(0),
                "a named item is marked with nothing: the old rule already has it right");
    }

    @Test
    void aNamedItemWithPluginDataKeepsItsNameAsItsKey() {
        FakeStack soup = new FakeStack("minecraft:beetroot_soup", "Sweet Berry Soup",
                java.util.Map.of("craftbridge:cb_item", "sweet_berry_soup"), null, null, 1);
        ItemIdentity.Rules rules = rulesFor(List.of(soup, FakeStack.tagged("minecraft:pumpkin_pie", FOOD, "pizza")),
                List.of());
        assertEquals("Sweet Berry Soup", key(soup, rules).subtype());
    }

    @Test
    void anUnnamedHeadWithNoDataIsStillToldApartByEverything() {
        FakeStack head = FakeStack.plain("minecraft:player_head").other("profile-a");
        ItemIdentity.Rules rules = rulesFor(List.of(head), List.of());
        assertEquals(ItemIdentity.Rules.LEGACY, rules);
        assertNotEquals(key(head, rules), key(FakeStack.plain("minecraft:player_head").other("profile-b"), rules));
    }

    @Test
    void anItemWhoseDataDoesNotTellItsStacksApartKeepsTheOldRule() {
        // A plugin that tags every item the same and tells them apart by lore or model data.
        FakeStack sword = FakeStack.tagged("minecraft:iron_sword", "rpg:custom", "1").other("Flame Sword");
        FakeStack axe = FakeStack.tagged("minecraft:iron_sword", "rpg:custom", "1").other("Frost Blade");
        FakeStack gem = FakeStack.tagged("minecraft:emerald", "rpg:gem", "ruby");
        ItemIdentity.Rules rules = rulesFor(List.of(sword, axe, gem), List.of());
        assertEquals(Set.of("minecraft:emerald"), rules.dataItems(), "the sword is left to the old rule");
        assertNotEquals(key(sword, rules), key(axe, rules));
        assertEquals(key(gem, rules), key(gem.model("rpg:ruby"), rules));
    }

    @Test
    void twoLooksOfOneItemInTheCatalogAreNotAConflict() {
        FakeStack batter = FakeStack.tagged("minecraft:bone_meal", FOOD, "batter");
        ItemIdentity.Rules rules = rulesFor(List.of(batter, batter.model("hcm:batter")), List.of());
        assertEquals(Set.of("minecraft:bone_meal"), rules.dataItems());
        assertEquals(key(batter, rules), key(batter.model("hcm:batter"), rules));
    }

    @Test
    void aCatalogFromAnOlderServerMeansTheOldBehaviourExactly() {
        ItemIdentity.Rules rules = ItemIdentity.Rules.of(List.of(
                new ItemIdentity.Marked("minecraft:pumpkin_pie", List.of()),
                new ItemIdentity.Marked("minecraft:player_head", List.of())));
        assertEquals(ItemIdentity.Rules.LEGACY, rules);
        FakeStack pizza = FakeStack.tagged("minecraft:pumpkin_pie", FOOD, "pizza");
        // Name, or else the whole patch: so the two looks differ, as they did before 0.20.
        assertNotEquals(key(pizza, rules), key(pizza.model("hcm:pizza"), rules));
        assertEquals("Personal Computer", key(FakeStack.named("minecraft:player_head", "Personal Computer"), rules).subtype());
        assertNull(key(FakeStack.plain("minecraft:stone"), rules).subtype());
    }

    @Test
    void marksAreWhatTheWireCarriesAndUnknownOnesAreSkipped() {
        FakeStack pizza = FakeStack.tagged("minecraft:pumpkin_pie", FOOD, "pizza");
        FakeStack gem = FakeStack.tagged("minecraft:emerald", "rpg:gem", "ruby");
        List<List<String>> marks = ItemIdentity.mark(List.of(pizza.facts(), gem.facts()), List.of(FOOD));
        assertEquals(List.of(List.of("pdc:" + FOOD), List.of("data")), marks);
        ItemIdentity.Rules rules = ItemIdentity.Rules.of(List.of(
                new ItemIdentity.Marked("minecraft:pumpkin_pie", List.of("pdc:" + FOOD, "something-newer", "pdc:")),
                new ItemIdentity.Marked("minecraft:emerald", List.of("data"))));
        assertEquals(List.of(FOOD), rules.pdcKeys());
        assertEquals(Set.of("minecraft:emerald"), rules.dataItems());
        assertTrue(key(pizza, rules).subtype() instanceof ItemIdentity.ByPluginData);
    }
}
