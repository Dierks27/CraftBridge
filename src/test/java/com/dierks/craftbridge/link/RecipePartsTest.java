package com.dierks.craftbridge.link;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Packing recipes into payloads: shared stacks written once, every part bounded. */
class RecipePartsTest {

    private static byte[] blob(String name) {
        return name.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static RecipeParts.Display brownie() {
        return new RecipeParts.Display("homecraftmanagement:brownie", LinkProtocol.KIND_SHAPELESS, 0, 0,
                List.of(List.of(blob("batter")), List.of(blob("chocolate")), List.of(blob("chocolate"))),
                blob("brownie x2"), 0, 0);
    }

    private static RecipeParts.Display friedChicken() {
        return new RecipeParts.Display("homecraftmanagement:fried_chicken_furnace", LinkProtocol.KIND_SMELTING, 0, 0,
                List.of(List.of(blob("breaded chicken"))), blob("fried chicken"), 200, 350);
    }

    @Test
    void aSmallSetIsOnePartWithEachStackOnce() {
        RecipeParts.Packed packed = RecipeParts.pack(List.of(brownie(), friedChicken()), 256 * 1024, 8);
        assertEquals(1, packed.parts().size());
        assertEquals(2, packed.recipes());
        assertEquals(0, packed.dropped());
        LinkProtocol.Recipes part = packed.parts().get(0);
        assertEquals(0, part.part());
        assertEquals(1, part.parts());
        assertEquals(5, part.stacks().size(), "chocolate is in the table once");
        LinkProtocol.RecipeDisplay shown = part.recipes().get(0);
        assertEquals(List.of(List.of(0), List.of(1), List.of(1)), shown.slots());
        assertArrayEquals(blob("batter"), part.stacks().get(0));
        assertArrayEquals(blob("chocolate"), part.stacks().get(1));
        assertArrayEquals(blob("brownie x2"), part.stacks().get(shown.result()));
        LinkProtocol.RecipeDisplay cooked = part.recipes().get(1);
        assertEquals(200, cooked.cookTime());
        assertEquals(350, cooked.experienceMillis());
        for (LinkProtocol.RecipeDisplay recipe : part.recipes()) {
            assertNull(recipe.problem(part.stacks().size()), recipe.id());
        }
    }

    @Test
    void whatIsPackedSurvivesTheWire() {
        LinkProtocol.Recipes sent = RecipeParts.pack(List.of(brownie(), friedChicken()), 256 * 1024, 8).parts().get(0);
        LinkProtocol.Recipes got = LinkProtocol.decodeRecipes(LinkProtocol.encode(sent));
        assertEquals(sent.recipes(), got.recipes());
        assertEquals(sent.revision(), got.revision());
        for (int i = 0; i < sent.stacks().size(); i++) {
            assertArrayEquals(sent.stacks().get(i), got.stacks().get(i));
        }
    }

    @Test
    void aLargeSetIsSplitAndEveryPartStandsOnItsOwn() {
        List<RecipeParts.Display> many = new ArrayList<>();
        for (int i = 0; i < 400; i++) {
            many.add(new RecipeParts.Display("plugin:recipe_" + i, LinkProtocol.KIND_SHAPED, 1, 2,
                    List.of(List.of(new byte[300 + i]), List.of(blob("stick"))), new byte[900 + i], 0, 0));
        }
        RecipeParts.Packed packed = RecipeParts.pack(many, 64 * 1024, 16);
        assertTrue(packed.parts().size() > 1, "parts: " + packed.parts().size());
        assertEquals(400, packed.recipes());
        Set<String> ids = new HashSet<>();
        int revision = packed.parts().get(0).revision();
        for (int i = 0; i < packed.parts().size(); i++) {
            LinkProtocol.Recipes part = packed.parts().get(i);
            assertEquals(i, part.part());
            assertEquals(packed.parts().size(), part.parts());
            assertEquals(revision, part.revision());
            byte[] payload = LinkProtocol.encode(part);
            assertTrue(payload.length <= 64 * 1024, "part " + i + " is " + payload.length + " bytes");
            LinkProtocol.Recipes got = LinkProtocol.decodeRecipes(payload);
            for (LinkProtocol.RecipeDisplay recipe : got.recipes()) {
                assertNull(recipe.problem(got.stacks().size()), recipe.id());
                assertTrue(ids.add(recipe.id()));
            }
        }
        assertEquals(400, ids.size());
    }

    @Test
    void whatDoesNotFitIsCountedNotSentOversized() {
        List<RecipeParts.Display> many = new ArrayList<>();
        for (int i = 0; i < 100; i++) {
            many.add(new RecipeParts.Display("plugin:recipe_" + i, LinkProtocol.KIND_SHAPELESS, 0, 0,
                    List.of(List.of(new byte[2000 + i])), new byte[2000 + i], 0, 0));
        }
        RecipeParts.Packed packed = RecipeParts.pack(many, 16 * 1024, 2);
        assertEquals(2, packed.parts().size());
        assertEquals(100, packed.recipes() + packed.dropped());
        assertTrue(packed.dropped() > 0);
        for (LinkProtocol.Recipes part : packed.parts()) {
            assertTrue(LinkProtocol.encode(part).length <= 16 * 1024);
        }
        // One recipe bigger than a whole part is left out; the ones around it still go.
        RecipeParts.Packed withGiant = RecipeParts.pack(List.of(brownie(),
                new RecipeParts.Display("plugin:giant", LinkProtocol.KIND_SHAPELESS, 0, 0,
                        List.of(List.of(new byte[50_000])), blob("x"), 0, 0), friedChicken()), 16 * 1024, 8);
        assertEquals(2, withGiant.recipes());
        assertEquals(1, withGiant.dropped());
    }

    @Test
    void aRecipeNoReaderWouldAcceptIsNotSent() {
        List<List<byte[]>> tooManySlots = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tooManySlots.add(List.of(blob("a")));
        }
        List<byte[]> tooManyChoices = new ArrayList<>();
        for (int i = 0; i < LinkProtocol.MAX_SLOT_CHOICES + 1; i++) {
            tooManyChoices.add(blob("c" + i));
        }
        RecipeParts.Packed packed = RecipeParts.pack(List.of(
                new RecipeParts.Display("a:slots", LinkProtocol.KIND_SHAPELESS, 0, 0, tooManySlots, blob("r"), 0, 0),
                new RecipeParts.Display("a:choices", LinkProtocol.KIND_SHAPELESS, 0, 0, List.of(tooManyChoices), blob("r"), 0, 0),
                new RecipeParts.Display("a:none", LinkProtocol.KIND_SHAPELESS, 0, 0, List.of(), blob("r"), 0, 0),
                brownie()), 256 * 1024, 8);
        assertEquals(1, packed.recipes());
        assertEquals(3, packed.dropped());
    }

    @Test
    void anEmptySetIsStillOnePartSoTheClientDropsWhatItHad() {
        RecipeParts.Packed packed = RecipeParts.pack(List.of(), 256 * 1024, 8);
        assertEquals(1, packed.parts().size());
        assertTrue(packed.parts().get(0).recipes().isEmpty());
        assertEquals(1, packed.parts().get(0).parts());
    }

    @Test
    void theRevisionChangesWithTheContent() {
        int one = RecipeParts.pack(List.of(brownie()), 256 * 1024, 8).parts().get(0).revision();
        int same = RecipeParts.pack(List.of(brownie()), 256 * 1024, 8).parts().get(0).revision();
        int other = RecipeParts.pack(List.of(brownie(), friedChicken()), 256 * 1024, 8).parts().get(0).revision();
        assertEquals(one, same);
        assertNotEquals(one, other);
    }
}
