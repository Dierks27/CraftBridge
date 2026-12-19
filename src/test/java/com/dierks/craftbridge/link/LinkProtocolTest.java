package com.dierks.craftbridge.link;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Both codebases keep a copy of the protocol, so every payload's round trip is pinned here.
 * A mismatch between plugin and mod is the one failure mode that would be invisible in-game
 * until items moved wrongly.
 */
class LinkProtocolTest {

    private static byte[] item(int id) {
        return new byte[]{1, 2, (byte) id};
    }

    @Test
    void helloRoundTripsBothWays() {
        LinkProtocol.ClientHello client = LinkProtocol.decodeClientHello(
                LinkProtocol.encode(new LinkProtocol.ClientHello("0.1.0")));
        assertEquals("0.1.0", client.modVersion());

        LinkProtocol.ServerHello server = LinkProtocol.decodeServerHello(
                LinkProtocol.encode(new LinkProtocol.ServerHello("0.7", LinkProtocol.FLAG_PHANTOM_SLOTS_OFF)));
        assertEquals("0.7", server.pluginVersion());
        assertTrue(server.phantomSlotsOff());
        assertFalse(LinkProtocol.decodeServerHello(
                LinkProtocol.encode(new LinkProtocol.ServerHello("0.7", 0))).phantomSlotsOff());
    }

    @Test
    void aFullSnapshotRoundTrips() {
        LinkProtocol.Storage sent = new LinkProtocol.Storage(7, true,
                List.of(new LinkProtocol.Entry(item(1), 1204), new LinkProtocol.Entry(item(2), 3)));
        LinkProtocol.Storage got = LinkProtocol.decodeStorage(LinkProtocol.encode(sent));
        assertEquals(7, got.sequence());
        assertTrue(got.full());
        assertEquals(2, got.entries().size());
        assertArrayEquals(item(1), got.entries().get(0).item());
        assertEquals(1204, got.entries().get(0).count());
    }

    @Test
    void aDeltaCarriesRemovalsAsZero() {
        LinkProtocol.Storage got = LinkProtocol.decodeStorage(LinkProtocol.encode(
                new LinkProtocol.Storage(8, false, List.of(new LinkProtocol.Entry(item(2), 0)))));
        assertFalse(got.full());
        assertEquals(0, got.entries().get(0).count());
    }

    @Test
    void aTransferRequestWithARecipeIdCarriesNothingElse() {
        LinkProtocol.TransferRequest got = LinkProtocol.decodeTransferRequest(LinkProtocol.encode(
                new LinkProtocol.TransferRequest(3, 8, true, false, 0, false, "minecraft:torch", List.of())));
        assertEquals(3, got.requestId());
        assertEquals(8, got.basedOnSequence());
        assertTrue(got.maxTransfer());
        assertFalse(got.requireCompleteSets());
        assertEquals(0, got.craftCount());
        assertFalse(got.leaveOne());
        assertEquals("minecraft:torch", got.recipeId());
        assertTrue(got.slots().isEmpty());
    }

    @Test
    void aTransferRequestWithoutAnIdCarriesTheSlotChoices() {
        LinkProtocol.TransferRequest sent = new LinkProtocol.TransferRequest(4, 9, false, true, 0, false, "",
                List.of(new LinkProtocol.SlotChoices(0, List.of(item(1), item(2))),
                        new LinkProtocol.SlotChoices(4, List.of(item(3)))));
        LinkProtocol.TransferRequest got = LinkProtocol.decodeTransferRequest(LinkProtocol.encode(sent));
        assertEquals("", got.recipeId());
        assertEquals(2, got.slots().size());
        assertEquals(4, got.slots().get(1).gridIndex());
        assertArrayEquals(item(2), got.slots().get(0).choices().get(1));
    }

    @Test
    void aTransferRequestCarriesTheCraftCountAndLeaveOne() {
        LinkProtocol.TransferRequest byId = LinkProtocol.decodeTransferRequest(LinkProtocol.encode(
                new LinkProtocol.TransferRequest(5, 2, false, true, 16, true, "minecraft:stick", List.of())));
        assertEquals(16, byId.craftCount());
        assertTrue(byId.leaveOne());
        assertEquals("minecraft:stick", byId.recipeId());
        LinkProtocol.TransferRequest bySlots = LinkProtocol.decodeTransferRequest(LinkProtocol.encode(
                new LinkProtocol.TransferRequest(6, 2, true, true, 300, false, "",
                        List.of(new LinkProtocol.SlotChoices(1, List.of(item(9)))))));
        assertEquals(300, bySlots.craftCount());
        assertFalse(bySlots.leaveOne());
        assertEquals(1, bySlots.slots().get(0).gridIndex());
    }

    @Test
    void aNegativeCraftCountGoesOutAsZero() {
        assertEquals(0, LinkProtocol.decodeTransferRequest(LinkProtocol.encode(
                new LinkProtocol.TransferRequest(1, 0, false, true, -4, false, "a:b", List.of()))).craftCount());
    }

    @Test
    void theV3TransferRequestLayoutIsPinned() {
        // version, requestId, basedOnSequence, maxTransfer, requireCompleteSets, craftCount,
        // leaveOne, hasRecipeId, recipeId
        assertArrayEquals(new byte[]{3, 7, 1, 0, 1, 16, 1, 1, 3, 'a', ':', 'b'},
                LinkProtocol.encode(new LinkProtocol.TransferRequest(7, 1, false, true, 16, true, "a:b", List.of())));
    }

    @Test
    void aVersion2ClientsHelloIsAMismatchNotGarbage() {
        byte[] v2Hello = {2, 5, '0', '.', '3', '.', '0'};
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> LinkProtocol.decodeClientHello(v2Hello));
        assertTrue(ex.getMessage().contains("version 2") && ex.getMessage().contains("update"), ex.getMessage());
        assertTrue(InboundGuard.isVersionMismatch(v2Hello));
    }

    @Test
    void resultsAndSessionEndRoundTrip() {
        LinkProtocol.TransferResult result = LinkProtocol.decodeTransferResult(LinkProtocol.encode(
                new LinkProtocol.TransferResult(3, false, "A chest was emptied while you were looking.")));
        assertFalse(result.ok());
        assertEquals("A chest was emptied while you were looking.", result.message());
        assertEquals("out of range", LinkProtocol.decodeSessionEnd(
                LinkProtocol.encode(new LinkProtocol.SessionEnd("out of range"))).reason());
        assertEquals(11, LinkProtocol.decodeResync(LinkProtocol.encode(new LinkProtocol.Resync(11))).lastSequence());
    }

    @Test
    void theItemCatalogCarriesNamesAndDistinguishingKeys() {
        LinkProtocol.ItemCatalog got = LinkProtocol.decodeItemCatalog(LinkProtocol.encode(
                new LinkProtocol.ItemCatalog(List.of(
                        new LinkProtocol.CatalogEntry(item(9), "PC", List.of("homecraftmanagement:block_id"))))));
        assertEquals(1, got.entries().size());
        assertEquals("PC", got.entries().get(0).displayName());
        assertEquals(List.of("homecraftmanagement:block_id"), got.entries().get(0).distinguishingKeys());
    }

    @Test
    void aSortRequestRoundTrips() {
        LinkProtocol.SortRequest got = LinkProtocol.decodeSortRequest(LinkProtocol.encode(
                new LinkProtocol.SortRequest(12, 57, LinkProtocol.SORT_TARGET_PLAYER)));
        assertEquals(12, got.requestId());
        assertEquals(57, got.containerId());
        assertEquals("PLAYER", got.target());
        assertEquals(0, LinkProtocol.decodeSortRequest(LinkProtocol.encode(
                new LinkProtocol.SortRequest(1, 0, LinkProtocol.SORT_TARGET_CONTAINER))).containerId());
    }

    @Test
    void helloFlagsAreIndependentBits() {
        assertEquals(0, LinkProtocol.FLAG_SORT & LinkProtocol.FLAG_PHANTOM_SLOTS_OFF);
        LinkProtocol.ServerHello sortOnly = LinkProtocol.decodeServerHello(
                LinkProtocol.encode(new LinkProtocol.ServerHello("0.14", LinkProtocol.FLAG_SORT)));
        assertTrue(sortOnly.sortAllowed());
        assertFalse(sortOnly.phantomSlotsOff(), "what an older client, which only reads bit 1, sees");
        LinkProtocol.ServerHello both = new LinkProtocol.ServerHello("0.14",
                LinkProtocol.FLAG_SORT | LinkProtocol.FLAG_PHANTOM_SLOTS_OFF);
        assertTrue(both.sortAllowed() && both.phantomSlotsOff());
        assertFalse(new LinkProtocol.ServerHello("0.14", 0).sortAllowed());
    }

    @Test
    void theServerHelloLayoutIsUnchangedByTheSortFlag() {
        assertArrayEquals(new byte[]{(byte) LinkProtocol.VERSION, 4, '0', '.', '1', '3', 2},
                LinkProtocol.encode(new LinkProtocol.ServerHello("0.13", LinkProtocol.FLAG_SORT)));
    }

    @Test
    void aTruncatedOrMismatchedSortRequestIsRejected() {
        byte[] payload = LinkProtocol.encode(new LinkProtocol.SortRequest(3, 4, "CONTAINER"));
        byte[] cut = java.util.Arrays.copyOf(payload, payload.length - 1);
        assertThrows(IllegalArgumentException.class, () -> LinkProtocol.decodeSortRequest(cut));
        payload[0] = (byte) (LinkProtocol.VERSION + 1);
        assertThrows(IllegalArgumentException.class, () -> LinkProtocol.decodeSortRequest(payload));
    }

    @Test
    void aVersionMismatchRefusesRatherThanMisreads() {
        byte[] payload = LinkProtocol.encode(new LinkProtocol.SessionEnd("closed"));
        payload[0] = (byte) (LinkProtocol.VERSION + 1);
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> LinkProtocol.decodeSessionEnd(payload));
        assertTrue(ex.getMessage().contains("version"), ex.getMessage());
    }

    @Test
    void aTruncatedPayloadIsRejected() {
        byte[] payload = LinkProtocol.encode(new LinkProtocol.Storage(1, true,
                List.of(new LinkProtocol.Entry(item(1), 5))));
        byte[] cut = java.util.Arrays.copyOf(payload, payload.length - 2);
        assertThrows(IllegalArgumentException.class, () -> LinkProtocol.decodeStorage(cut));
    }

    @Test
    void aFullSnapshotOfARealBaseIsMeasured() {
        // The sizing question the handoff raised: hundreds to low thousands of types in range.
        // Item blobs are the bulk of it, so this measures framing plus a representative stack.
        List<LinkProtocol.Entry> entries = new ArrayList<>();
        for (int i = 0; i < 2000; i++) {
            entries.add(new LinkProtocol.Entry(new byte[24], 1 + i));
        }
        int bytes = LinkProtocol.estimatedBytes(new LinkProtocol.Storage(1, true, entries));
        // Comfortably inside the 1 MiB custom-payload ceiling, so compression is not needed
        // for the snapshot itself; deltas keep the steady state far smaller again.
        assertTrue(bytes < 1024 * 1024, "2000 types took " + bytes + " bytes");
        assertTrue(bytes > 2000 * 24, "sanity: the item blobs must actually be in there");
    }

    // ---- 0.20: recipes with exact ingredients, and how catalog items are told apart ----

    private static LinkProtocol.Recipes someRecipes() {
        return new LinkProtocol.Recipes(-77, 0, 1, List.of(item(1), item(2), item(3)), List.of(
                new LinkProtocol.RecipeDisplay("homecraftmanagement:brownie", LinkProtocol.KIND_SHAPELESS, 0, 0,
                        List.of(List.of(0), List.of(1), List.of(1)), 2, 0, 0),
                new LinkProtocol.RecipeDisplay("homecraftmanagement:fried_chicken_smoker", LinkProtocol.KIND_SMOKING,
                        0, 0, List.of(List.of(0, 1)), 2, 100, 350),
                new LinkProtocol.RecipeDisplay("craftbridge:shaped", LinkProtocol.KIND_SHAPED, 2, 2,
                        List.of(List.of(0), List.of(), List.of(), List.of(1)), 2, 0, 0)));
    }

    @Test
    void recipesRoundTrip() {
        LinkProtocol.Recipes sent = someRecipes();
        LinkProtocol.Recipes got = LinkProtocol.decodeRecipes(LinkProtocol.encode(sent));
        assertEquals(-77, got.revision());
        assertEquals(0, got.part());
        assertEquals(1, got.parts());
        assertEquals(3, got.stacks().size());
        assertArrayEquals(item(3), got.stacks().get(2));
        assertEquals(sent.recipes(), got.recipes());
        assertTrue(got.recipes().get(0).crafting());
        assertTrue(got.recipes().get(1).cooking());
        for (LinkProtocol.RecipeDisplay recipe : got.recipes()) {
            assertEquals(null, recipe.problem(got.stacks().size()), recipe.id());
        }
    }

    @Test
    void theRecipesLayoutIsPinned() {
        // version, revision, part, parts, stack count, [len, bytes]..., recipe count, then per
        // recipe: id, kind, width, height, slot count, [choice count, index...]..., result,
        // cook time, experience x 1000
        assertArrayEquals(new byte[]{
                        3, 9, 0, 1,
                        2, 1, 7, 1, 8,
                        1, 3, 'a', ':', 'b', 8, 's', 'm', 'e', 'l', 't', 'i', 'n', 'g', 0, 0,
                        1, 1, 0,
                        1, (byte) 200, 1, (byte) 0xDE, 2},
                LinkProtocol.encode(new LinkProtocol.Recipes(9, 0, 1, List.of(new byte[]{7}, new byte[]{8}),
                        List.of(new LinkProtocol.RecipeDisplay("a:b", LinkProtocol.KIND_SMELTING, 0, 0,
                                List.of(List.of(0)), 1, 200, 350)))));
    }

    @Test
    void aWrongEntryIsReportedAndCostsNothingElse() {
        LinkProtocol.Recipes got = LinkProtocol.decodeRecipes(LinkProtocol.encode(new LinkProtocol.Recipes(1, 0, 1,
                List.of(item(1), item(2)), List.of(
                new LinkProtocol.RecipeDisplay("a:good", LinkProtocol.KIND_SHAPELESS, 0, 0, List.of(List.of(0)), 1, 0, 0),
                new LinkProtocol.RecipeDisplay("a:bad_index", LinkProtocol.KIND_SHAPELESS, 0, 0, List.of(List.of(5)), 1, 0, 0),
                new LinkProtocol.RecipeDisplay("a:bad_result", LinkProtocol.KIND_SHAPELESS, 0, 0, List.of(List.of(0)), 9, 0, 0),
                new LinkProtocol.RecipeDisplay("a:newer_kind", "stonecutting", 0, 0, List.of(List.of(0)), 1, 0, 0),
                new LinkProtocol.RecipeDisplay("a:bad_shape", LinkProtocol.KIND_SHAPED, 2, 2, List.of(List.of(0)), 1, 0, 0),
                new LinkProtocol.RecipeDisplay("a:two_inputs", LinkProtocol.KIND_CAMPFIRE, 0, 0,
                        List.of(List.of(0), List.of(1)), 1, 100, 0),
                new LinkProtocol.RecipeDisplay("a:all_empty", LinkProtocol.KIND_SHAPELESS, 0, 0, List.of(List.of()), 1, 0, 0),
                new LinkProtocol.RecipeDisplay("nokey", LinkProtocol.KIND_SHAPELESS, 0, 0, List.of(List.of(0)), 1, 0, 0),
                new LinkProtocol.RecipeDisplay("a:also_good", LinkProtocol.KIND_BLASTING, 0, 0, List.of(List.of(1)), 0, 50, 100)))));
        assertEquals(9, got.recipes().size(), "the framing carries every entry, right or wrong");
        List<String> usable = new ArrayList<>();
        for (LinkProtocol.RecipeDisplay recipe : got.recipes()) {
            if (recipe.problem(got.stacks().size()) == null) {
                usable.add(recipe.id());
            }
        }
        assertEquals(List.of("a:good", "a:also_good"), usable);
    }

    @Test
    void recipeCountsThatCannotBeHonestRefuseThePayload() {
        // version, revision, part, parts, then a stack count of 200,000
        assertThrows(IllegalArgumentException.class,
                () -> LinkProtocol.decodeRecipes(new byte[]{3, 1, 0, 1, (byte) 0xC0, (byte) 0x9A, 0x0C}));
        // part 3 of 2, and 0 parts, and more parts than a set may have
        assertThrows(IllegalArgumentException.class, () -> LinkProtocol.decodeRecipes(new byte[]{3, 1, 3, 2, 0, 0}));
        assertThrows(IllegalArgumentException.class, () -> LinkProtocol.decodeRecipes(new byte[]{3, 1, 0, 0, 0, 0}));
        assertThrows(IllegalArgumentException.class, () -> LinkProtocol.decodeRecipes(
                new byte[]{3, 1, 0, (byte) (LinkProtocol.MAX_RECIPE_PARTS + 1), 0, 0}));
        // ten slots, and a slot listing more stacks than a slot may
        assertThrows(IllegalArgumentException.class, () -> LinkProtocol.decodeRecipes(
                new byte[]{3, 1, 0, 1, 0, 1, 3, 'a', ':', 'b', 1, 'k', 0, 0, 10}));
        assertThrows(IllegalArgumentException.class, () -> LinkProtocol.decodeRecipes(
                new byte[]{3, 1, 0, 1, 0, 1, 3, 'a', ':', 'b', 1, 'k', 0, 0, 1, (byte) (LinkProtocol.MAX_SLOT_CHOICES + 1)}));
    }

    @Test
    void truncatedOrMismatchedRecipesAreRejected() {
        byte[] payload = LinkProtocol.encode(someRecipes());
        for (int cut = 1; cut < payload.length; cut += 7) {
            byte[] shorter = java.util.Arrays.copyOf(payload, payload.length - cut);
            assertThrows(IllegalArgumentException.class, () -> LinkProtocol.decodeRecipes(shorter), "cut " + cut);
        }
        payload[0] = (byte) (LinkProtocol.VERSION + 1);
        assertThrows(IllegalArgumentException.class, () -> LinkProtocol.decodeRecipes(payload));
    }

    @Test
    void theRecipesFlagIsABitOlderClientsIgnore() {
        assertEquals(0, LinkProtocol.FLAG_RECIPES & (LinkProtocol.FLAG_SORT | LinkProtocol.FLAG_PHANTOM_SLOTS_OFF));
        LinkProtocol.ServerHello hello = LinkProtocol.decodeServerHello(
                LinkProtocol.encode(new LinkProtocol.ServerHello("0.20.0", LinkProtocol.FLAG_RECIPES)));
        assertTrue(hello.sendsRecipes());
        assertFalse(hello.sortAllowed(), "what a 0.4.0 client, which reads bits 1 and 2, sees");
        assertFalse(hello.phantomSlotsOff());
        assertFalse(new LinkProtocol.ServerHello("0.19.0", LinkProtocol.FLAG_SORT).sendsRecipes(),
                "what this client sees from a 0.19 server");
        // Same layout as ever: version, string, flags.
        assertArrayEquals(new byte[]{(byte) LinkProtocol.VERSION, 4, '0', '.', '2', '0', 6},
                LinkProtocol.encode(new LinkProtocol.ServerHello("0.20", LinkProtocol.FLAG_SORT | LinkProtocol.FLAG_RECIPES)));
    }

    @Test
    void theProtocolVersionDidNotChangeFor020() {
        // 0.20 only adds: a channel an older mod never listens on, a hello bit it ignores, and
        // catalog keys it never read. Bumping the version would cut a 0.4.0 mod off for nothing.
        assertEquals(3, LinkProtocol.VERSION);
    }

    @Test
    void theCatalogLayoutIsPinnedSoOldAndNewReadEachOther() {
        // version, count, then per entry: item blob, name, key count, keys. A 0.19 server always
        // wrote a key count of 0; a 0.4.0 client reads and discards whatever keys there are.
        byte[] from019 = {3, 1, 2, 9, 9, 5, 'P', 'i', 'z', 'z', 'a', 0};
        LinkProtocol.ItemCatalog old = LinkProtocol.decodeItemCatalog(from019);
        assertEquals(List.of(), old.entries().get(0).distinguishingKeys());
        assertArrayEquals(from019, LinkProtocol.encode(new LinkProtocol.ItemCatalog(List.of(
                new LinkProtocol.CatalogEntry(new byte[]{9, 9}, "Pizza", List.of())))));
        LinkProtocol.ItemCatalog marked = LinkProtocol.decodeItemCatalog(LinkProtocol.encode(
                new LinkProtocol.ItemCatalog(List.of(new LinkProtocol.CatalogEntry(new byte[]{9, 9}, "Pizza",
                        List.of(LinkProtocol.IDENTITY_PDC + "homecraftmanagement:food", LinkProtocol.IDENTITY_DATA))))));
        assertEquals(List.of("pdc:homecraftmanagement:food", "data"), marked.entries().get(0).distinguishingKeys());
    }
}
