# CraftBridge

A Paper 26.2 plugin for the HomeCraft server that bridges the gap between a plugin
server and modded-client conveniences:

| # | Feature | Status |
|---|---------|--------|
| 3 | **Chest sorting** with a per-player trigger (`/sort`, `/sort settings`) | PR 1 |
| 4 | **Admin-defined custom recipes**, fully GUI-driven (`/recipe`) — fills the peaceful-mode gap | PR 2 |
| 2 | **Linked Workbench** — a crafting table that pulls from nearby chests | PR 3 |
| 1 | **JEI `[+]` recipe transfer** for Fabric/JEI clients on a plugin server | PR 4 |
| 2b | **Combo Chest** — one block that browses, pulls from and deposits into every chest in range | PR 9 |
| 1b | **Client link** — the optional [CraftBridge-Client](https://github.com/Dierks27/CraftBridge-Client) mod sees every item in range, not the 36 a server can fake | PR 24 |
| 2c | **Golem chests** — mark a chest or barrel so CraftBridge never takes the last item of any slot | |

Every feature has its own master switch under `features:` in `config.yml`, so any one
of them can be shipped or turned off independently. `/craftbridge reload` re-reads the
config and rebuilds every feature.

## Target environment

* **Paper 26.2** (year-based versioning). Built against the `26.2.build.107-stable` dev bundle
  (paperweight-userdev), which provides `paper-api` at the same version plus the
  Mojang-mapped server for the one NMS class.
* **Java 25** (Paper 26.x requires it). Gradle 9.7 runs on JDK 25 directly, so CI and a
  dev machine need exactly one JDK.
* Mixed Java + Bedrock (Geyser/Floodgate). Every GUI is a plain chest layout so it renders
  through Geyser; JEI-specific features are Java-only by nature.
* Optional integrations (never required): Towny, WorldGuard, LuckPerms, Vault, ProtocolLib,
  JEIServerProxy (CraftBridge loads *before* it so custom recipes are in its snapshot).

## Build

```
./gradlew build
```

The jar lands in `build/libs/CraftBridge-<version>.jar`. The first build takes a few
minutes while paperweight downloads and decompiles the server; CI caches that. Nothing
is shaded — the plugin uses only the Paper API, Paper internals (one class) and the JDK.
Paper 1.20.5+ runs Mojang-mapped, so the plain jar is the production artifact. CI (`.github/workflows/build.yml`) builds every PR,
attaches the jar to the workflow run, and publishes a GitHub Release on `v*` tags.

Install: copy the jar into the server's `plugins/` folder and restart (or start once to
generate `plugins/CraftBridge/config.yml`).

## Commands and permissions

| Command | Permission | Default |
|---------|-----------|---------|
| `/craftbridge reload` / `/craftbridge version` (alias `/cb`) | `craftbridge.admin` | op |
| `/craftbridge page next\|prev` — turn the nearby-storage page at a Linked Workbench | none | everyone |
| `/craftbridge give <player> workbench|combochest|golemmarker [amount]` | `craftbridge.admin` | op |
| `/craftbridge workbench|combochest list` / `refresh` / `display <mode|modelscale|scale|x|y|z|yaw|transform> <value>` | `craftbridge.admin` | op |
| `/craftbridge pack` — the resource pack (block models, custom item art): how it is sent, who loaded it, which custom items have art and which files were skipped, and its sources | `craftbridge.admin` | op |
| `/craftbridge pack rebuild` / `/craftbridge pack glyphs` — build the pack again from every source and re-send it; list the glyph characters | `craftbridge.admin` | op |
| `/craftbridge geyser export` — write the Bedrock pack and Geyser mappings, and copy them into Geyser | `craftbridge.admin` | op |
| `/craftbridge jei` / `/craftbridge jei resync` — recipe-sync state, or re-encode and re-send it now | `craftbridge.admin` | op |
| `/sort` — sort the open container | `craftbridge.sort` | everyone |
| `/sort settings` — pick your trigger and toggles | `craftbridge.sort` | everyone |
| `/sort debug` — print the raw click your client sends when clicking outside a GUI | `craftbridge.sort` | everyone |
| `/recipe` (alias `/recipes`) — the recipe menu; hidden console fallbacks: `/recipe list`, `/recipe reload`, `/recipe remove <id>`, `/recipe import starter` | `craftbridge.recipes.admin` | op |

Every node is declared in `plugin.yml` with a description and a default, so LuckPerms
suggests them. `craftbridge.admin` (op) covers everything that hands out items or changes
server state; `craftbridge.recipes.admin` (op) gates `/recipe` **and every screen it opens**
— the check is re-run on each click, so revoking it mid-session closes the GUI immediately
rather than at the next login. `craftbridge.sort` (everyone) covers `/sort` and every
trigger, middle-click included, and
`craftbridge.sort.others` is reserved for a future "sort any container I'm looking at" admin
tool and does nothing yet.

`craftbridge.page` defaults to **everyone**, deliberately: `/craftbridge page` is the
fallback for the ◀ / ▶ buttons at a Linked Workbench, it changes nothing but the player's own
view of their own inventory, and making it op would break paging for ordinary players. It is
a declared node, so an admin who disagrees can restrict it.

## Feature 3 — chest sorting

**What gets sorted:** chests, double chests, trapped chests, barrels and placed shulker
boxes. Optionally the player's own main inventory rows (never the hotbar, armour or
offhand) — a per-player toggle, gated by `sorting.player-inventory.allowed` and off by
default.

**How it sorts:** every stack that is the same item (same material *and* meta) is merged
into full stacks, then stacks are ordered by category → material name → display name.
Categories come from `sorting.categories` in `config.yml` (tools, weapons, armor, food,
blocks, items by default; patterns are regexes on the `Material` name, plus the special
tokens `@edible`, `@block`, `@default`). Nothing ever leaves the container and the cursor
item is never touched. Locked containers are skipped, and for the sneak-punch trigger the
Towny plot / WorldGuard region is checked first (`sorting.respect-protection`).

**Triggers** (each player chooses in `/sort settings`; stored per UUID in
`plugins/CraftBridge/sort-players.yml`; default from `sorting.default-trigger`):

| Trigger | How |
|---------|-----|
| `DOUBLE_CLICK_OUTSIDE` (default) | click the dark area outside the GUI twice within `sorting.double-click-ms` (400 ms) with an empty cursor |
| `SHIFT_CLICK_OUTSIDE` | shift-click outside the GUI with an empty cursor — *see the caveat below* |
| `SNEAK_PUNCH_BLOCK` | sneak and left-click the container block (block damage is cancelled) |
| `COMMAND_ONLY` | only `/sort` |

**Middle-click sort** (needs the [CraftBridge-Client](https://github.com/Dierks27/CraftBridge-Client)
mod) works *alongside* whichever trigger you picked — it is its own toggle in `/sort settings`
("Middle-click sort (needs CraftBridge Client)", on by default: `sorting.middle-click.default`;
`sorting.middle-click.allowed: false` removes it for everyone), not a fifth trigger, so
`COMMAND_ONLY` does not turn it off. With an empty cursor, middle-click (your pick-block
binding) over a chest's slots sorts the chest — plus your rows if you chose "Also sort my
inventory" — and over your own slots sorts just your main rows, never the hotbar. The mod
only takes the click while the server says it will sort for you (a flag in the link's hello,
re-sent whenever you change the toggle), so on a server that cannot sort, without the
permission or with the toggle off, middle-click stays whatever it was. The server does not
trust the click: the request names only the screen's menu id and which half was clicked; the
id must be the menu open on the server right now, and then the same rules as `/sort` apply
(permission, lock and claim of both halves of a double chest, the cursor must be empty),
rate-limited like every link message. CraftBridge's own menus, the Linked Workbench and
anything else that is not a chest, barrel or shulker box are left alone without a chat line.

### Reality check: what the client actually sends

* **Middle-click needs the client mod.** In survival the vanilla client does not send a
  middle-click inventory packet at all, so a server plugin never sees it. With
  CraftBridge-Client the mod catches the click and sends `craftbridge:sort_request`, and the
  server applies `/sort`'s rules to whatever you have open at that moment (see above). The
  settings GUI's help book says so. Another client-side sorting mod that also uses
  middle-click (Inventory Sorter and the like) will not fire while CraftBridge's is on: turn
  one of the two off.
* **Shift-click outside is fuzzy.** Historically the vanilla client sends a click on the
  area outside a GUI as a `THROW`-mode click with slot `-999` and *without* the shift
  state, and while a screen is open it does not report sneaking either. CraftBridge
  therefore treats `SHIFT_CLICK_OUTSIDE` as "SHIFT_LEFT/SHIFT_RIGHT outside, **or** plain
  LEFT/RIGHT outside while `isSneaking()`", whichever the 26.2 client turns out to send.
  Run `/sort debug`, open a chest and shift-click outside it: the chat line shows the
  raw `ClickType`, `InventoryAction` and sneaking flag. If neither variant ever appears,
  leave the default on `DOUBLE_CLICK_OUTSIDE` — that one only needs two `-999` clicks,
  which every client sends.
* Bedrock players (Geyser) have no "outside the GUI" area; `SNEAK_PUNCH_BLOCK` or `/sort`
  are the reliable choices there.

## Feature 4 — admin-defined custom recipes

The server runs on peaceful, so mob-only drops are unobtainable. `/recipe` lets an admin
add shaped/shapeless crafting recipes entirely in-game, no datapacks, no ids typed.

**Main menu:** New Recipe · Browse Recipes · Import Starter Pack · Reload.

**New recipe:** a 54-slot editor with a real 3x3 grid and a result slot.

* **The regions are framed** so they stand out from the background: a **cyan** frame down
  both sides of the crafting grid, an **orange** frame around the result with a labelled
  item-frame marker above it, a muted frame around the match-mode toggles with its own
  labelled marker, and a neutral dark background everywhere else. Colour is never the only
  cue — the markers are named items, and every frame pane names its region on hover.
* **The grid and result slots start genuinely empty.** No placeholder is ever placed in a
  slot the admin is meant to fill: `Menu#fill` skips editable slots, and
  `RecipeEditorLayout` keeps the editable and decorated slot sets disjoint (unit tested).
  Everything decorative sits in a slot with no handler, and `MenuListener` cancels every
  click, shift-click, drag, number-key swap and drop on those, so nothing can be taken out
  of the GUI. (Before this, the grid was pre-filled with glass panes that clicking handed
  to the admin as real items — a confusing infinite glass source.)
* **Two ways to fill a slot, and only one of them is a real item.** Put a real item in as
  before (fastest when you have it), or **click an empty slot with an empty hand** to open a
  paginated item picker: every item
  the server knows plus CraftBridge's own custom items (its blocks and every custom
  recipe's result), with the same All / Blocks / Tools & armor / Food / Misc quick filters
  used elsewhere and a Custom items filter. Picking sets the slot without consuming or
  requiring anything, so recipes for items that are unobtainable on this server can be
  defined without switching to creative. Chest GUIs only, no anvil text input, so it
  behaves the same on Geyser/Bedrock.
* **Picked ingredients are ghosts.** They are menu state, not inventory contents: while one
  is in a slot that slot is non-editable, so every click, shift-click, drag, number-key
  swap and drop on it is cancelled. Click one to replace it, right-click to clear it; on
  close it simply stops existing. Items you physically placed are the opposite — they stay
  real, behave like vanilla, and come back to you on Save, Cancel or close, exactly once.
  (In v0.3 a picked item was a real removable stack, which was an unlimited source of
  whatever the picker could reach.) The same rule covers the result slot and the copies
  used to seed an existing recipe for editing.
* **Result count:** +/- buttons beside the result slot (click ±1, right-click ±8, clamped
  to the item's stack size). If the result is a stack you physically put in, it is handed
  straight back to your inventory and the editor keeps a display copy, so changing the
  count can never mint items.
* Under each filled grid slot is a match toggle: *any item of this material* (default) or
  *this exact item* (name, enchantments, components). Buttons: Shaped/Shapeless, Save,
  Cancel. The id is generated from the result (`ender_pearl`, then `ender_pearl_2`…). Save
  validates that the result and grid are non-empty, then asks the server whether that
  layout already crafts something (`Bukkit.getCraftingRecipe`); if it does, a warning line
  appears and a second Save click adds the recipe anyway (the older recipe may still win at
  the table).
* Items you put in come back on Save, Cancel or close — including when you leave from the
  item picker rather than from the editor.

**Browse:** paginated list of result items with the shape (`A G A` rows) and legend in
the lore. Left-click edits in place (the grid is seeded with display copies that are
discarded afterwards, so editing never duplicates items), right-click enables/disables
without deleting, shift-right-click deletes after an in-GUI confirm.

**Storage:** `plugins/CraftBridge/recipes.yml`, one entry per recipe, registered on
enable as real server recipes under `craftbridge:<id>`. GUI-written results and exact
ingredients store the full item as base64 (Paper's version-upgradeable
`serializeAsBytes`) plus a readable `material` mirror; hand-written entries need only
`material` (+ `amount`), and may use `{tag: 'minecraft:wool'}` for any item in a tag:

```yaml
recipes:
  ender_pearl:
    type: shaped            # or shapeless
    enabled: true
    result: {material: ENDER_PEARL, amount: 2}
    shape: ['AGA', 'GDG', 'AGA']
    ingredients:
      A: {material: AMETHYST_SHARD}
      G: {material: GLOWSTONE_DUST}
      D: {material: DIAMOND}
  string:
    type: shapeless
    result: {material: STRING, amount: 4}
    ingredients: [{tag: 'minecraft:wool'}, {tag: 'minecraft:wool'}, {material: BAMBOO}, {material: BAMBOO}]
```

**Starter pack:** `recipes-peaceful-starter.yml` ships in the jar (and is copied to the
plugin folder for tuning). *Import Starter Pack* adds every id that does not exist yet —
string, gunpowder, bone, rotten flesh, spider eye, slime ball, ender pearl, blaze rod,
ghast tear, phantom membrane, shulker shell, wither skeleton skull, nether star, totem of
undying, trident. They are "not free" rather than balanced; tune them in Browse or the
file.

**Clients:** every add/remove/toggle/reload calls `Bukkit.updateRecipes()` and unlocks
the recipes in online players' recipe books (and on join). Vanilla clients are current
immediately. JEI clients get the new set live through the **JEI recipe sync** below —
no rejoin, no `/jeiproxy handshake`. (JEIServerProxy does not listen for recipe changes;
it unlocks the recipe book on join and answers a legacy `jei:network` handshake, neither
of which carries recipe data. With `features.jei-recipe-sync: false` the console prints
a rejoin reminder after each change instead.)

### Cooking recipes and custom items

`/recipe` also covers the four cooking types (furnace, smoker, blast furnace, campfire) and
a custom-item registry that recipes reference by id. Selecting a cooking type collapses the
3x3 grid to a single input and exposes cook time and XP; each cooking type is its own recipe,
as vanilla datapacks model them. Custom items are vanilla items with a name, lore and a
`craftbridge:cb_item` tag — they work without a resource pack, so Bedrock players see and use
them — and recipes match the tag rather than the display name, which an anvil can forge. A custom
item can also have a texture of its own: drop `<id>.png` into `plugins/CraftBridge/pack/items/`
and run `/craftbridge reload` (see [Custom block models](#custom-block-models)). A custom item
built on a block (or on seeds, string and the like) cannot be placed, because it would turn into
the plain block; `custom-items.placeable: true` allows it. Custom tools still work.

Full write-up, including the Bedrock/Geyser findings, the furnace recipe-cache caveat and
the `/craftbridge spike` diagnostic: **[docs/cooking-and-custom-items.md](docs/cooking-and-custom-items.md)**.

## Feature 1 — JEI `[+]` recipe transfer

JEI only enables its `[+]` (move items) button when it believes JEI is running on the
server, and then sends a custom payload that a server-side JEI would normally handle.
CraftBridge is that server side. Everything below was read from JEI's source, branch
`26.2` / tag `v26.2.0` (`Common/src/main/java/mezz/jei/common/network/…`,
`Fabric/src/main/java/mezz/jei/fabric/network/…`).

**How the client decides JEI is on the server.** Fabric `ConnectionToServer.isJeiOnServer()`
is `ClientPlayNetworking.canSend(PacketDeletePlayerItem.TYPE)`, i.e. "did the server
announce `jei:delete_player_item` in its `minecraft:register` list". Paper announces every
channel a plugin registered as *incoming*, so registering that channel is the whole
handshake — there is no version exchange. Each packet is sent only if its own channel was
announced too (`sendPacketToServer` checks `canSend(packet.type())`).

**Channels.** One payload id per packet type (no shared channel, no packet-id prefix):

| Channel | Direction | Handled |
|---------|-----------|---------|
| `jei:recipe_transfer_with_result` | client → server | yes (current) |
| `jei:recipe_transfer_counted_with_result` | client → server | yes (current, per-op counts) |
| `jei:recipe_transfer` / `jei:recipe_transfer_counted` | client → server | yes (legacy, no reply) |
| `jei:recipe_transfer_result` | server → client | reply: `VarInt transferId, bool success` |
| `jei:delete_player_item` | client → server | registered only as the presence marker; payload ignored |
| `jei:give_item_stack`, `jei:set_hotbar_item_stack`, `jei:request_cheat_permission`, `jei:cheat_permission` | cheat mode | **not registered** — JEI never sends what the server didn't announce, so cheat mode stays inert |

**Packet layout** (all four transfer channels; `counted` adds the per-op count,
`with_result` appends the id):

```
VarInt opCount, then per op: VarInt inventorySlotId, VarInt craftingSlotId [, VarInt count]
VarInt n, n × VarInt craftingSlotId        the recipe's target grid slots
VarInt n, n × VarInt inventorySlotId       slots the server may draw from
bool maxTransfer                           shift-click [+] = fill as many sets as possible
bool requireCompleteSets
[VarInt transferId]
```

Slot ids are vanilla container-menu indexes = Bukkit `InventoryView` raw slots: crafting
table 0 result / 1-9 grid / 10-45 inventory; player 2x2 grid 0 result / 1-4 grid /
9-44 inventory. **No ItemStacks are on the wire** — the server reads them from the
slots — so decoding needs no NMS codec (the handoff's `RegistryFriendlyByteBuf` plan was
unnecessary for 26.2; `paperweight-userdev` is only pulled in later for recipe sync).

**Server logic.** `jei.TransferEngine` is a line-by-line port of
`BasicRecipeTransferHandlerServer.setItemsWithResult`: validate slots, resolve each op
against the source slot, take one set (or, on shift-click, as many sets as fit — with
`requireCompleteSets` rolling back a partial set), clear the grid, place the sets
(respecting per-slot stack limits), stow cleared items and remainders back into the
inventory, overflow to the player / floor. It is Bukkit-free and covered by unit tests;
the feature wraps it over `player.getOpenInventory()` (must be `WORKBENCH` or
`CRAFTING`, anything else is rejected with a `false` result), writes changed slots back
through the view, calls `updateInventory()`, and replies. Spam-clicking cannot dupe: each
packet is applied synchronously on the main thread against the live slots.

**Logging.** Decode failures go to DEBUG with the byte count (set `debug: true` to see
them). The first packet on each channel is logged once at INFO. The packets carry no
protocol version, so there is nothing to compare — the console line at enable states the
JEI version this was built against (`JEI 26.2.0`).

**Missing items** stay client-side: JEI only sends a transfer when every ingredient is
visible in the player's inventory (or grid); otherwise it shows its red highlight and
never contacts the server.

### JEI recipe sync (`features.jei-recipe-sync`)

Found while reading JEI 26.2: on a server that is not Fabric, JEI loads its recipe list
from the recipe JSONs **bundled with the client** (`VanillaClientRecipeLoader`, "only a
fallback for connections where the server does not send recipe data to JEI"). Server
recipes — CraftBridge's, HomeCraftMgmt's, anyone's — never show up, and JEIServerProxy
does not change that (it only unlocks the recipe book and speaks a `jei:network`
handshake JEI 26.2 no longer has). What JEI does consume is Fabric API's recipe
synchronisation (`fabric-recipe-api-v1`), so CraftBridge speaks that protocol:

* Channel `fabric:recipe_sync` (server → client), payload:
  `VarInt entryCount, then per entry: Identifier serializerId, VarInt n, n × (ResourceKey recipeId, recipe via serializerId's stream codec)`.
  JEI syncs every `minecraft:` serializer; every Bukkit-registered recipe uses one of
  those, so the whole server set is encodable — including every recipe a plugin added with
  `Bukkit.addRecipe`, because Paper's `RecipeMap#addRecipe` puts those in the same map the
  encoder walks (`byKey`, which `values()` returns, *and* `byType`, which CraftBukkit's own
  `RecipeIterator` walks — iterating either sees plugin recipes, so switching iterators
  changes nothing).
* Sent on join directly ahead of the server's own recipe packet, to every client whose brand is
  Fabric (since 0.20.3): JEI starts on that packet, so it starts once, with the server's recipes.
  The packet itself is never held or put off for this. A client that was not reached this way is
  sent the sync a moment after the join, once it has announced the channel, followed by the
  recipe packet (and the recipe book) once more; JEI then starts twice. Vanilla and Bedrock
  clients never announce the channel, so nothing is sent to them.
* Re-sent to everyone whenever the server's recipe set changes: see *Keeping the snapshot
  fresh* below.
* **A sync before every recipe packet.** JEI 26.3 throws its synced recipes away on a recipe
  packet that no sync came before, and falls back to the client's own JSONs ("This Paper
  server does not provide recipes to JEI"). So a recipe packet the server sends a JEI client
  by itself is always followed by the sync and one more recipe packet (since 0.20.2).
* Fabric's configuration-phase "supported serializers" request cannot be answered from
  the Bukkit API (there is no configuration-phase channel API), and is not needed: the
  client only uses it to *limit* what the server sends.
* The payload must fit vanilla's 1 MiB custom-payload limit — Fabric's packet splitter
  only exists on Fabric servers. `jei.recipe-sync.types` is the priority list; types are
  dropped from the end until it fits (a full vanilla set is roughly 100–300 KB).

**Keeping the snapshot fresh.** The encoded payload is a snapshot, and the reason a
plugin's recipes can be missing from JEI is almost always that the snapshot predates them:
plugins register recipes in their own `onEnable`, and CraftBridge enables before anything
later in the alphabet. So the snapshot is rebuilt:

* when the server finishes loading (`ServerLoadEvent` — every plugin has enabled by then,
  and this also covers `/reload`), and pushed to everyone;
* whenever the server's recipe set changes, whoever changed it: CraftBridge's own recipes
  (add, edit, enable/disable, delete, `/recipe reload`), another plugin's `Bukkit.addRecipe`
  or `removeRecipe`, a datapack reload. CraftBridge looks every tick at an object the server
  replaces on each change, so a plugin that reloads (every recipe removed and added back,
  the count the same as before) is noticed too. `Bukkit.updateRecipes()` still runs
  immediately for the vanilla recipe book; the JEI payload follows;
* on join and on the channel announcement, if the recipe set is no longer the one the
  snapshot was taken from — so a joining player never gets a stale blob;
* every 30 seconds while anyone is online, by the same check, as a second look.

**One send per burst (0.20.2).** Paper re-sends the recipe packet to every player for each
single `Bukkit.addRecipe` and `Bukkit.removeRecipe`, and JEI restarts from nothing on each
one. A plugin reloading a hundred recipes one at a time restarted a client's JEI 192 times
and froze the game for most of a minute. Two things now stand between a reload and a JEI
client:

* Nothing is sent on a change any more. Every change (the ones above, and another plugin's
  `CraftBridgeJei.requestRefresh()`) only marks "clients are out of date". Once nothing has
  changed for half a second (five seconds at the latest, if the changes never stop), each
  client is sent, once and in this order: its item catalog and exact recipes (players with
  the mod), the recipe sync, one recipe packet.
* For clients that take the recipe sync, the recipe packets the server sends by itself are
  held back, so the client sees one recipe packet per burst and JEI restarts once. Recipe
  book and tag packets are not touched, and neither is any packet to a vanilla or Bedrock
  client. This is a small handler in the player's network pipeline; it only ever holds that
  one packet type and is taken out when the plugin is disabled. If it misbehaves on your
  server, add `coalesce-recipe-packets: false` under `jei: recipe-sync:` in config.yml and
  run `/craftbridge reload`: every recipe packet then reaches the client again (and JEI
  restarts on each), but the sync is still sent once at the end, so JEI ends with the right
  recipes. The line is not in the bundled config.yml. If the handler does not fit a future
  Paper build the console says so once at startup and the plugin runs the same way.

  The server's own `/reload` disables and enables every plugin, CraftBridge included. It
  holds until it is disabled (it first lets each connection catch up with the packets already
  sent, then makes up for what it held with one recipe packet) and again from the moment it is
  enabled, for the clients that are online, before it registers a recipe of its own. So the
  plugins after CraftBridge in the load order, which are disabled before it and enabled after
  it, are covered both ways. What the server sends in between (its datapack reload, and the
  plugins before CraftBridge in the load order) reaches the client as it comes, a JEI restart
  each; either way the reload ends with the sync and one recipe packet.

  A client with the mod that does not take the recipe sync (another mod loader) is not held
  either: it gets the server's recipe packets as they come, and when CraftBridge's own
  recipes change it is sent its catalog ahead of the packet, as before 0.20.2.

  The best cure is still for a plugin not to re-register recipes that did not change
  (Paper 26.3 also has `Bukkit.addRecipes(...)` and `removeRecipes(...)`, which re-send
  once for a whole list).

**Checking it worked.** The boot line now breaks the payload down by namespace, e.g.
`JEI recipe sync: 1616 recipe(s), 212 KiB [minecraft=1599, craftbridge=4, homecraftmgmt=13]`
— if a plugin's namespace is missing or short, its recipes are not in the payload, and
CraftBridge cross-checks against `Bukkit.recipeIterator()` and logs a WARN naming the
namespace. `/craftbridge jei` prints the same line plus how many clients have it, and
`/craftbridge jei resync` re-encodes and re-sends to everyone on demand. Every successful
send also logs one INFO line naming the player and the channel
(`JEI recipe sync: sent to Dierks on fabric:recipe_sync (1605 recipe(s), 115 KiB [...])`),
and a client that registered JEI's own channels but not ours gets one WARN five seconds
after joining listing the channels it *did* register — that is what a JEI build whose
recipe sync is not `fabric:recipe_sync` (a NeoForge client) looks like, and recipe sync
needs a Fabric client. On the client
side, JEI itself says which set it is using: if it fell back to the client's own recipe
JSONs it prints a recipe-sync warning in chat and in `latest.log`
(`jei.message.server.recipe.sync.*`); no warning means it accepted the payload.

**Inspecting one recipe.** `/craftbridge jei dump <recipe key>` (e.g.
`/craftbridge jei dump homecraftmanagement:pc`) prints the recipe as the server holds it and
again after an encode/decode round trip through the same codecs the payload uses — result,
shape and every ingredient slot, including whether a choice is an `ExactChoice` and what
stacks it carries. That is how to tell what the wire does to a custom-item ingredient
without guessing. Every recipe is also round-tripped at encode time, and one that does not
survive is left out with a WARN naming it: the client decodes the payload in a single pass
and discards **all** of it on the first bad recipe, so shipping one is worse than dropping it.

**What does not survive the wire.** The result item keeps everything — custom name, lore,
PDC, components — because a shaped/shapeless recipe's result is a full `ItemStack`.
*Ingredients* do not: Paper stores an `ExactChoice`'s stacks in a CraftBukkit-only field
next to the vanilla `HolderSet<Item>`, and only the `HolderSet` is in the vanilla
serializer's stream codec, so an exact-match ingredient arrives at JEI as its plain item
type (a renamed barrel shows as a barrel *in the ingredient slot*; the recipe and its
result are correct). There is no way around it on this channel: JEI only accepts
`minecraft:` serializers here (`RecipeSyncImpl.isSynced`), and a payload naming any other
serializer — including JEI's own `jei:jei_shaped`, which *could* carry full stacks — is
rejected wholesale by the client decoder.

Since 0.20 a player with the CraftBridge-Client mod (0.5.0 or newer) gets the exact ingredients
another way: the client link sends them whole, and the mod shows them in JEI's own categories in
place of the synced copy. See *What JEI shows* under [Feature 1b](#feature-1b--the-client-link).

This is the only feature that touches server internals (`jei.nms.PaperRecipeSyncEncoder`,
compiled with paperweight-userdev against the pinned dev bundle). It is loaded
reflectively: if a future 26.x build renames something, the feature logs one WARN and
disables itself, and the rest of the plugin is unaffected. Names it depends on:
`RecipeManager.recipes.values()`, `RecipeHolder#id()/value()`, `Recipe#getSerializer()/getType()`,
`RecipeSerializer#streamCodec()`, `RegistryFriendlyByteBuf` + `writeIdentifier`/`writeResourceKey`,
`ClientboundUpdateRecipesPacket(getSynchronizedItemProperties(), getSynchronizedStonecutterRecipes())`,
`ServerRecipeBook#sendInitialRecipeBook`.

## Feature 2 — Linked Workbench

A crafting table that can pull ingredients from the chests around it.

**The block.** Physically an invisible `BARRIER` under the display (since 0.16, so the model
can be any shape), or with `linked-workbench.display.invisible-block: false` a normal
`CRAFTING_TABLE` as before. Either way right-clicking it opens the vanilla crafting menu (which
JEI knows how to fill), and breaking it goes through a normal block break, so Towny/WorldGuard
checks keep working. A barrier cannot be mined, so a left-click picks the block up at once,
with the crafting table's particles and sound. The menu closes when the player walks more than
8 blocks away or the block is gone. It is placed from a special item — a crafting table carrying the model (see
[Custom block models](#custom-block-models)), or in `display.mode: head` a player head wearing
the configured texture, named *Linked Workbench*, PDC-tagged `craftbridge:linked_workbench` — and
tracked in `plugins/CraftBridge/linked-workbenches.yml` (`type` + world + xyz + display UUID +
owner + yaw; the same file holds Combo Chests). Breaking it drops the place-item back; burning or exploding a crafting table does too (a barrier
does neither); pistons cannot move it. Craftable (`craftbridge:linked_workbench`, shape and
ingredients in `linked-workbench.recipe`; default: crafting table in the middle, 4
chests in the corners, 3 copper ingots, 1 ender pearl at the bottom).
Admins: `/craftbridge workbench give`.

**The look.** By default (`display.mode: model`) the display shows the block's model from
CraftBridge's resource pack to players who loaded it, and a plain crafting table to everyone
else; see
[Custom block models](#custom-block-models). The rest of this paragraph is `display.mode: head`.
On placement an `ItemDisplay` holding the head is spawned at the block,
scaled ≈ 2.02 so the half-block head model covers the table with a hair of overlap,
rotated to face the player who placed it (yaw snapped to 90°), persistent, tagged
`craftbridge:linked_display` = the table key, with its UUID stored on the record. It
has no hitbox, so the block underneath stays the interaction target.
`transform`, `scale`, the offsets and `yaw-offset` live in `config.yml` and can be
dialled in live with `/craftbridge workbench display <scale|x|y|z|yaw|transform>
<value>` (saves config + respawns every loaded display) — the defaults (`NONE`, 2.02,
entity at block centre-top) are derived from the item renderer's `-0.5` model
translation and the skull renderer's geometry, not from an in-game test, so expect to
tune them once. If `NONE` looks wrong, `HEAD` is the other candidate; `FIXED` is
half-size and rotated 180°, so it needs scale ≈ 4.04 and `yaw-offset: 180`.

A startup sweep (and a sweep whenever a chunk's entities load) removes any tagged
display whose table is gone (WorldEdit / Towny regen) and respawns missing displays for
tables that still exist, or whose look (mode, item, geometry) no longer matches `config.yml`.
The same sweep swaps the block underneath when `invisible-block` changed: tables placed before
0.16 become barriers as their chunks load (or back, when it is switched off). A record whose block
is no longer a barrier or a crafting table is forgotten — the place-item is not refunded in that
case. Geyser does not draw item displays, so over a barrier each Bedrock player's client is sent
a plain crafting table (a barrel for a Combo Chest) at that spot, for them only; the server keeps
the barrier, so clicking and breaking work as for everyone. With `bedrock.show-displays` on
(GeyserDisplayEntity draws the display) that is left out. Bedrock players never get phantom
slots: they have no JEI, and Geyser showed the storage items as real ones, so the recipe list
offered recipes the grid could not make. Over a real crafting table they see the table (model displays are hidden from them unless
`bedrock.show-displays` is on), or a head display as a generic head or not at all.

**Nearby storage** = every chest, trapped chest, double chest (counted once), barrel and
placed shulker box within `linked-workbench.radius` (8) blocks that the player may use:
vanilla lock, Towny plot permission (reflection), then a synthetic `PlayerInteractEvent`
any protection plugin can cancel (`respect-protection`). Hoppers and furnaces are never
read.

**Using it.** Right-click → a real vanilla crafting menu attached to the table
(`MenuType.CRAFTING`, `checkReachable`), tracked as a *linked session*. Placing a linked
table is the whole opt-in: no mode, no sneak-click, no activation step. Vanilla's reach
check closes it when the player is more than 8 blocks away or the table is gone; death,
teleport, quit, kick and Escape end it too.

**Phantom inventory slots (`linked-workbench.phantom-slots`).** JEI decides on the
*client* whether a transfer is possible: its handler scans the inventory slots of the open
menu for the recipe's ingredients and, if any are missing, shows the red highlight and
never sends `jei:recipe_transfer` — so server-side sourcing alone can never fill a grid
from chests. (Confirmable on the live server: with `debug: true`, click `[+]` with an
empty inventory and no "First JEI packet on …" line ever appears.) CraftBridge therefore
makes the client *see* nearby storage as inventory:

* On open, nearby storage (chests, barrels, shulkers, double chests within the radius,
  permission-checked; hoppers/furnaces and Combo Chest barrels excluded) is aggregated by
  item type. Each of the player's **empty** inventory slots (main + hotbar; armour and
  offhand excluded, and `phantom-reserve-empty-slots` left free so JEI can still shuffle
  leftovers) is shown — packet-only, via `ClientboundContainerSetSlotPacket` on the open
  crafting menu — holding one type, capped at the stack size, with the lore line
  *"From nearby storage (N available)"*. The real inventory is never touched.
* **Only phantom slots are special, and only in one direction.** Every interaction with the
  player's own slots, the crafting grid and the result is left to vanilla — pick up, place,
  shift-click, drag, number keys, double-click collect, offhand swap, craft, take the result.
  Hand-placing items into the grid and crafting with them works exactly as at a plain
  crafting table. `workbench.WorkbenchClicks` decides this and is unit tested for every click
  type against every kind of slot, because getting it wrong is what broke hand-crafting twice.
* **Putting something into a phantom slot is always allowed.** The slot genuinely is empty
  server-side — phantoms are packet-only — so placing there is an ordinary vanilla move and
  the phantom simply relocates on the next rebuild. Drags are never refused either: a drag
  only ever puts items down.
* **Clicking a phantom takes the items for real, in one click.** Left-click puts a stack
  straight **on the cursor** — like taking it out of a chest, ready to place — right-click
  half a stack, and shift-click fills the player's empty inventory slots instead (shift-click
  has no cursor semantics). The pull runs in the same tick as the click, and the slot's true
  contents and the cursor go to the client immediately rather than on the next scheduled
  rebuild: waiting for that is what left the client drawing a phantom the player had already
  taken, so the next click was spent re-syncing instead of doing what they meant. Amounts are
  bounded so a pull can never overflow (`workbench.PullPlanner`, unit tested). Storage is re-scanned
  first, so a container emptied or locked since the snapshot moves what is really there
  rather than what the snapshot claimed. Anything that somehow does not fit goes back into
  storage rather than onto the floor. Number keys, drops, double-click collect and offhand
  swaps on a phantom are cancelled and the slot re-sent — they have no sensible meaning on
  contents that are not really there.
* **Nothing creates or destroys items.** Storage plus inventory plus the cursor is counted
  before and after in `StorageAccountingTest`, across every pull mode, stack size and
  full-inventory case, and across a session ending while the player is still holding a pulled
  stack. That last case needs no code of ours: Paper drops a carried item at the player's feet
  on disconnect (its own "Drop carried item when player has disconnected" patch) and vanilla
  does the same when a container closes, so the item is always visible and recoverable —
  intervening would risk handing it back *and* dropping it.
  Items pulled into the crafting grid by a JEI transfer can be taken into the inventory like
  any other — it is the same move as clicking the phantom, by a slower route — and whatever
  is still in the grid on close goes back to the container it came from.
* `[+]` / shift-`[+]`: when JEI's transfer draws from a phantom slot, the server pulls the
  real items out of the recorded containers (nearest first) straight into the grid and
  records the origin per grid slot. Items the engine "stows" into a phantom slot go back
  into storage. If a chest emptied between snapshot and click, the grid is trimmed by the
  shortfall. Real slots behave exactly as before; the shift-`[+]` top-up still runs after.
* After every click, craft and transfer the snapshot is rebuilt and re-sent so counts stay
  honest; slots that stopped being empty get their real content re-sent.
* On session end (close, death, teleport, out of range, quit, kick) `updateInventory()`
  re-syncs the real inventory; sessions are in-memory only.
* JEI's `delete_player_item` and cheat-mode packets are never acted on (the latter are not
  even registered), so nothing can be "deleted" out of a phantom slot.

**The 36-type ceiling, and paging.** A `CraftingMenu` has exactly 36 player-inventory
slots, JEI's transfer handler reads only the slots of the open container, and that menu has
no scrollable region a server can write into — so **at most 36 item types can be visible to
JEI at any instant**, and in practice fewer: only genuinely empty slots are used, minus
`phantom-reserve-empty-slots`. A base with 400 item types in range cannot show them all at
once, and no amount of server-side work changes that. (A fake container, a resized menu or
a custom menu type all lose `[+]` entirely: JEI's transfer handler is registered against the
vanilla crafting menu.) So instead:

* **Pages.** Storage types are split into pages of "however many free slots there are". With
  more than one page, the last two free slots become ◀ / ▶ buttons (barriers, which are an
  ingredient in no recipe, so JEI ignores them); clicking one turns the page. There is also
  `/craftbridge page next|prev` for when the buttons do not fit (fewer than three free
  slots) — the only `/craftbridge` subcommand that needs no permission.
* **Order, so page one is almost always the right page:** items that are ingredients in
  recipes *this player has unlocked* first, most-used first (`RecipeIngredientIndex`, built
  once from `Bukkit.recipeIterator()` on the first workbench open, weighted per player from
  `getDiscoveredRecipes()` when the table is opened), then raw count descending, then
  alphabetically.
* **The action bar** says where you are on open and on every change:
  *"Nearby storage — page 1/12 (417 types)"*.
* **No free slots at all** (a completely full inventory): nothing is shown, nothing real is
  ever overwritten, and the action bar says *"Nearby storage hidden — no free inventory
  slots."* once.

A search box would beat paging, but it needs text input (an anvil GUI or chat), which
breaks on Geyser/Bedrock — so it is deliberately not built. If it is ever wanted it should
land behind its own config flag, with paging staying the default.

Implementation: `workbench.PhantomManager`; the one NMS call lives in
`workbench.nms.PaperSlotPackets` (the same packet CraftBukkit's own
`CraftInventoryPlayer#setItem` sends) and is loaded reflectively, so a rename on a
future 26.x build disables just this feature with one WARN.

**Getting the block:** craft it, or `/craftbridge give <player> workbench [amount]`.

## Feature 2b — Combo Chest

A storage terminal: one block that shows everything in every chest around it, hands it
out, and takes deposits — no activation, no modes, and no sneak-clicking.

**The block.** Physically an invisible `BARRIER` under the display, or with
`combo-chest.display.invisible-block: false` a `BARREL` as before 0.16; breaking goes through a
normal block break either way, so Towny/WorldGuard rules apply, and a left-click picks up the
barrier at once. Placed from a PDC-tagged item (`craftbridge:combo_chest`) and tracked
in the same `linked-workbenches.yml` as the workbench, with `type: combo_chest`. An
`ItemDisplay` sits on the barrel: the Combo Chest model from the resource pack (see
[Custom block models](#custom-block-models)), or in `display.mode: head` the head from
`combo-chest.head-texture` (blank uses the built-in Combo Chest head, `none` falls back to
`display-item` — a plain `CHEST`).
A head model is half a block, so both kinds default to scale 2.02 with the entity at the
top of the block; the chest item model wants scale 1.16 at the block centre instead.
Tune it live with
`/craftbridge combochest display <mode|modelscale|scale|x|y|z|yaw|transform> <value>`. Breaking it drops
the Combo Chest item back; burning/exploding do too; pistons cannot move it; the sweep
that fixes stray workbench displays covers Combo Chests as well. Craftable
(`craftbridge:combo_chest`; default shape `HEH / CBC / HRH`: barrel in the middle, 4
chests in the corners, 2 copper ingots, an ender pearl on top and a comparator below;
`combo-chest.recipe` in `config.yml`).

**Right-click** opens the terminal GUI instead of the barrel. The barrel underneath is
*never* storage, and nothing can put anything in it: it is skipped by the terminal itself,
by other Combo Chests, by the Linked Workbench and by the phantom-slot snapshot; it is
refused as a deposit destination at the point of writing rather than merely filtered out of
the caller's source list; and hoppers and droppers cannot move items into it either.

Exclusion is keyed by `world:x:y:z` (`workbench.BlockKeys`, unit tested) rather than by
comparing `Location` objects, whose equality folds in the world reference plus yaw and
pitch. A single mismatch there turns "skip this container" into "use this container", which
is how a deposit could end up inside the terminal it was made from — listed in the terminal
and reachable from no chest.

* **Range and permissions.** Every chest, trapped chest, double chest (once), barrel and
  shulker box within `combo-chest.radius` (8) blocks that the player may open — vanilla
  lock, Towny plot permission, then a synthetic `PlayerInteractEvent` any protection
  plugin can cancel. Hoppers and furnaces are never touched.
* **Browse.** Contents are aggregated by item type (same type + same components), sorted
  count-descending, 45 per page with Previous/Next arrows in the bottom row. Each entry
  shows the total available across all containers. Quick filters — *All / Blocks / Tools
  & armor / Food / Misc*, derived from the sorter's category rules — sit in the bottom row.
* **Pull.** Click an entry = one stack into your inventory; shift-click = as many as fit.
  Items come out of the nearest containers first. "No room in your inventory" if full.
* **Deposit.** Four gestures, all handled by the shared GUI base: left-click anywhere in
  the terminal with an item on the cursor (the whole stack), right-click (one item),
  shift-click an item in your own inventory, or drag over the terminal (a drag that spans
  both inventories deposits only the part aimed at the terminal; the rest stays on the
  cursor). Your own inventory keeps ordinary click behaviour the whole time, so an item can
  always be picked up onto the cursor to start a deposit. Where it lands is a fixed order (`workbench.DepositPlanner`, unit
  tested), the same for a single click and a shift-click bulk move:
  1. top up partial stacks of the same item (same components), nearest container first,
     up to the item's stack size;
  2. then an empty slot in a container that already holds that item, nearest first;
  3. then an empty slot in the nearest container with space;
  4. anything still left stays with you, with "No room in nearby storage" — a deposit
     never destroys part of a stack.

  So 5 cobblestone deposited while a nearby chest holds a stack of 10 makes one stack of
  15, rather than a second stack in a free slot. Locked or no-permission containers are
  never written to because they never make it into the scan, and a shulker box is never
  put inside another shulker box.
* **Live.** Every click (pull, deposit, page, filter) re-scans, so hoppers and other
  players' changes show on the next click. The info icon in the middle of the bottom row
  shows the container count, item-type count and page.
* **With the client mod.** A player with
  [CraftBridge-Client](https://github.com/Dierks27/CraftBridge-Client) also gets its storage
  panel beside the terminal, driven by the same snapshot, delta and pull messages as at a
  Linked Workbench: every item type the terminal reads (its radius, never a terminal barrel,
  golem chests keeping their last item), clickable to take a stack, half a stack or as many
  as fit. Panel pulls go through the terminal's own sources and redraw its list; pulls and
  deposits in the terminal update the panel at once. The terminal GUI itself is unchanged,
  for everyone.

**Getting the block:** craft it, or `/craftbridge give <player> combochest [amount]`.
Both blocks share the code in `workbench.*`: `BlockKind` picks the physical block,
tag, recipe key, config section and display defaults per kind.

## Feature 2c — Golem chests

Copper golems, hopper filters and item sorters decide where things go by what a slot
*already holds*. A Linked Workbench, a JEI `[+]` or the Combo Chest that takes the last item
out of such a slot breaks the sorter without a word. A **golem chest** is a chest, double
chest or barrel that CraftBridge never takes the last item of any slot from.

* **Marking.** Craft the **Golem Chest Marker** (default: copper ingot over honeycomb over a
  stick, `golem-chests.recipe` in `config.yml`; or `/craftbridge give <player> golemmarker`)
  and right-click a chest, double chest or barrel with it in your main hand: that toggles the
  mark, with a chat line and a sound, and the container does not open. A double chest is
  marked (and unmarked) on both halves. Only a player who may use the container — lock,
  Towny, protection plugins, both halves — may mark it. A Combo Chest's barrel is a terminal,
  not storage, and cannot be marked.
* **Where the mark lives.** In the block's own persistent data (`craftbridge:golem_chest`),
  so it moves with nothing and survives restarts. Breaking the block forgets it; the chest
  that drops is an ordinary chest.
* **Seeing the marks.** While you hold the marker (either hand), marked containers within
  `golem-chests.radius` (16) blocks show `golem-chests.particle` (`WAX_ON`) every half
  second — to you only. Only players holding the marker cost anything, and for them only the
  block entities of the chunks in range are looked at.
* **The rule.** Every CraftBridge read of storage counts a marked container as
  `amount - 1` per slot (`workbench.TakePlanner`, unit tested), and every pull honours the
  same number, taking from the fullest slots first. That covers the Linked Workbench's
  phantom slots and its JEI transfers, the client mod's storage panel and `[+]`, and the
  Combo Chest's list and pulls — they all go through `workbench.StorageScanner`. Deposits
  are unaffected, and so is anything that is not CraftBridge (a player opening the chest can
  take everything as usual).
* `golem-chests.enabled: false` turns the whole thing off: no marker, no recipe, and marks
  already placed are ignored until it is turned back on.

## Custom block models

The Linked Workbench and the Combo Chest look like themselves, not like a crafting table and
a barrel, for every player whose client loads CraftBridge's resource pack. Everyone else sees
the plain vanilla block, and the blocks work the same for everyone.

**Any shape (0.16).** Under each display is an invisible barrier, so a model does not have to
fill the block: the Linked Workbench is a small table with a tool rack and a screen, with room
around it. The barrier is the hitbox, a full block whatever the model's shape. Players without
the pack see the display draw a plain crafting table or barrel instead. `display.invisible-block:
false` (per block) puts the real crafting table or barrel back under the display, as before 0.16;
the model must then cover the whole block, and players without the pack see the real block.
Changing it converts the blocks already placed as their chunks load.

**A lid that opens, and an in-use look (0.17).** Next to a block's model, `<id>_lid.json` is a lid
that swings open on its back edge like a chest's while anyone has the block open, and
`<id>_active.json` is the whole block's look while it is in use. Both are optional; see "A lid that
opens" in `src/main/resources/resourcepack/README.md`.

**Before removing CraftBridge** (or switching `features.linked-workbench` off), set
`invisible-block: false` for both blocks and run `/craftbridge reload` with every area that has
one loaded, or visit them: without CraftBridge a barrier stays a barrier, invisible and
unbreakable in survival. The real crafting tables and barrels it turns back into stay usable. The same pack can give custom items from
`/recipe` a texture of their own (*Custom item art* below).

**How it works.** In `display.mode: model` (the default, per block under
`linked-workbench.display` and `combo-chest.display`) the display over each block holds a
vanilla `crafting_table` / `barrel` item whose `custom_model_data` string is
`craftbridge:linked_workbench` / `craftbridge:combo_chest`. The pack's
`assets/minecraft/items/crafting_table.json` and `barrel.json` draw that string as CraftBridge's
model and every other crafting table and barrel as vanilla. The display is hidden by default
and shown to one player at a time, once their client reports the pack loaded; declining the
pack, a failed download, or the pack being removed hides it again. Over a barrier (the default)
the display is shown to everyone instead: the pack draws the model, a client without it the
vanilla block. The place-item (recipe,
`/craftbridge give`) is the same tagged block item, so it shows the model in hands and
inventories too; place-items handed out before the update (heads) keep working.
Until the pack can be sent (`resource-pack.url` set, or the built-in host on), model mode
falls back to the heads, so an upgraded server keeps its look until you upload the zip.
`display.mode: head` brings back the textured-head look for everyone, no pack needed;
`/craftbridge workbench display mode head` switches live.

**Custom item art.** Drop `<id>.png` into `plugins/CraftBridge/pack/items/` (made on first
start) and run `/craftbridge reload`; the id is the one on the custom item editor's Save button.
The texture is square, 16, 32, 64 or 128 pixels, or a strip of frames with an `.mcmeta` to
animate it, and a Blockbench model can go beside it as `<id>.json`. Players with the pack see the
texture in inventories, in hands and on the ground. Players without it, and Bedrock players, see
the plain base item with the same name, lore and recipes. Custom items built on player heads keep
their skin. Every other item of that type stays exactly vanilla: the pack's definition for the
base item falls back to Minecraft's own, copied out of the client jar for each version CraftBridge
supports (26.2 and 26.3). On a Minecraft version it has no table for, no custom item gets art and
the log says so, until CraftBridge is updated. If another resource pack (the clock pack, say) also
changes the base item, only the pack higher in the player's list wins, so build textured custom
items on an item no other pack changes. The start and reload log has one line saying which items
have art and which files were skipped, and why. The details, including animation, Blockbench and
the namespace to use in a model, are in `src/main/resources/resourcepack/README.md`.

**The pack.** On every start (and `/craftbridge reload`) CraftBridge builds the pack from the
files in its jar (`src/main/resources/resourcepack/java/`), the custom item art in
`plugins/CraftBridge/pack/items/`, and any files in `plugins/CraftBridge/pack/overrides/java/`
(which win over both), writes it to `plugins/CraftBridge/pack/craftbridge-java.zip` and logs its
SHA-1. Its `pack.mcmeta` is written for the server's own Minecraft version (97.0 to 97.1 on
26.3). The zip is byte-for-byte the same until its files change, so the hash (and every client's
cached copy) only changes when the pack really does.

Since 0.19.0 this is **the server's only pack**: other plugins add their art through a small API,
downloaded packs (the clock pack) and hand-made art go into `plugins/CraftBridge/pack/sources/`,
and CraftBridge merges them all, hands out font characters for icons and menus (glyphs), and
re-sends the pack on `/craftbridge pack rebuild`. It is built once every plugin has enabled.
The full guide (folder layout, merge rules, `glyphs.json`, the API, settings) is
[`src/main/resources/resourcepack/README.md`](src/main/resources/resourcepack/README.md#the-servers-one-pack-sources-glyphs-and-the-api).

**Getting it to players.** The pack is sent when either block uses `display.mode: model` or at
least one custom item has art. Players are offered it as they connect, before they enter the
world (`resource-pack.prompt` is the text on the download screen; `required` is `true` by default
since 0.19.0, `false` lets players decline), and players online during a `/craftbridge reload` or
`/craftbridge pack rebuild` are offered the new one.

What happens at the prompt (since 0.20.2):

| The player's game | `required: true` | `required: false` |
|---|---|---|
| has not answered yet | the join waits, for as long as the connection is open | after a minute the player is let in, and the prompt comes up again in the world |
| accepted and is downloading | the join waits until it has loaded or failed | the join waits while the download makes progress (two minutes at most without any), then lets the player in; the pack shows when it has loaded |
| loaded it | in, with the pack | in, with the pack |
| declined | disconnected ("This server requires a custom resource pack"); a vanilla client leaves by itself | in, without the pack, not asked again |
| could not download or load it | in, without the pack; told once in chat; the console names the address | the same |

A failed download never keeps a player out, required or not: otherwise nobody could join while
the pack's address is down. Nobody plays unasked: a player who reaches the world without having
answered (or after a reload changed the pack while they were joining) gets the prompt there.
Bedrock players are never offered the Java pack.
Choose one:

* **Your own website (`resource-pack.url`, the usual choice).** Upload
  `plugins/CraftBridge/pack/craftbridge-java.zip` and set the address, e.g.
  `url: "https://www.lilahcraft.com/craftbridge/craftbridge-java.zip"`. Players download it
  straight from the web server, so this works behind a Velocity proxy or WireGuard tunnel where
  the game server has no reachable web port. CraftBridge always sends the SHA-1 of the pack it
  built itself: a client refuses a file that differs (for example an upload from an older
  CraftBridge) and keeps the plain blocks. At startup CraftBridge also downloads the file at the
  URL once and logs whether it is current; a mismatch logs *"the uploaded pack is out of date:
  upload plugins/CraftBridge/pack/craftbridge-java.zip"*. **After every change to the art (a
  `/craftbridge reload` or a plugin update that changed it), upload the new zip.** Since 0.20.1 a
  CraftBridge update alone no longer changes the pack, unless its notes say its own pack files
  changed; the startup check below tells you either way. A pack with
  no custom item art is the same as 0.14's (same SHA-1), so updating from 0.14 alone needs no
  upload.
* **The built-in web server (`resource-pack.host`).** Off by default. `host.enabled: true`
  serves the zip on `host.port` (8765) at `http://<public-address>:<port>/pack/<sha1>.zip` (or
  `<public-url>/pack/<sha1>.zip` with `host.public-url`; `/craftbridge-java.zip` keeps working).
  The port must be reachable by players: on HomeCraft, 8080 (HomeCraftManagement) and 8100
  (BlueMap) are taken, and players come in through the proxy, so the port has to be relayed
  from the proxy. `public-address` may include a port (`play.example.com:25580`) when the relay
  uses a different one. The server only runs while `url` is blank.

With neither (or `resource-pack.enabled: false`) the pack is not sent, one console line says so,
and every model display stays hidden: everyone sees the vanilla blocks, and every custom item
looks like its base item. `/craftbridge pack` shows the hash, the address players download from,
how many online players loaded it, each custom item that has art (base item, texture size,
generated or custom model) and each skipped item or file with the reason.

**Bedrock (Geyser/Floodgate).** Bedrock clients cannot load a Java pack, and Geyser answers
"declined" for them, so they see the plain blocks. With Floodgate (or Geyser) installed on this
server CraftBridge recognises Bedrock players and never offers them the pack. To show them the
models too:

1. `/craftbridge geyser export` writes `CraftBridge.mcpack` (the Bedrock pack),
   `craftbridge_mappings.json` (a Geyser v2 custom item mapping: `crafting_table` / `barrel` with
   our `custom_model_data` string become the Bedrock items `craftbridge:linked_workbench` /
   `craftbridge:combo_chest`) and `geyserdisplayentity_craftbridge.yml` to
   `plugins/CraftBridge/geyser/`. When `plugins/Geyser-Spigot` exists it also copies them into its
   `packs/` and `custom_mappings/` folders (and the display mapping into
   `extensions/geyserdisplayentity/Mappings/` when that extension is installed). If Geyser runs
   on a proxy on the same machine, set `bedrock.geyser-folder` to Geyser's folder there, in
   single quotes so the backslashes stay as they are:
   `geyser-folder: 'C:\Users\server\MCServerManager\Servers\Velocity\plugins\Geyser-Velocity'`.
   The export then copies into that folder instead. Anywhere else, copy the files yourself.
   Custom items with art get Bedrock icons too: the export adds each one's PNG (the first frame
   of an animation) and a mapping on its base item. A custom item with only a model of its own
   and no PNG gets no icon.
2. Geyser's `config.yml` needs `enable-custom-content: true`. Restart the server Geyser runs on
   (the proxy, when it runs there): Geyser only loads new packs and mappings when it starts.
   Bedrock players now see the place-items with their own icons and 3D models in hand, and
   custom items with their icons.
3. Geyser does not draw item display entities; the
   [GeyserDisplayEntity](https://github.com/GeyserExtensionists/GeyserDisplayEntity) extension
   does. Install it, put its own Bedrock pack (`GeyserDisplayEntityPack.mcpack`, in the `packs`
   folder of its repository) into Geyser's `packs/` folder, keep the display mapping in its
   `Mappings/` folder, set
   `bedrock.show-displays: true` in CraftBridge's config and reload. Bedrock players are then
   shown the displays. Recognising them needs Floodgate or Geyser on this server; without either,
   they count as Java players who declined the pack.

**Editing the models (Blockbench).** Open
`src/main/resources/resourcepack/java/assets/craftbridge/models/block/linked_workbench.json`
(or `combo_chest.json`) in Blockbench, edit, export over the same file and save the textures.
To try a change without rebuilding, copy the changed files into
`plugins/CraftBridge/pack/overrides/java/` (same folders as below `java/`), run
`/craftbridge reload` and, with `url`, upload the new zip. The front of each model is its north
face; the display turns it toward the player who placed the block. The Bedrock pack is
`src/main/resources/resourcepack/bedrock/` (overrides in `plugins/CraftBridge/pack/overrides/bedrock/`,
applied by `/craftbridge geyser export`). `src/main/resources/resourcepack/README.md` has the
details, and `tools/generate_pack_textures.py` regenerates the starter textures.

**What was not tested in game.** The pack is checked by unit tests (every model, texture,
geometry and identifier one file names exists in another; the `custom_model_data` strings match
between plugin, pack and mappings) and against Mojang's 26.2 formats, but the look in game, the
Bedrock hand positions and the GeyserDisplayEntity placement are untested starters that may need
tuning (`model-scale`, the Bedrock `animations/craftbridge.animation.json`, the extension's
`y-offset`). The same goes for custom item art: unit tests check, for every item in both
Minecraft versions, that the generated item definition falls back to Minecraft's own exactly, and
that the generated models and their textures line up, but the look in game and the Bedrock icons
are untested.

## Feature 1b — the client link

JEI decides whether a recipe's `[+]` is available by scanning the slots of the open menu, so
a server on its own can show it at most **36 item types** — the free slots of a crafting
table's inventory (Feature 2's phantom slots). A real base has hundreds. The optional
[CraftBridge-Client](https://github.com/Dierks27/CraftBridge-Client) mod removes that ceiling
by being told what is in range directly.

**Nobody has to install it.** A player without the mod never says hello, is never sent
anything, and keeps phantom slots and the `jei:recipe_transfer` path exactly as before.

**Phantom slots are only taken away once the mod proves it can replace them.** The handshake
is not enough: the client must acknowledge a storage snapshot *and* say it is drawing it
(`craftbridge:storage_ack`) before the server stops faking items into that player's inventory.
This rule exists because the first release did not have it — the mod said hello, the phantoms
went away, and the mod had nothing to show, which left the player with less than they had
without it. A mod that cannot display what it is sent now degrades to the server's own view,
never to nothing.

* **The wire contract** is `link.LinkProtocol` (channels, payloads, sizing) and
  `docs/link-protocol.md`. Both halves keep the same copy of it and every payload starts with
  a protocol version, so a mismatched pair says so in chat and stays dormant rather than
  misreading each other.
* **Clicking an item in the mod's panel** is the same act as clicking a phantom slot, and goes
  through the same code (`workbench.StoragePull`, shared by both paths so they cannot drift):
  left takes a stack to the cursor, right takes half a stack to the cursor, shift takes as many
  as fit into the inventory, and anything that fits nowhere goes back into storage rather than
  onto the floor. The client names the item and the click; the server decides the amount from
  what is in range and how much room the player has.
* **Every snapshot is logged** at INFO with the player, sequence, type count and byte size,
  and so is the acknowledgement that comes back. "The client sees no storage" is then a
  question the console answers rather than one that needs a special build.
* **Storage** is sent as a full snapshot when the workbench opens and as deltas afterwards,
  each with a sequence number; a client that sees a gap asks for a fresh snapshot rather than
  acting on a view that lies about counts. Changes are found by re-reading the containers once
  a second, because a hopper filling a chest is not something the plugin is told about — the
  phantom slots this replaces re-scanned on every click for the same reason. A quiet second
  sends nothing.
* **A transfer is the server's work, not the client's.** The request names a recipe (and, for
  a display with no registered recipe, what each slot would accept) and nothing else — never
  what the player has, never how much. The server looks the recipe up in its own registry,
  counts the player's inventory and the containers in range itself, and decides what may be
  taken and from where (`link.GridPlanner`, unit tested: one item type per slot decided once,
  the scarcest ingredient setting how many sets are made, stack sizes respected, the player's
  own items spent before storage is touched). The worst a modified client can do is ask for a
  recipe it could have asked for by clicking.
* **How many, and "All but one".** Since link protocol v3 the request can carry a craft count
  (the mod's scroll-over-`[+]` and right-click prompt): the grid is filled for at most that
  many crafts, bounded by what is to hand and by stack sizes exactly as a max transfer is.
  "All but one" makes every container the request reads keep one of each slot it takes from,
  as a golem chest always does; the player's own inventory is spent as usual.
* **Middle-click sorting** (`craftbridge:sort_request`) is offered through a flag in the
  server's hello (`FLAG_SORT`), set only when sorting is on, middle-click is allowed, the
  player has `craftbridge.sort` and their toggle is on, and re-sent whenever they change it.
  The request carries the menu id the client clicked in and which half; the server refuses a
  menu id that is not the one open now, rate-limits it (`link.InboundGuard`), and otherwise
  decides by the same rules as `/sort` (`sort.MiddleClickRules`, unit tested). The answer
  comes back on `transfer_result`. The menu id is read by `link.nms.PaperMenuIds`; if that
  ever fails, middle-click sorting switches off and nothing else does.
* **Before the grid is refilled it is emptied** by the same rules a close uses — items that
  came from a container go back to it, the rest to the player — so nothing is lost and nothing
  is duplicated. Items pulled from storage remember which chest they came from and go back
  there when the session ends.
* **Custom items and their recipes** are sent on hello: a catalog of every custom item, and
  every non-vanilla recipe with the exact stacks its slots take. See *What JEI shows* below.
* **`link.nms.PaperItemBlobs`** is the only new server-internals class: item stacks travel as
  the bytes vanilla's own slot codec produces, so components survive the trip and neither side
  has to know what they mean. If those names ever move, the link switches itself off at boot
  and the plugin carries on with phantom slots.

### What JEI shows: custom items and their real recipes

A custom item on a Paper server is a vanilla item a plugin dressed up (plugin data, a name, food
components, a model from the resource pack). It is not a registry entry, so on its own JEI has
no tile for it, and the recipes that reach JEI through `fabric:recipe_sync` show its ingredients
as the plain items underneath: a Brownie as "bone meal + brick + brick". With the mod (0.5.0 or
newer), on hello and whenever the recipes change, each linked player is sent:

* **The item catalog** (`craftbridge:item_catalog`): one entry per custom item. CraftBridge's
  own blocks and custom items, the result of every non-vanilla recipe, every exact ingredient
  of those recipes (so an item that is only ever an ingredient has a tile too), and whatever
  other plugins list through the API below (items no recipe makes: crops, seeds). JEI's search
  finds them by the name on the item.
* **The recipes** (`craftbridge:recipes`): every crafting, furnace, smoker, blast furnace and
  campfire recipe outside the `minecraft` namespace, with the exact stacks each slot takes.
  They are read from the server's own copy of the recipe: a `RecipeChoice.ExactChoice` keeps
  its stacks there, and a recipe that had to be registered with plain materials can be
  described through the API. The mod registers them in JEI's vanilla categories under the
  recipe's own id and hides the plain-typed synced copy, so each recipe shows once, with Batter
  and Chocolate in its slots. On NeoForge, which receives no recipe sync from a Paper server,
  these are the server recipes JEI shows.

**One item, whatever it looks like.** The same food sits in a pack user's hand with the pack's
model and comes out of a recipe without it. Each catalog entry says how its stacks are told
apart (`link.ItemIdentity`, unit tested, the same file in the mod): by the persistent-data key a
plugin named; else by the custom name, as before 0.20; else, for an unnamed item with plugin
data, by that data alone, ignoring the model; else by every component, as before. So "show
recipe" on a held food finds the recipes of its tile whichever look it has. The last rule is
kept for an item whose plugin data does not tell its stacks apart (two catalog items with the
same data that differ in more than their model), and named items and textured heads are keyed
exactly as they were.

**The look this player sees.** The catalog and the recipes are built per player
(`link.DisplayPlan`, unit tested). When an item is known in more than one look, a player whose
client loaded the pack is sent the one with the pack's model and everyone else the one without;
a model that needs a pack the player did not load is taken off rather than sent to draw as a
missing texture. What a plugin lists for the player through the API wins over both. A pack
answer after hello (a late download, `/craftbridge pack rebuild`) sends that player's items
again.

**Bounds.** At most 512 catalog entries and 768 KiB of them; at most 2048 recipes, 32 stacks per
slot, in parts of about 256 KiB (at most 8), each stack written once per part. What does not fit
is left out with one console warning and keeps its plain look in JEI; a recipe or a plugin
callback that throws costs that one entry. Nothing here is requested by the client: it all
follows the hello, which `link.InboundGuard` limits to one a second per player.

**Old and new together.** The link protocol is still version 3. The recipes travel on a channel
a 0.4.0 mod does not listen on, so it is never sent them, and it is sent the catalog exactly as
0.19 built it (CraftBridge's own items and recipe results, no keys, at most 256); the hello's
new flag is a bit it ignores. A 0.5.0 mod on a
CraftBridge before 0.20 sees no flag and no keys, keeps no stored recipes for that server, and
behaves as 0.4.0 did. Players without the mod are sent nothing, as ever.

**[+] and described recipes.** A Linked Workbench `[+]` for a recipe a plugin described fills
each described slot only with the item it was described with (the registered choice of such a
recipe is a bare material, and any bone meal in range would lay out a grid that crafts nothing).

### For plugin authors: your items and recipes in JEI (`CraftBridgeJei`)

Most plugins need nothing: a recipe registered with `Bukkit.addRecipe` is read as it is, and its
result and its `ExactChoice` ingredients get tiles. The API is for what cannot be read from a
recipe. In `plugin.yml`:

```yaml
softdepend: [CraftBridge]
```

On enable (compile against the CraftBridge jar with `compileOnly`, or call it by reflection:
every signature uses JDK and Bukkit types only):

```java
CraftBridgeJei jei = Bukkit.getServicesManager().load(CraftBridgeJei.class);
if (jei != null) {                                    // CraftBridge missing or older: carry on
    jei.registerIdentity(this, List.of(new NamespacedKey(this, "food")));
    jei.registerItems(this, player -> everyItemAsThisPlayerSeesIt(player));
    jei.describeRecipe(this, new NamespacedKey(this, "food_brownie"),
            List.of(List.of(batter), List.of(chocolate), List.of(chocolate)));
}
```

| Method | What it does |
|---|---|
| `registerIdentity(plugin, Collection<NamespacedKey> keys)` | the persistent-data keys that say which of your items a stack is (the key holding `"pizza"`). A stack carrying one is then the same item to JEI whatever else differs: the pack's model, an anvil rename, damage, other data on the stack |
| `registerItems(plugin, Function<Player, Collection<ItemStack>> items)` | items for JEI's list, among them those no recipe makes. Asked on the server thread for each player the list is sent to; return the items as that player sees them (with your pack's model if their pack loaded). The same look is used wherever the item appears in a recipe sent to that player |
| `describeRecipe(plugin, NamespacedKey recipe, List<Collection<ItemStack>> slots)` | what a registered recipe's slots really take, for a recipe registered with plain materials because the plugin checks the items itself. Shapeless: one entry per ingredient, in the order added; shaped: one per cell of the shape, row by row; cooking: exactly one. An empty entry leaves that slot as registered. At most 9 slots of 64 stacks |
| `requestRefresh()` | send every player with the mod their list and recipes again (combined into one send with everything else that changes within half a second); only for changes while the server runs |

* The interface is `com.dierks.craftbridge.api.CraftBridgeJei`, published in Bukkit's
  `ServicesManager` beside `CraftBridgePack`. It only grows: new methods come with defaults, so
  a plugin built against it keeps working (`API_VERSION` says which; 1 = 0.20.0).
* Display only. Nothing here changes how a recipe matches, what crafting produces or what an
  item is, and players without the mod are sent nothing.
* A second call replaces the first; `null` (or an empty key list) removes. What a plugin
  registered is ignored while it is disabled. A description that does not fit its recipe (the
  wrong number of slots) is ignored and logged once; a function that throws is skipped and
  logged once.
* Without `registerIdentity`, an unnamed item is told apart by its custom data as a whole. That
  is right unless the data also holds something that differs from stack to stack (an owner, a
  counter); then name the key that is the item's id.
* By reflection (no compile dependency), load the class through CraftBridge's class loader:

```java
Plugin cb = Bukkit.getPluginManager().getPlugin("CraftBridge");
Class<?> api = Class.forName("com.dierks.craftbridge.api.CraftBridgeJei", true, cb.getClass().getClassLoader());
Object jei = Bukkit.getServicesManager().load(api);   // null before 0.20
api.getMethod("registerIdentity", Plugin.class, Collection.class).invoke(jei, this, keys);
api.getMethod("registerItems", Plugin.class, Function.class).invoke(jei, this, items);
api.getMethod("describeRecipe", Plugin.class, NamespacedKey.class, List.class).invoke(jei, this, key, slots);
```

## Configuration

See the comments in `src/main/resources/config.yml`. Everything reloads with
`/craftbridge reload`.

**Updating is drop-in-the-jar.** A `config.yml` from an older version is upgraded on startup
(`config.ConfigMigrator`): the old file is kept as `config.yml.bak-v<old version>`, settings
added since are filled in with their defaults and comments, entries new in a release are
added to lists once, and nothing you have set is changed. One log line says what was done,
and `config-version` at the end of the file records it, so a second boot changes nothing.
See `CHANGELOG.md` for the details.

Beyond that, every setting falls back to a built-in default, and a top-level section your
`config.yml` does not have is named once at boot with a line saying the defaults are in use —
nothing throws, and nothing silently stops working. In particular a recipe block that cannot be parsed (missing, empty, or left over
from a version with a different shape) is reported by *key* with what was wrong —
"`combo-chest.recipe.shape` is unusable — no rows: expected 1 to 3 rows like
['HEH', 'CBC', 'HRH']" — and the built-in recipe is registered instead, so the block is
never left uncraftable. `config.ShapeSpec` does that validation and is unit tested.

## Development notes

* Package layout: `com.dierks.craftbridge.<feature>`; each feature implements
  `CraftBridgePlugin.Feature` and is only constructed when its switch is on.
* `gui.Menu` / `gui.MenuListener` is the shared click-driven chest GUI base (with
  optional editable slots for menus that take real items). Two rules hold everywhere: a
  slot with no handler cancels every interaction, and `fill` never puts a decorative item
  in an editable slot — so no GUI item is ever removable unless it is explicitly an item
  the player is meant to receive. Clicking an *empty* editable slot with an empty cursor
  (a no-op in vanilla) is routed to the menu, which is how the editor opens its picker.
  Menus can also opt into deposits (`acceptsDeposits()` / `deposit(...)`): cursor clicks,
  shift-clicks from the player inventory and drags over the menu are cancelled and
  routed through `deposit`, which returns whatever did not fit.
* **What a click means is a table, not a chain of ifs.** `gui.MenuClicks` maps
  (region x click type x cursor state x slot state) to one action, with a test per cell,
  and `MenuListener` only carries the decision out. The rule it enforces is that a gesture
  which merely *puts items down* is never refused by default: in the player's own
  inventory the fallback is plain vanilla behaviour, and exactly two gestures are refused,
  each because it reaches up into the menu — shift-click (which would shove items into
  button slots) and double-click collect (which would vacuum the menu's icons onto the
  cursor, minting items). This is the same shape as `workbench.WorkbenchClicks`, and for
  the same reason: a blanket "cancel anything we did not build" broke an ordinary
  put-things-down gesture twice — at the workbench, and then in the Combo Chest, where
  cancelling every click in the player's own inventory meant an item could not be picked
  up onto the cursor at all, so no cursor or drag deposit could even begin. Item loss and
  item minting both come down to one sum, `MenuClicks#keptOnCursor`, which is stated once
  and asserted.
* `integration.ContainerAccess` is the one place that answers "may this player use this
  container?": vanilla lock → Towny (reflection, optional) → a synthetic
  `PlayerInteractEvent` any protection plugin can cancel.
* Pure logic (`sort.SortAlgorithm`, `sort.SortCategoryRules`, `recipes.RecipeShape`) has
  no Bukkit dependency and is covered by JUnit tests; `./gradlew test` runs them.
* `jei.ClientRefresh` (owned by the plugin) is where every "clients need the recipes or the
  item catalog again" goes: `RecipeRegistry#notifyClients`, `CraftBridgeJei.requestRefresh()`
  and the recipe sync's own every-tick look at the server's recipe set all call
  `request(...)`, and the link feature and the recipe sync are called back once per burst,
  catalog first. `jei.ChangeCoalescer` is the timing, with the tick passed in.
  `recipes.RecipeRegistry#onChange` is still there for anything else that wants to hear
  that the registered set changed.
