package com.dierks.craftbridge.jei;

import java.util.function.BiConsumer;

/**
 * The one place that decides <em>when</em> clients are sent the server's recipes and custom
 * items again, and in which order.
 *
 * <p>Everything that can make a client's JEI out of date asks here ({@link #request}) instead of
 * sending by itself: a CraftBridge recipe or custom item saved, another plugin's
 * {@code CraftBridgeJei.requestRefresh()}, the recipe set changing under another plugin's hands
 * (the recipe sync watches for that every tick), a recipe packet the server sent on its own.
 * A reload makes hundreds of those in one tick. They are {@linkplain ChangeCoalescer coalesced}:
 * once nothing has changed for {@value #QUIET_TICKS} ticks, each client is sent what it needs
 * <b>once</b>, in the order JEI needs it:
 * <ol>
 *   <li>the item catalog and the exact recipes (the link to the mod), then</li>
 *   <li>the recipe sync, whose last step is the recipe packet that makes JEI start again and
 *       read all of it.</li>
 * </ol>
 * The catalog is sent on every flush, because it is built from the recipes as well as from the
 * items. The recipe sync (and with it a restart of the client's JEI) only when the recipes
 * themselves changed.
 *
 * <p>Owned by the plugin, not by a feature, so a request made while the features are being
 * rebuilt by {@code /craftbridge reload} is not lost. No Bukkit types: the plugin calls
 * {@link #tick()} once a server tick, and the test calls it by hand.
 */
public final class ClientRefresh {

    /** The custom items, or how a plugin describes its recipes, changed. */
    public static final int CATALOGS = 1;
    /** The server's recipe set changed, or a client was sent a recipe packet without its sync. */
    public static final int RECIPES = 2;

    /** Half a second of quiet ends a burst. */
    public static final int QUIET_TICKS = 10;
    /** Five seconds after its first change a burst is acted on however busy it still is. */
    public static final int MAX_WAIT_TICKS = 100;

    private final ChangeCoalescer coalescer = new ChangeCoalescer(QUIET_TICKS, MAX_WAIT_TICKS);
    private final BiConsumer<String, RuntimeException> problems;
    private long tick;
    private Runnable watcher;
    private Runnable catalogs;
    private Runnable recipes;

    /** @param problems told when a step throws (what it was doing, and the exception); the rest still runs */
    public ClientRefresh(BiConsumer<String, RuntimeException> problems) {
        this.problems = problems;
    }

    /** Ask for clients to be brought up to date, for these reasons ({@link #CATALOGS}, {@link #RECIPES}). */
    public void request(int why) {
        coalescer.touch(tick, why);
    }

    /** Whether a request is waiting for its burst to end. */
    public boolean pending() {
        return coalescer.pending();
    }

    /** Run every tick before anything else: the recipe sync looks for changes nobody reported. Null for none. */
    public void watcher(Runnable watcher) {
        this.watcher = watcher;
    }

    /** What sends every linked client its catalog and exact recipes (the link feature). Null for none. */
    public void catalogs(Runnable catalogs) {
        this.catalogs = catalogs;
    }

    /** What sends every JEI client the recipe sync and the recipe packet (the recipe sync feature). Null for none. */
    public void recipes(Runnable recipes) {
        this.recipes = recipes;
    }

    /** One server tick. */
    public void tick() {
        tick++;
        run("looking for recipe changes", watcher);
        int due = coalescer.poll(tick);
        if (due == 0) {
            return;
        }
        // The catalog before the recipe packet: JEI starts again on that packet and reads the
        // catalog then, so it has to be there already.
        run("sending the item catalogs", catalogs);
        if ((due & RECIPES) != 0) {
            run("sending the recipe sync", recipes);
        }
    }

    private void run(String doing, Runnable step) {
        if (step == null) {
            return;
        }
        try {
            step.run();
        } catch (RuntimeException ex) {
            problems.accept(doing, ex);
        }
    }
}
