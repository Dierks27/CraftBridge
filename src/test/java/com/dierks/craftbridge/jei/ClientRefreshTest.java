package com.dierks.craftbridge.jei;

import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a linked JEI client is sent when recipes change, with the server ticked by hand: the
 * coalescing, the order, and (with the gate in its connection) the whole of a plugin reload.
 */
class ClientRefreshTest {

    /** What the two features would send; the test records it instead. */
    private final List<String> sent = new ArrayList<>();
    private final List<String> problems = new ArrayList<>();
    private final ClientRefresh refresh = new ClientRefresh((doing, ex) -> problems.add(doing + ": " + ex.getMessage()));

    private void ticks(int n) {
        for (int i = 0; i < n; i++) {
            refresh.tick();
        }
    }

    private void bothFeatures() {
        refresh.catalogs(() -> sent.add("catalog"));
        refresh.recipes(() -> sent.add("recipe sync"));
    }

    @Test
    void aBurstOfRecipeChangesIsOneCatalogAndOneSyncInThatOrder() {
        bothFeatures();
        // Subscribed the other way round on purpose: the recipe sync enables before the link.
        refresh.recipes(() -> sent.add("recipe sync"));
        refresh.catalogs(() -> sent.add("catalog"));
        ticks(3);
        for (int i = 0; i < 190; i++) {
            refresh.request(ClientRefresh.CATALOGS | ClientRefresh.RECIPES); // every add and remove of a reload
        }
        assertTrue(refresh.pending());
        ticks(ClientRefresh.QUIET_TICKS - 1);
        assertEquals(List.of(), sent, "nothing while the reload may still be going on");
        ticks(1);
        assertEquals(List.of("catalog", "recipe sync"), sent, "once each, the catalog before the recipe packet");
        ticks(500);
        assertEquals(2, sent.size(), "and never again for that burst");
        assertFalse(refresh.pending());
    }

    @Test
    void aPluginsRefreshWithNoRecipeChangeSendsTheCatalogOnly() {
        bothFeatures();
        refresh.request(ClientRefresh.CATALOGS); // CraftBridgeJei.requestRefresh()
        ticks(ClientRefresh.QUIET_TICKS);
        assertEquals(List.of("catalog"), sent, "no recipe packet, so no JEI restart, when no recipe changed");
    }

    @Test
    void aRecipeChangeAloneStillSendsTheCatalogFirst() {
        bothFeatures();
        refresh.request(ClientRefresh.RECIPES); // another plugin's recipes, noticed by the watcher
        ticks(ClientRefresh.QUIET_TICKS);
        assertEquals(List.of("catalog", "recipe sync"), sent, "the catalog lists other plugins' recipes too");
    }

    @Test
    void theWatcherRunsEveryTickAndItsRequestStartsABurst() {
        bothFeatures();
        int[] looks = {0};
        Object[] recipeSet = {new Object()};
        Object[] lastSeen = {recipeSet[0]};
        refresh.watcher(() -> {
            looks[0]++;
            if (recipeSet[0] != lastSeen[0]) {
                lastSeen[0] = recipeSet[0];
                refresh.request(ClientRefresh.RECIPES);
            }
        });
        ticks(5);
        assertEquals(5, looks[0]);
        assertEquals(List.of(), sent);
        recipeSet[0] = new Object(); // another plugin reloaded: same number of recipes, new set
        ticks(ClientRefresh.QUIET_TICKS + 1);
        assertEquals(List.of("catalog", "recipe sync"), sent);
    }

    @Test
    void changesThatNeverStopStillGetThroughEveryFewSeconds() {
        bothFeatures();
        for (int i = 0; i < ClientRefresh.MAX_WAIT_TICKS * 3; i++) {
            refresh.request(ClientRefresh.RECIPES);
            refresh.tick();
        }
        long syncs = sent.stream().filter("recipe sync"::equals).count();
        assertTrue(syncs >= 2 && syncs <= 3, "one per longest wait: " + syncs);
    }

    @Test
    void oneStepFailingDoesNotStopTheOther() {
        refresh.catalogs(() -> {
            throw new IllegalStateException("catalog broke");
        });
        refresh.recipes(() -> sent.add("recipe sync"));
        refresh.request(ClientRefresh.RECIPES);
        ticks(ClientRefresh.QUIET_TICKS);
        assertEquals(List.of("recipe sync"), sent);
        assertEquals(List.of("sending the item catalogs: catalog broke"), problems);
    }

    @Test
    void aFeatureThatIsOffIsSkippedAndARequestMadeMeanwhileIsKept() {
        refresh.request(ClientRefresh.CATALOGS | ClientRefresh.RECIPES); // asked while /craftbridge reload rebuilds the features
        ticks(2);
        bothFeatures(); // the rebuilt features subscribe
        ticks(ClientRefresh.QUIET_TICKS);
        assertEquals(List.of("catalog", "recipe sync"), sent);
        sent.clear();
        refresh.recipes(null); // features.jei-recipe-sync: false
        refresh.request(ClientRefresh.RECIPES);
        ticks(ClientRefresh.QUIET_TICKS);
        assertEquals(List.of("catalog"), sent);
    }

    // ---- the whole of "/hcm reload", as one JEI client's connection sees it ----------------

    private record RecipePacket(int id) {
    }

    private record Payload(String channel) {
    }

    /**
     * The report this fix answers: "hcm reload made the client restart JEI 192 times", and
     * afterwards "JEI no longer had the plain synced recipes". A JEI client restarts once per
     * recipe packet, and JEI 26.3 keeps its synced recipes only when the sync payload came since
     * the recipe packet before. So: count the recipe packets that reach the connection, and look
     * at what came directly before the last one.
     */
    @Test
    void aPluginReloadReachesAJeiClientAsOneSyncAndOneRecipePacket() {
        AtomicBoolean seen = new AtomicBoolean();
        GateLedger ledger = new GateLedger(true);
        EmbeddedChannel connection = new EmbeddedChannel(new RecipeGateHandler(RecipePacket.class, ledger, seen));
        int[] serverPackets = {0};
        Object[] recipeSet = {new Object()};
        Object[] lastSeen = {recipeSet[0]};

        refresh.watcher(() -> { // RecipeSyncFeature#watch
            boolean changed = recipeSet[0] != lastSeen[0];
            lastSeen[0] = recipeSet[0];
            if (seen.getAndSet(false)) {
                changed = true;
            }
            if (changed) {
                refresh.request(ClientRefresh.RECIPES);
            }
        });
        refresh.catalogs(() -> { // LinkFeature#resendCatalogs
            connection.writeOutbound(new Payload("craftbridge:item_catalog"), new Payload("craftbridge:recipes"));
        });
        refresh.recipes(() -> { // RecipeSyncFeature#flush -> syncIfListening
            RecipePacket own = new RecipePacket(-1);
            ledger.allow(own);
            connection.writeOutbound(new Payload("fabric:recipe_sync"), own);
        });
        Runnable serverResendsRecipes = () -> { // Paper's PlayerList#reloadRecipes
            recipeSet[0] = new Object();
            connection.writeOutbound(new RecipePacket(serverPackets[0]++));
        };

        ticks(20);
        // One tick of the reload: 93 recipes removed, 93 added, three Bukkit.updateRecipes(), and
        // the plugin's CraftBridgeJei.requestRefresh().
        for (int i = 0; i < 189; i++) {
            serverResendsRecipes.run();
        }
        refresh.request(ClientRefresh.CATALOGS);
        ticks(100);

        List<Object> reached = new ArrayList<>();
        for (Object packet; (packet = connection.readOutbound()) != null; ) {
            reached.add(packet);
        }
        assertEquals(189, serverPackets[0]);
        assertEquals(List.of(new Payload("craftbridge:item_catalog"), new Payload("craftbridge:recipes"),
                        new Payload("fabric:recipe_sync"), new RecipePacket(-1)), reached,
                "one catalog, one recipes message, one sync, then the one recipe packet JEI restarts on");
        assertFalse(ledger.owed());
        assertEquals(List.of(), problems);
    }

    /** The same reload with the gate only watching (the setting off): the storm passes, but the end state is right. */
    @Test
    void withoutHoldingTheReloadStillEndsWithASyncBeforeTheLastRecipePacket() {
        AtomicBoolean seen = new AtomicBoolean();
        GateLedger ledger = new GateLedger(false);
        EmbeddedChannel connection = new EmbeddedChannel(new RecipeGateHandler(RecipePacket.class, ledger, seen));
        refresh.watcher(() -> {
            if (seen.getAndSet(false)) {
                refresh.request(ClientRefresh.RECIPES);
            }
        });
        refresh.recipes(() -> {
            RecipePacket own = new RecipePacket(-1);
            ledger.allow(own);
            connection.writeOutbound(new Payload("fabric:recipe_sync"), own);
        });
        ticks(5);
        // Three bare Bukkit.updateRecipes(): no recipe changes at all, which nothing but the gate can see.
        for (int i = 0; i < 3; i++) {
            connection.writeOutbound(new RecipePacket(i));
        }
        ticks(100);
        List<Object> reached = new ArrayList<>();
        for (Object packet; (packet = connection.readOutbound()) != null; ) {
            reached.add(packet);
        }
        assertEquals(5, reached.size(), "the server's three, then the sync and CraftBridge's own");
        assertEquals(new Payload("fabric:recipe_sync"), reached.get(3));
        assertEquals(new RecipePacket(-1), reached.get(4), "the last recipe packet has the sync right before it");
        ticks(200);
        assertNull(connection.readOutbound(), "and its own packet does not set it off again");
    }
}
