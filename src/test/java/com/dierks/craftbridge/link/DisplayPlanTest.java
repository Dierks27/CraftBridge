package com.dierks.craftbridge.link;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which costume of a custom item one player's JEI is shown, in its tile and in every recipe. */
class DisplayPlanTest {

    private static final String FOOD = "homecraftmanagement:food";

    private static final DisplayPlan.Stacks<FakeStack> STACKS = new DisplayPlan.Stacks<>() {
        @Override
        public ItemIdentity.Facts facts(FakeStack stack) {
            return stack.facts();
        }

        @Override
        public boolean hasPackModel(FakeStack stack) {
            return stack.model() != null && !stack.model().startsWith("minecraft:");
        }

        @Override
        public FakeStack withoutPackModel(FakeStack stack) {
            return stack.model(null);
        }

        @Override
        public int count(FakeStack stack) {
            return stack.count();
        }

        @Override
        public FakeStack withCount(FakeStack stack, int count) {
            return stack.count(count);
        }
    };

    private static final FakeStack BATTER = FakeStack.tagged("minecraft:bone_meal", FOOD, "batter");
    private static final FakeStack CHOCOLATE = FakeStack.tagged("minecraft:brick", FOOD, "chocolate");
    private static final FakeStack BROWNIE = FakeStack.tagged("minecraft:cookie", FOOD, "brownie");
    private static final FakeStack TOMATO = FakeStack.tagged("minecraft:beetroot", FOOD, "tomato");

    private static DisplayPlan<FakeStack> plan(List<FakeStack> listed, List<FakeStack> found, boolean seesModels) {
        return new DisplayPlan<>(STACKS, listed, found, List.of(FOOD), seesModels, 512);
    }

    private static List<FakeStack> tiles(DisplayPlan<FakeStack> plan) {
        List<FakeStack> out = new ArrayList<>();
        plan.tiles().forEach(tile -> out.add(tile.stack()));
        return out;
    }

    @Test
    void whatAPluginListedForThePlayerIsTheTileAndTheLookInEveryRecipe() {
        // HCM lists its foods as this player sees them (pack loaded); its recipes produce and
        // take the plain ones.
        List<FakeStack> listed = List.of(BATTER.model("hcm:batter"), CHOCOLATE.model("hcm:chocolate"),
                BROWNIE.model("hcm:brownie"), TOMATO.model("hcm:tomato"));
        DisplayPlan<FakeStack> plan = plan(listed, List.of(BROWNIE, BATTER, CHOCOLATE), true);
        assertEquals(listed, tiles(plan), "one tile each, the crop with no recipe included");
        assertEquals(BROWNIE.model("hcm:brownie").count(2), plan.show(BROWNIE.count(2)), "the result keeps its count");
        assertEquals(List.of(CHOCOLATE.model("hcm:chocolate")), plan.showSlot(List.of(CHOCOLATE), 32));
    }

    @Test
    void aPlayerWithoutThePackIsShownTheLookThePluginListedForThem() {
        DisplayPlan<FakeStack> plan = plan(List.of(BATTER, BROWNIE), List.of(BROWNIE.model("hcm:brownie")), false);
        assertEquals(List.of(BATTER, BROWNIE), tiles(plan));
        assertEquals(BROWNIE, plan.show(BROWNIE.model("hcm:brownie")));
    }

    @Test
    void anIngredientRegisteredInBothLooksIsOneStackInTheLookThisPlayerSees() {
        // What an ExactChoice holding both looks of Batter reads as, with nothing listed.
        List<FakeStack> both = List.of(BATTER, BATTER.model("hcm:batter"));
        DisplayPlan<FakeStack> withPack = plan(List.of(), both, true);
        assertEquals(List.of(BATTER.model("hcm:batter")), tiles(withPack));
        assertEquals(List.of(BATTER.model("hcm:batter")), withPack.showSlot(both, 32));
        DisplayPlan<FakeStack> withoutPack = plan(List.of(), both, false);
        assertEquals(List.of(BATTER), tiles(withoutPack));
        assertEquals(List.of(BATTER), withoutPack.showSlot(both, 32));
    }

    @Test
    void aModelThePlayerCannotDrawIsTakenOffRatherThanShownAsAMissingTexture() {
        DisplayPlan<FakeStack> plan = plan(List.of(), List.of(BROWNIE.model("hcm:brownie")), false);
        assertEquals(List.of(BROWNIE), tiles(plan));
        assertEquals(BROWNIE, plan.show(BROWNIE.model("hcm:brownie")));
        // With the pack, and only a plain copy to go by, the plain copy is the best there is.
        assertEquals(List.of(BROWNIE), tiles(plan(List.of(), List.of(BROWNIE), true)));
    }

    @Test
    void anItemToldApartOnlyByItsModelIsNeverStripped() {
        FakeStack statue = FakeStack.plain("minecraft:armor_stand").model("deco:statue");
        DisplayPlan<FakeStack> plan = plan(List.of(), List.of(statue), false);
        assertEquals(List.of(statue), tiles(plan), "without the model it would be a plain armour stand");
        assertEquals(statue, plan.show(statue));
        FakeStack vanillaModel = BROWNIE.model("minecraft:cake");
        assertEquals(List.of(vanillaModel), tiles(plan(List.of(), List.of(vanillaModel), false)),
                "a minecraft: model needs no pack");
    }

    @Test
    void plainStacksPassThroughUntouched() {
        DisplayPlan<FakeStack> plan = plan(List.of(), List.of(BROWNIE), true);
        FakeStack sugar = FakeStack.plain("minecraft:sugar");
        assertSame(sugar, plan.show(sugar));
        assertTrue(tiles(plan).stream().noneMatch(stack -> stack.item().equals("minecraft:sugar")));
        List<FakeStack> planks = List.of(FakeStack.plain("minecraft:oak_planks"), FakeStack.plain("minecraft:birch_planks"),
                FakeStack.plain("minecraft:oak_planks"));
        assertEquals(planks.subList(0, 2), plan.showSlot(planks, 32), "each item once");
        assertEquals(planks.subList(0, 1), plan.showSlot(planks, 1), "and no more than the slot limit");
    }

    @Test
    void namedItemsInTwoShapesAreOneTile() {
        // CraftBridge's own custom items: the 0.15 shape and the 0.14 shape of the same item.
        FakeStack soup = FakeStack.named("minecraft:beetroot_soup", "Sweet Berry Soup").other("model-tag");
        FakeStack old = FakeStack.named("minecraft:beetroot_soup", "Sweet Berry Soup");
        DisplayPlan<FakeStack> plan = plan(List.of(), List.of(soup, old), true);
        assertEquals(List.of(soup), tiles(plan));
        assertEquals(List.of(soup), plan.showSlot(List.of(soup, old), 32));
    }

    @Test
    void theListIsBoundedAndListedItemsAreTheLastToGo() {
        List<FakeStack> found = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            found.add(FakeStack.tagged("minecraft:paper", "x:id", "found" + i));
        }
        DisplayPlan<FakeStack> plan = new DisplayPlan<>(STACKS, List.of(TOMATO), found, List.of(FOOD), true, 5);
        assertEquals(5, plan.tiles().size());
        assertEquals(TOMATO, plan.tiles().get(0).stack());
        assertEquals(16, plan.dropped());
        // An item that lost its tile is still shown as itself in a recipe.
        assertEquals(found.get(19), plan.show(found.get(19)));
    }

    @Test
    void everyTileCarriesTheMarksTheClientNeeds() {
        FakeStack gem = FakeStack.tagged("minecraft:emerald", "rpg:gem", "ruby");
        FakeStack pc = FakeStack.named("minecraft:player_head", "Personal Computer");
        DisplayPlan<FakeStack> plan = plan(List.of(), List.of(BROWNIE, gem, pc), true);
        assertEquals(List.of("pdc:" + FOOD), plan.tiles().get(0).distinguishingKeys());
        assertEquals(List.of("data"), plan.tiles().get(1).distinguishingKeys());
        assertEquals(List.of(), plan.tiles().get(2).distinguishingKeys());
        assertEquals(List.of(FOOD), plan.rules().pdcKeys());
    }
}
