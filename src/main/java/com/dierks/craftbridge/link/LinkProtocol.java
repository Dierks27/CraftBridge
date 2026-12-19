package com.dierks.craftbridge.link;

import com.dierks.craftbridge.jei.VarInts;

import java.util.ArrayList;
import java.util.List;

/**
 * The wire protocol between the CraftBridge plugin and the optional CraftBridge-Client mod.
 *
 * <p>A vanilla crafting menu has 36 inventory slots and JEI decides craftability by scanning
 * them, so a server on its own can never show more than 36 item types. The mod removes that
 * ceiling by being told what is in storage directly. This class is the contract: <b>the two
 * codebases keep identical copies of it</b> (but for the plugin's one import of its
 * {@code VarInts}), and every payload starts with {@link #VERSION} so a mismatched pair
 * refuses to talk rather than misreading each other.
 *
 * <p>Item stacks are carried as opaque length-prefixed blobs, encoded by the game's own item
 * codec on whichever side is writing. That keeps this class free of both Bukkit and Minecraft
 * — it is pure framing, so it can be unit tested and shared verbatim.
 *
 * <h2>Sizing</h2>
 * A real base has hundreds to low thousands of distinct types in range of one workbench, and
 * the storage view is resent after every transfer and craft, so a full snapshot every time
 * would be wasteful. {@link Storage} is therefore either a full snapshot or a delta, each
 * carrying a sequence number: the client applies deltas in order and asks for a full snapshot
 * with {@link Resync} the moment it sees a gap. A count of zero in a delta means the type is
 * gone. Compression is deliberately not specified until the full snapshot has been measured
 * against a base of that size — {@link #estimatedBytes} exists to do that measuring.
 */
public final class LinkProtocol {

    /** Bumped whenever any payload's layout changes. Both sides must agree exactly. */
    public static final int VERSION = 3;

    public static final String CHANNEL_HELLO = "craftbridge:hello";
    public static final String CHANNEL_STORAGE = "craftbridge:storage";
    public static final String CHANNEL_RESYNC = "craftbridge:resync";
    public static final String CHANNEL_STORAGE_ACK = "craftbridge:storage_ack";
    public static final String CHANNEL_PULL_REQUEST = "craftbridge:pull_request";
    public static final String CHANNEL_TRANSFER_REQUEST = "craftbridge:transfer_request";
    public static final String CHANNEL_TRANSFER_RESULT = "craftbridge:transfer_result";
    public static final String CHANNEL_SESSION_END = "craftbridge:session_end";
    public static final String CHANNEL_ITEM_CATALOG = "craftbridge:item_catalog";
    public static final String CHANNEL_SORT_REQUEST = "craftbridge:sort_request";
    /**
     * Server to client: the server's own recipes with the exact item stacks each slot takes.
     * Added without a version bump: a server only sends it to a client that listens on it, and
     * a client only expects it from a server whose hello carries {@link #FLAG_RECIPES}, so an
     * older half on either side never sees it.
     */
    public static final String CHANNEL_RECIPES = "craftbridge:recipes";

    /** Set in {@link ServerHello#flags} when the server has turned phantom slots off for this player. */
    public static final int FLAG_PHANTOM_SLOTS_OFF = 1;
    /**
     * Set in {@link ServerHello#flags} when the server will sort for this player on a middle-click.
     * A client that does not see it leaves middle-click alone, so a server that cannot sort (an
     * older one, sorting switched off, no permission, the player's toggle off) is never sent a
     * request. The server sends a fresh ServerHello whenever this changes.
     */
    public static final int FLAG_SORT = 2;
    /**
     * Set in {@link ServerHello#flags} when the server sends {@link Recipes} to clients that
     * listen on {@link #CHANNEL_RECIPES}. A client that does not see it (an older server, or the
     * setting switched off) drops whatever recipes it kept from an earlier session.
     */
    public static final int FLAG_RECIPES = 4;

    /**
     * A {@link CatalogEntry#distinguishingKeys} entry {@code pdc:<namespace:key>}: a plugin said
     * this key of its persistent data names the item. Any stack carrying the key is told apart
     * by its value and nothing else (see {@link ItemIdentity}).
     */
    public static final String IDENTITY_PDC = "pdc:";
    /**
     * A {@link CatalogEntry#distinguishingKeys} entry: unnamed stacks of this entry's item are
     * told apart by their custom data alone, not by every component (see {@link ItemIdentity}).
     */
    public static final String IDENTITY_DATA = "data";

    /** {@link RecipeDisplay#kind}: a crafting recipe with a layout ({@code width} x {@code height} slots, row by row). */
    public static final String KIND_SHAPED = "shaped";
    /** {@link RecipeDisplay#kind}: a crafting recipe whose slots go anywhere in the grid. */
    public static final String KIND_SHAPELESS = "shapeless";
    /** {@link RecipeDisplay#kind}: one input slot, cooked in a furnace. */
    public static final String KIND_SMELTING = "smelting";
    /** {@link RecipeDisplay#kind}: one input slot, cooked in a smoker. */
    public static final String KIND_SMOKING = "smoking";
    /** {@link RecipeDisplay#kind}: one input slot, cooked in a blast furnace. */
    public static final String KIND_BLASTING = "blasting";
    /** {@link RecipeDisplay#kind}: one input slot, cooked on a campfire. */
    public static final String KIND_CAMPFIRE = "campfire";

    /** The most parts one set of recipes is split into; a reader refuses more. */
    public static final int MAX_RECIPE_PARTS = 16;
    /** The most distinct stacks one part's table holds; a reader refuses more. */
    public static final int MAX_RECIPE_STACKS = 8192;
    /** The most recipes one part holds; a reader refuses more. */
    public static final int MAX_RECIPES_PER_PART = 4096;
    /** The most slots a recipe has: a full crafting grid. */
    public static final int MAX_RECIPE_SLOTS = 9;
    /** The most stacks one slot lists. */
    public static final int MAX_SLOT_CHOICES = 64;
    /** {@link SortRequest#target}: the open container's own slots. */
    public static final String SORT_TARGET_CONTAINER = "CONTAINER";
    /** {@link SortRequest#target}: the player's own inventory rows. */
    public static final String SORT_TARGET_PLAYER = "PLAYER";

    private LinkProtocol() {
    }

    // ---- payloads --------------------------------------------------------------------

    /** Client announces itself on join. No reply means no CraftBridge, and the mod stays dormant. */
    public record ClientHello(String modVersion) {
    }

    /** The server's reply, which is also what switches the mod on. */
    public record ServerHello(String pluginVersion, int flags) {
        public boolean phantomSlotsOff() {
            return (flags & FLAG_PHANTOM_SLOTS_OFF) != 0;
        }

        public boolean sortAllowed() {
            return (flags & FLAG_SORT) != 0;
        }

        public boolean sendsRecipes() {
            return (flags & FLAG_RECIPES) != 0;
        }
    }

    /** One item type and how many of it are in range. */
    public record Entry(byte[] item, int count) {
    }

    /**
     * @param sequence increments by one per message for a session; a client that sees a gap
     *                 asks for a full snapshot rather than guessing
     * @param full     true for a complete snapshot, false for changes only
     */
    public record Storage(int sequence, boolean full, List<Entry> entries) {
    }

    /** "I am at this sequence and I have fallen behind; send me everything." */
    public record Resync(int lastSequence) {
    }

    /**
     * "I have this snapshot and I am showing it." The server waits for this before taking a
     * player's phantom slots away: a handshake only proves the mod is loaded, and a mod that
     * cannot display what it was sent must leave the player with the server's own view rather
     * than with nothing at all.
     */
    public record StorageAck(int sequence, boolean displaying) {
    }

    /** One crafting-grid slot's acceptable items, for a recipe with no id of its own. */
    public record SlotChoices(int gridIndex, List<byte[]> choices) {
    }

    /**
     * What the player asked for. The client says which recipe it wants and nothing more: it
     * never says what it has, because the server does not trust it.
     *
     * @param basedOnSequence the storage sequence the client's craftability check used, so the
     *                        server can tell it to resync instead of acting on a stale view
     * @param craftCount      how many crafts the grid should hold; 0 for JEI's own behaviour
     *                        (one, or as many as possible with {@code maxTransfer}). The server
     *                        fills at most this many, bounded by what is to hand and stack sizes
     * @param leaveOne        "All but one": every container slot an ingredient is taken from
     *                        keeps at least one of it, as a golem chest always does
     */
    public record TransferRequest(int requestId, int basedOnSequence, boolean maxTransfer,
                                  boolean requireCompleteSets, int craftCount, boolean leaveOne,
                                  String recipeId, List<SlotChoices> slots) {
    }

    /**
     * The player clicked an item in the storage panel. Which item, and which click — nothing
     * about how many, because the server decides that from what is actually in range and how
     * much room the player actually has.
     *
     * @param mode {@code ONE} (a stack, to the cursor), {@code HALF} (half a stack, to the
     *             cursor) or {@code ALL} (as many as fit, into the inventory)
     */
    public record PullRequest(int requestId, byte[] item, String mode) {
    }

    /**
     * The player middle-clicked in a container screen: which screen, and which half of it.
     * Nothing else — the server applies {@code /sort}'s own rules to what it knows is open.
     * Answered with a {@link TransferResult} carrying the same id.
     *
     * @param containerId the open menu's id as the client knows it; a request for a screen the
     *                    server has since closed or replaced is refused, never applied elsewhere
     * @param target      {@link #SORT_TARGET_CONTAINER} or {@link #SORT_TARGET_PLAYER}
     */
    public record SortRequest(int requestId, int containerId, String target) {
    }

    /** Success, or why not — for a transfer, a pull or a sort; shown to the player rather than silence. */
    public record TransferResult(int requestId, boolean ok, String message) {
    }

    /** The session is over: drop the cached snapshot. */
    public record SessionEnd(String reason) {
    }

    /**
     * Custom items the server knows about, so the mod can register JEI subtypes for them and
     * give them their own tiles in the item list. Renamed vanilla items carrying PDC are not
     * distinct registry entries, so without this there is nothing to look their recipe up from.
     */
    /**
     * @param distinguishingKeys how stacks like this one are told apart: {@link #IDENTITY_PDC}
     *                           entries and {@link #IDENTITY_DATA}. Empty (all a server before
     *                           0.20 sends) for the name, or else every component. A reader
     *                           skips entries it does not know
     */
    public record CatalogEntry(byte[] item, String displayName, List<String> distinguishingKeys) {
    }

    public record ItemCatalog(List<CatalogEntry> entries) {
    }

    /**
     * One recipe as it should be shown: what it makes and, per slot, the exact stacks that slot
     * takes. Stacks are indices into the {@link Recipes#stacks} table of the same part.
     *
     * <p>Every kind has the same layout, so a reader can step over a kind it does not know.
     *
     * @param id               the recipe's key, e.g. {@code homecraftmanagement:brownie}
     * @param kind             one of the {@code KIND_} constants
     * @param width            a shaped recipe's columns, otherwise 0
     * @param height           a shaped recipe's rows, otherwise 0
     * @param slots            shaped: {@code width * height} slots row by row, an empty list for
     *                         an empty cell; shapeless: one per ingredient; cooking: the one input
     * @param result           the result stack, count included
     * @param cookTime         cooking time in ticks, 0 for crafting
     * @param experienceMillis cooking experience times 1000, 0 for crafting
     */
    public record RecipeDisplay(String id, String kind, int width, int height, List<List<Integer>> slots,
                                int result, int cookTime, int experienceMillis) {

        /** Whether this is one of the two crafting kinds. */
        public boolean crafting() {
            return KIND_SHAPED.equals(kind) || KIND_SHAPELESS.equals(kind);
        }

        /** Whether this is one of the four cooking kinds. */
        public boolean cooking() {
            return KIND_SMELTING.equals(kind) || KIND_SMOKING.equals(kind) || KIND_BLASTING.equals(kind)
                    || KIND_CAMPFIRE.equals(kind);
        }

        /**
         * What is wrong with this entry, or null when it can be shown. One bad entry is left
         * out by whoever reads the list; it never costs the entries around it.
         *
         * @param stackCount the size of the table the indices point into
         */
        public String problem(int stackCount) {
            if (id == null || id.isEmpty() || id.indexOf(':') <= 0) {
                return "no recipe key";
            }
            if (!crafting() && !cooking()) {
                return "unknown kind " + kind;
            }
            if (result < 0 || result >= stackCount) {
                return "result is not in the stack table";
            }
            if (slots.isEmpty() || slots.size() > MAX_RECIPE_SLOTS) {
                return slots.size() + " slot(s)";
            }
            boolean any = false;
            for (List<Integer> slot : slots) {
                if (slot.size() > MAX_SLOT_CHOICES) {
                    return "a slot lists " + slot.size() + " stacks";
                }
                for (int index : slot) {
                    if (index < 0 || index >= stackCount) {
                        return "a slot's stack is not in the stack table";
                    }
                }
                any |= !slot.isEmpty();
            }
            if (!any) {
                return "every slot is empty";
            }
            if (KIND_SHAPED.equals(kind)) {
                if (width < 1 || width > 3 || height < 1 || height > 3 || slots.size() != width * height) {
                    return slots.size() + " slot(s) for a " + width + "x" + height + " layout";
                }
            } else if (cooking() && (slots.size() != 1 || slots.get(0).isEmpty())) {
                return "a cooking recipe needs exactly one input";
            }
            return null;
        }
    }

    /**
     * The server's own recipes (everything that is not vanilla's), split into parts so that no
     * one payload comes near the custom-payload ceiling. Each part stands on its own: it has its
     * own stack table. A reader keeps the parts of one {@code revision} and swaps the whole set
     * in when the last arrives, so a set that never completes changes nothing.
     *
     * @param revision the same for every part of one set, and different from the set before
     * @param part     0-based
     * @param parts    how many parts the set has, at least 1
     * @param stacks   item blobs, each exactly once
     */
    public record Recipes(int revision, int part, int parts, List<byte[]> stacks, List<RecipeDisplay> recipes) {
    }

    // ---- encoding --------------------------------------------------------------------

    public static byte[] encode(ClientHello hello) {
        return header().writeString(hello.modVersion()).toByteArray();
    }

    public static byte[] encode(ServerHello hello) {
        return header().writeString(hello.pluginVersion()).writeVarInt(hello.flags()).toByteArray();
    }

    public static byte[] encode(Storage storage) {
        VarInts.Writer w = header().writeVarInt(storage.sequence()).writeBoolean(storage.full());
        w.writeVarInt(storage.entries().size());
        for (Entry entry : storage.entries()) {
            w.writeBytes(entry.item()).writeVarInt(entry.count());
        }
        return w.toByteArray();
    }

    public static byte[] encode(Resync resync) {
        return header().writeVarInt(resync.lastSequence()).toByteArray();
    }

    public static byte[] encode(StorageAck ack) {
        return header().writeVarInt(ack.sequence()).writeBoolean(ack.displaying()).toByteArray();
    }

    public static byte[] encode(TransferRequest request) {
        VarInts.Writer w = header()
                .writeVarInt(request.requestId())
                .writeVarInt(request.basedOnSequence())
                .writeBoolean(request.maxTransfer())
                .writeBoolean(request.requireCompleteSets())
                .writeVarInt(Math.max(0, request.craftCount()))
                .writeBoolean(request.leaveOne());
        boolean hasId = request.recipeId() != null && !request.recipeId().isEmpty();
        w.writeBoolean(hasId);
        if (hasId) {
            w.writeString(request.recipeId());
            return w.toByteArray();
        }
        List<SlotChoices> slots = request.slots() == null ? List.of() : request.slots();
        w.writeVarInt(slots.size());
        for (SlotChoices slot : slots) {
            w.writeVarInt(slot.gridIndex()).writeVarInt(slot.choices().size());
            for (byte[] choice : slot.choices()) {
                w.writeBytes(choice);
            }
        }
        return w.toByteArray();
    }

    public static byte[] encode(PullRequest request) {
        return header().writeVarInt(request.requestId()).writeBytes(request.item())
                .writeString(request.mode()).toByteArray();
    }

    public static byte[] encode(SortRequest request) {
        return header().writeVarInt(request.requestId()).writeVarInt(request.containerId())
                .writeString(request.target()).toByteArray();
    }

    public static byte[] encode(TransferResult result) {
        return header().writeVarInt(result.requestId()).writeBoolean(result.ok())
                .writeString(result.message()).toByteArray();
    }

    public static byte[] encode(SessionEnd end) {
        return header().writeString(end.reason()).toByteArray();
    }

    public static byte[] encode(ItemCatalog catalog) {
        VarInts.Writer w = header().writeVarInt(catalog.entries().size());
        for (CatalogEntry entry : catalog.entries()) {
            w.writeBytes(entry.item()).writeString(entry.displayName());
            w.writeVarInt(entry.distinguishingKeys().size());
            for (String key : entry.distinguishingKeys()) {
                w.writeString(key);
            }
        }
        return w.toByteArray();
    }

    public static byte[] encode(Recipes recipes) {
        VarInts.Writer w = header().writeVarInt(recipes.revision()).writeVarInt(recipes.part())
                .writeVarInt(recipes.parts());
        w.writeVarInt(recipes.stacks().size());
        for (byte[] stack : recipes.stacks()) {
            w.writeBytes(stack);
        }
        w.writeVarInt(recipes.recipes().size());
        for (RecipeDisplay recipe : recipes.recipes()) {
            w.writeString(recipe.id()).writeString(recipe.kind());
            w.writeVarInt(recipe.width()).writeVarInt(recipe.height());
            w.writeVarInt(recipe.slots().size());
            for (List<Integer> slot : recipe.slots()) {
                w.writeVarInt(slot.size());
                for (int index : slot) {
                    w.writeVarInt(index);
                }
            }
            w.writeVarInt(recipe.result()).writeVarInt(recipe.cookTime()).writeVarInt(recipe.experienceMillis());
        }
        return w.toByteArray();
    }

    // ---- decoding --------------------------------------------------------------------

    public static ClientHello decodeClientHello(byte[] payload) {
        VarInts.Reader r = open(payload);
        return new ClientHello(r.readString());
    }

    public static ServerHello decodeServerHello(byte[] payload) {
        VarInts.Reader r = open(payload);
        return new ServerHello(r.readString(), r.readVarInt());
    }

    public static Storage decodeStorage(byte[] payload) {
        VarInts.Reader r = open(payload);
        int sequence = r.readVarInt();
        boolean full = r.readBoolean();
        int count = r.readVarInt();
        List<Entry> entries = new ArrayList<>(Math.min(count, 1024));
        for (int i = 0; i < count; i++) {
            entries.add(new Entry(r.readBytes(), r.readVarInt()));
        }
        return new Storage(sequence, full, entries);
    }

    public static Resync decodeResync(byte[] payload) {
        return new Resync(open(payload).readVarInt());
    }

    public static StorageAck decodeStorageAck(byte[] payload) {
        VarInts.Reader r = open(payload);
        return new StorageAck(r.readVarInt(), r.readBoolean());
    }

    public static TransferRequest decodeTransferRequest(byte[] payload) {
        VarInts.Reader r = open(payload);
        int requestId = r.readVarInt();
        int basedOn = r.readVarInt();
        boolean maxTransfer = r.readBoolean();
        boolean completeSets = r.readBoolean();
        int craftCount = r.readVarInt();
        boolean leaveOne = r.readBoolean();
        if (r.readBoolean()) {
            return new TransferRequest(requestId, basedOn, maxTransfer, completeSets, craftCount, leaveOne,
                    r.readString(), List.of());
        }
        int slotCount = r.readVarInt();
        List<SlotChoices> slots = new ArrayList<>(Math.min(slotCount, 9));
        for (int i = 0; i < slotCount; i++) {
            int gridIndex = r.readVarInt();
            int choiceCount = r.readVarInt();
            List<byte[]> choices = new ArrayList<>(Math.min(choiceCount, 64));
            for (int c = 0; c < choiceCount; c++) {
                choices.add(r.readBytes());
            }
            slots.add(new SlotChoices(gridIndex, choices));
        }
        return new TransferRequest(requestId, basedOn, maxTransfer, completeSets, craftCount, leaveOne, "", slots);
    }

    public static PullRequest decodePullRequest(byte[] payload) {
        VarInts.Reader r = open(payload);
        return new PullRequest(r.readVarInt(), r.readBytes(), r.readString());
    }

    public static SortRequest decodeSortRequest(byte[] payload) {
        VarInts.Reader r = open(payload);
        return new SortRequest(r.readVarInt(), r.readVarInt(), r.readString());
    }

    public static TransferResult decodeTransferResult(byte[] payload) {
        VarInts.Reader r = open(payload);
        return new TransferResult(r.readVarInt(), r.readBoolean(), r.readString());
    }

    public static SessionEnd decodeSessionEnd(byte[] payload) {
        return new SessionEnd(open(payload).readString());
    }

    public static ItemCatalog decodeItemCatalog(byte[] payload) {
        VarInts.Reader r = open(payload);
        int count = r.readVarInt();
        List<CatalogEntry> entries = new ArrayList<>(Math.min(count, 1024));
        for (int i = 0; i < count; i++) {
            byte[] item = r.readBytes();
            String name = r.readString();
            int keyCount = r.readVarInt();
            List<String> keys = new ArrayList<>(Math.min(keyCount, 32));
            for (int k = 0; k < keyCount; k++) {
                keys.add(r.readString());
            }
            entries.add(new CatalogEntry(item, name, keys));
        }
        return new ItemCatalog(entries);
    }

    /**
     * Reads one part. Counts that could not be honest (more stacks, recipes, slots or choices
     * than the limits above, a part number outside its set) refuse the whole payload; an entry
     * that is merely wrong in itself is kept and reported by {@link RecipeDisplay#problem}.
     */
    public static Recipes decodeRecipes(byte[] payload) {
        VarInts.Reader r = open(payload);
        int revision = r.readVarInt();
        int part = r.readVarInt();
        int parts = r.readVarInt();
        if (parts < 1 || parts > MAX_RECIPE_PARTS || part < 0 || part >= parts) {
            throw new IllegalArgumentException("recipes part " + part + " of " + parts);
        }
        int stackCount = bounded(r.readVarInt(), MAX_RECIPE_STACKS, "stacks");
        List<byte[]> stacks = new ArrayList<>(Math.min(stackCount, 1024));
        for (int i = 0; i < stackCount; i++) {
            stacks.add(r.readBytes());
        }
        int recipeCount = bounded(r.readVarInt(), MAX_RECIPES_PER_PART, "recipes");
        List<RecipeDisplay> recipes = new ArrayList<>(Math.min(recipeCount, 1024));
        for (int i = 0; i < recipeCount; i++) {
            String id = r.readString();
            String kind = r.readString();
            int width = r.readVarInt();
            int height = r.readVarInt();
            int slotCount = bounded(r.readVarInt(), MAX_RECIPE_SLOTS, "slots");
            List<List<Integer>> slots = new ArrayList<>(slotCount);
            for (int s = 0; s < slotCount; s++) {
                int choiceCount = bounded(r.readVarInt(), MAX_SLOT_CHOICES, "stacks in a slot");
                List<Integer> slot = new ArrayList<>(choiceCount);
                for (int c = 0; c < choiceCount; c++) {
                    slot.add(r.readVarInt());
                }
                slots.add(List.copyOf(slot));
            }
            recipes.add(new RecipeDisplay(id, kind, width, height, List.copyOf(slots),
                    r.readVarInt(), r.readVarInt(), r.readVarInt()));
        }
        return new Recipes(revision, part, parts, stacks, recipes);
    }

    private static int bounded(int count, int limit, String what) {
        if (count < 0 || count > limit) {
            throw new IllegalArgumentException(count + " " + what + ", more than the " + limit + " a payload may carry");
        }
        return count;
    }

    /** Roughly what a full snapshot of this many types costs on the wire, for sizing decisions. */
    public static int estimatedBytes(Storage storage) {
        return encode(storage).length;
    }

    private static VarInts.Writer header() {
        return new VarInts.Writer().writeVarInt(VERSION);
    }

    /** Reads and checks the version so a mismatched pair refuses rather than misreads. */
    private static VarInts.Reader open(byte[] payload) {
        VarInts.Reader r = new VarInts.Reader(payload);
        int version = r.readVarInt();
        if (version != VERSION) {
            throw new IllegalArgumentException("CraftBridge link protocol version " + version
                    + ", but this side speaks version " + VERSION + "; update whichever is older.");
        }
        return r;
    }
}
