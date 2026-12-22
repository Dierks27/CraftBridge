# Changelog

## Unreleased

No new commands or settings, and no change to the link protocol; no new version of the mod is
needed for any of this.

* **JEI no longer says "This Paper server does not provide recipes to JEI" on every join.** The
  server sends the recipe packet JEI starts on in the middle of the join, before a plugin is told
  of the player, and CraftBridge sent the recipe sync a moment after it. So JEI started with the
  client's own recipes, said so in chat, and started again when the sync came. The sync now goes
  out directly ahead of that packet, as on a Fabric server, to every client whose brand is Fabric.
  JEI starts once, with the server's recipes. On a server without CraftBridge the message still
  comes, and is still true.
* **Nothing is held back or put off for this.** The server's recipe packet always goes out as it
  did, whatever happens to the sync, so JEI cannot be left without its start. A client that was not
  sent the sync this way (another brand, a Paper build this does not fit) gets it a moment after
  the join, as before.
* **One JEI start less after every server start, for players with the mod.** An ingredient made
  from a tag ("any wool") was listed in another order each time the server started, which the mod
  took for changed recipes. The order is now always the same.
* A player's first join with the mod, and the first after the custom items or their recipes really
  changed, still starts JEI a second time: the mod asks for the items only once it is in the world.
* A Fabric client without the Fabric API's recipe sync is sent the payload (usually 100 to 200 KB)
  as well, once per join, and ignores it.

## 0.20.2

Fixes from a check with a real 26.3 client (Fabric, JEI 31.17). No new commands, no change to
the link protocol: every version of the mod works as before, and so does every plugin that
uses `CraftBridgePack` or `CraftBridgeJei`.

* **A plugin reload no longer freezes JEI clients.** Paper re-sends the recipe packet to every
  player for each single `Bukkit.addRecipe` and `Bukkit.removeRecipe`, and JEI starts again
  from nothing on each one: `/hcm reload` (about 190 of them in one tick) restarted a client's
  JEI 192 times and froze the game for 45 seconds. For clients that take the recipe sync,
  CraftBridge now holds the server's own recipe packets back and sends one, after the sync,
  when the changes have stopped for half a second. Whichever plugin caused them, and for
  `/craftbridge reload` and a datapack reload (`/minecraft:reload`) too. The server's own
  `/reload` switches CraftBridge off and on as well: it holds until it is disabled and again
  from the moment it is enabled, so the plugins after it in the load order are covered both
  ways, and only what the server sends in between reaches the client as it comes (on the test
  server a `/reload` with 94 recipes of another plugin reached a JEI client as 3 recipe
  packets). Recipe book and tag packets are not touched; vanilla and Bedrock clients get
  every packet as before. To switch it off, add `coalesce-recipe-packets: false` under
  `jei: recipe-sync:` in config.yml (the line is not in the bundled file) and run
  `/craftbridge reload`.
* **JEI keeps the server's recipes after a reload.** JEI 26.3 drops its synced recipes on a
  recipe packet that no sync came before ("This Paper server does not provide recipes to
  JEI"), and CraftBridge did not send the sync again: it only noticed a change in the *number*
  of recipes, and a reload ends with as many as it began with. It now looks every tick at an
  object the server replaces on every recipe change, and it sees every recipe packet the
  server sends a JEI client, so a bare `Bukkit.updateRecipes()` is followed by the sync as
  well. This part works with the setting above off, too.
* **One send per burst.** A saved recipe or custom item, another plugin's
  `CraftBridgeJei.requestRefresh()` and a recipe change anywhere on the server are collected
  for half a second (five at most, if they never stop). Each client is then sent, once and in
  this order: the item catalog and exact recipes (players with the mod), the recipe sync, one
  recipe packet. A `/craftbridge reload` used to send the catalog and the sync twice.
* A client with the mod that does not take the recipe sync (another mod loader, or
  `features.jei-recipe-sync: false`) gets every recipe packet as before, and is still sent
  its catalog ahead of the packet when CraftBridge's own recipes change.
* **A required pack is waited for.** The join waited one minute for an answer to the pack
  prompt and then let the player in whatever had happened; a client drops an unanswered
  prompt when it enters the world, and nobody asked again, so the player had no pack and no
  prompt (`required: true` included). Now, with `resource-pack.required: true` the join waits
  at the prompt for as long as the connection is open, the way vanilla does for a server's
  own required pack. With `required: false` the player is let in after a minute and the
  prompt comes up again in the world.
* **Declined and failed.** With `required: true` a client that declines and does not leave by
  itself is disconnected with vanilla's "This server requires a custom resource pack" (a
  vanilla client already leaves when it declines). A client that could not download or load
  the pack is let in without it, required or not, so a pack address that is down never locks
  everyone out; the player is told once in chat, and the console now names the address for a
  failure at the join as well (it was silent there).
* A connection that loaded the pack and closed before reaching the world no longer makes the
  next join skip the offer. A pack rebuilt while someone is at the prompt is offered to them
  in the world.
* The console no longer says "JEI clients need to rejoin ... because features.jei-recipe-sync
  is off" on every `/craftbridge reload` while the recipe sync is on.

## 0.20.1

* **A CraftBridge update no longer changes the pack by itself.** The pack's description named the
  plugin's version ("Server pack, built by CraftBridge 0.20.0"), and the description is part of the
  zip. So every update changed the pack's SHA-1 even when no art changed, and a server that hosts
  the zip itself (`resource-pack.url`) had clients failing the download until the new zip was
  uploaded. The description is now "Server pack, built by CraftBridge". **This update changes the
  pack one last time: with `resource-pack.url`, upload the new zip once.** After that, only a
  change to the art (or to CraftBridge's own pack files) changes it.

## 0.20.0

JEI shows the server's custom items and their recipes the way a mod's would be shown, for players
with CraftBridge-Client 0.5.0. Nothing changes for players without the mod, and 0.4.0 keeps
working as it did (the link protocol is still version 3).

* **Real ingredients in JEI.** Every crafting, furnace, smoker, blast furnace and campfire recipe
  that is not vanilla's is sent to the mod with the exact item each slot takes, on the new
  `craftbridge:recipes` channel. A Brownie shows Batter and Chocolate, not bone meal and bricks;
  Fried Chicken is cooked from Breaded Chicken, not a rabbit hide. Exact ingredients are read
  from `RecipeChoice.ExactChoice`; `fabric:recipe_sync` is unchanged and still carries the plain
  copy for everyone else.
* **A tile for every custom item.** The catalog now also lists the exact ingredients of those
  recipes and the items other plugins register (crops, seeds: things no recipe makes). Up to 512
  items (was 256), with a byte limit.
* **One item, whichever look it has.** Each catalog entry says how its stacks are told apart. An
  unnamed item carrying plugin data is told apart by that data and no longer by its resource-pack
  model, so "show recipe" on a held food matches its tile and its recipes with the pack on or off.
  Named items and textured heads are keyed as before.
* **The look each player sees.** Items are sent per player: with the pack's model for a player
  whose client loaded the pack, without it for everyone else, and again when a pack answer
  arrives later.
* **For other plugins: `CraftBridgeJei`**, a second small service beside `CraftBridgePack`:
  `registerIdentity(plugin, keys)`, `registerItems(plugin, player -> items)`,
  `describeRecipe(plugin, recipeKey, slots)`, `requestRefresh()`. JDK and Bukkit types only, so
  it can be called by reflection. See "For plugin authors" in the README.
* A Linked Workbench `[+]` for a recipe a plugin described fills the described slots with those
  items only.
* The hello carries a new flag (`FLAG_RECIPES`); `docs/link-protocol.md` has the new message and
  the catalog keys. No new settings.

## 0.19.0

CraftBridge's pack becomes the server's one pack. Everything that worked before works the same:
`pack/items/` art, `/craftbridge pack`, every `resource-pack.*` setting and
`craftbridge-java.zip`.

* **Other plugins add their art.** A small API, `CraftBridgePack`, published in Bukkit's
  ServicesManager: `registerSource(plugin, id, folder or jar folder)`, `glyph(key)`,
  `space(pixels)`, `requestRebuild()`. HCM, Collins and SafeLamp can soft-depend on it.
* **Drop-in sources.** Every folder or `.zip` in `plugins/CraftBridge/pack/sources/` is added
  (a downloaded pack can go in as it is; its `pack.mcmeta` is ignored). This is how the clock
  pack comes in.
* **One merged pack.** Fonts, atlases, `sounds.json` and lang files merge; Minecraft's item
  definitions merge too, so CraftBridge's custom-item cases sit on top of the clock pack's
  `clock.json`. Any other file in two sources is a conflict, logged with both names and decided
  by `resource-pack.priority`, never by load order. Every file that changes Minecraft's own
  assets is listed at every build. Broken JSON is left out with a warning and the rest builds;
  missing textures, parents and models are warned about.
* **Glyphs.** Private Use Area characters handed out by key (`hcm:coin`), stored in
  `pack/glyphs.yml` so a key keeps its character for good. Sources declare them in `glyphs.json`;
  CraftBridge writes the font. Fixed space characters (U+F801 = 1 pixel left, U+F821 = 1 right)
  for menus. `/craftbridge pack glyphs` lists them.
* **Built once every plugin has enabled**, and again on the new `/craftbridge pack rebuild`,
  which re-sends the pack to everyone online (same id, new hash: no relog).
* `pack.mcmeta` is written for the server's own Minecraft version (read from the server).
* The built-in web server sends `/pack/<sha1>.zip`, keeps the previous pack downloadable, and
  still serves `/craftbridge-java.zip`. `/craftbridge pack` also lists the sources.
* New settings: `resource-pack.id`, `resource-pack.priority`, `resource-pack.host.public-url`
  (config-version 7, added to existing configs). `resource-pack.required` now defaults to `true`;
  an existing config keeps its own value.
* The pack runs even with the Linked Workbench and recipes off, since other plugins use it.

## 0.18.0

* **The Combo Chest opens.** It is chest-shaped now (14 pixels wide, a 10-pixel body and a
  5-pixel lid with a copper latch), with the same textures: the copper ring and teal gem on the
  lid, the storage screen on the front. While anyone has it open, the lid swings up on its back
  edge with a chest's sound, and shuts when the last player closes it. Inside it is hollow and
  dark, with a copper ingot and a teal gem lying on the floor.
* **The Linked Workbench stands on legs.** Jeff's table is 4 pixels taller, on four stripped-oak
  legs, with a stripped-oak top that overhangs the base by a pixel and carries the grid; the
  tools, the screen and the buttons are where they were. Java and Bedrock.
* **A block with a lid is whole in hands and inventories.** Its item definition draws the body
  alone only where the block's display draws it (display context `none`) and body plus lid
  everywhere else, so the place-item is not lidless.
* The Bedrock Combo Chest has the same chest shape, closed (Bedrock does not animate the lid).
  The Bedrock pack goes to 1.4.0. With `resource-pack.url`, upload the new Java zip; run
  `/craftbridge geyser export` and restart the proxy.

## 0.17.2

* **Bedrock models stand on the floor.** Tested on a Bedrock client through GeyserDisplayEntity:
  0.17.1's `y-offset: -0.5` sank both blocks a block into the ground; `0.5` puts them on the
  floor, upright and facing the right way. Run `/craftbridge geyser export` and restart the proxy
  (it replaces `extensions/geyserdisplayentity/Mappings/craftbridge.yml`).

## 0.17.1

First look at the blocks on Bedrock through GeyserDisplayEntity (thanks to Jeff's test):

* **Bedrock models sit upright on the block.** The extension draws a display's item in its hand
  and tilts that hand for flat items, which tipped CraftBridge's 3D models forward and moved them
  off the block. The models now attach to the display's own bone instead of its hand, and the
  display mapping sets their height (`y-offset`; see 0.17.2 for the measured value). Items held by players are unchanged. The Bedrock pack goes to 1.3.0.
* **`/craftbridge geyser export` says when GeyserDisplayEntity's own pack is missing.** The
  extension needs `GeyserDisplayEntityPack.mcpack` (from the `packs` folder of its GitHub
  repository) in Geyser's `packs` folder; without it Bedrock players see nothing at all where the
  blocks stand, and nothing said why.

Run `/craftbridge geyser export` and restart the proxy.

## 0.17.0

### New

* **Lids that open like a chest's.** Put `linked_workbench_lid.json` or `combo_chest_lid.json`
  next to the block's model (in the jar, or in `pack/overrides/java/` to try it): the block's own
  model is then everything but the lid, and the lid is drawn as a second piece that swings 90
  degrees open on its back bottom edge, smoothly and with a chest's sound, while anyone has the
  block open, and shuts when the last player closes it. The hinge is worked out from the lid
  model, so there is nothing to configure. Over the invisible block only.
* **An in-use look.** `linked_workbench_active.json` or `combo_chest_active.json` is the block's
  whole model while someone is using it (a lit screen, a tool off its peg); the display swaps to
  it and back.
* The pack gets the cases for these models only when they exist, so without them it is byte for
  byte what it was, and nothing needs uploading. The start log names the extras each block has.
  Bedrock players see neither.

## 0.16.3

* **Model blocks really face the player now.** An item display draws a model's north face the way
  the display itself points, and CraftBridge had turned every model display half a turn too far,
  so each model's back faced the player who placed it: the Linked Workbench showed its screen,
  and the Combo Chest's panel faced away. The models are unchanged (the front is still the north
  side in Blockbench); the displays are turned instead, including every block already placed,
  which is respawned once as its chunk loads. Nothing to upload: the resource pack is the same.

## 0.16.2

* **The Linked Workbench faces the right way.** The tool rack is the front, toward the player who
  places it, and the panel with the glowing screen is at the back, as Jeff built it; 0.16 and
  0.16.1 had turned both the Java and the Bedrock model around. The Bedrock pack goes to 1.2.0 so
  clients download it again: run `/craftbridge geyser export` and restart the server Geyser runs
  on. With `resource-pack.url`, upload the new Java zip.

## 0.16.1

* **The Linked Workbench's Bedrock model** is now Jeff's table too, converted from his Blockbench
  Bedrock export: the same shape and textures as the Java model. Bedrock geometry draws from one
  texture, so the eight textures are one 64x32 sheet and every face points at its part of it. Bedrock players see it in hand and
  in the inventory through Geyser's custom items, and over the block with GeyserDisplayEntity
  (`bedrock.show-displays`); without that extension they keep the plain crafting table. The
  Bedrock pack's version goes to 1.1.0 so clients that cached the old one download it again.
  Run `/craftbridge geyser export` and restart the server Geyser runs on.

## 0.16.0

`config.yml` is upgraded automatically (config-version 6): `display.invisible-block` is inserted
into the Linked Workbench and Combo Chest sections, and every other byte stays as it was. The
client link is unchanged, so CraftBridge Client 0.4.0 keeps working.

### New

* **Models of any shape.** The Linked Workbench and the Combo Chest now stand on an invisible
  barrier instead of a real crafting table and barrel, so a model no longer has to fill the whole
  block: nothing is left underneath to hide it or show through.
  * Players with the pack see the model. Players without it see a plain crafting table or barrel,
    drawn by the display. Right-click works as before: the crafting menu (JEI and the chest
    pulling included) and the Combo Chest's screen.
  * A barrier cannot be mined, so a left-click picks the block up at once, with the crafting
    table's (or barrel's) particles and sound. It goes through a normal block break, so
    protection plugins decide as usual. Adventure mode cannot pick it up.
  * The crafting menu closes when you walk more than 8 blocks away or the block is gone, as at a
    real crafting table.
  * A barrier does not burn and explosions do not break it. The block is lit by its own light
    rather than the light above it.
  * Tables and Combo Chests placed before 0.16 are converted as their chunks load; the startup
    log counts them. Anything a Combo Chest's barrel held is dropped at the block first.
  * `display.invisible-block: false` (per block) goes back to the real crafting table or barrel;
    switching it converts the placed blocks back. Do that before removing CraftBridge: without
    it, a barrier stays an invisible block survival players cannot break.
  * Geyser does not draw item displays, so each Bedrock player is sent a plain crafting table or
    barrel at that spot, for their client only; clicking and breaking work as for everyone. With
    `bedrock.show-displays` on (GeyserDisplayEntity) they see the display instead.

### Fixed

* **Bedrock players no longer get phantom slots** at the Linked Workbench. Those are for JEI,
  which Bedrock does not have, and Geyser showed the storage items as real ones: the crafting
  screen then offered recipes for items that were only in nearby chests (an acacia boat while
  the grid held cherry planks), and crafting gave something else.
* **A new Linked Workbench model.** A small table with a crafting grid, an axe and a pickaxe on a
  rack, and a panel with a glowing screen and buttons, made in Blockbench. It uses Minecraft's own
  textures (stripped oak, acacia, anvil, diamond block, black concrete) plus three of ours. The
  Bedrock pack kept the old cube in this release (see 0.16.1).

### Upgrading

With `resource-pack.url`, upload the new `plugins/CraftBridge/pack/craftbridge-java.zip` after
installing 0.16: the new model changes the pack, and until the upload players' clients refuse
the old one and see plain crafting tables.

## 0.15.0

`config.yml` is upgraded automatically (config-version 5). A 0.14 file gets the new
`custom-items` section and `bedrock.geyser-folder` inserted, and every other byte stays as it
was. The client link is unchanged, so CraftBridge Client 0.4.0 keeps working.

### New

* **Custom item art.** A custom item from `/recipe` can have a texture of its own, with no code.
  Drop `<id>.png` into `plugins/CraftBridge/pack/items/` and run `/craftbridge reload`. The id is
  shown on the custom item editor's Save button ("Id: ..."). The pack is rebuilt, players online
  are offered the new one, and the item shows its texture in inventories, in hands (other
  players' too), on the ground and in JEI.
  * The folder is made on first start, with a README.txt. Files are matched to the id whatever
    their case, so `Burned_Zombie_Flesh.PNG` from Windows works.
  * `<id>.png` is square, 16, 32, 64 or 128 pixels, or a vertical strip of frames with
    `<id>.png.mcmeta` to animate it. `<id>.json` is a model of your own (a Blockbench export),
    used as it is; the textures it names as `craftbridge:item/<name>` come from `<name>.png` in the
    same folder. A texture named without a namespace (Blockbench's `item/foo`) is Minecraft's, and
    the log says to write `craftbridge:item/foo`. Models and animation files must be strict JSON,
    and an animation's values are checked the way the client reads them, so a file with those
    mistakes is skipped with the reason instead of showing the missing texture.
  * Without a model of your own, a flat item is drawn on its base item's own template (a custom
    sword is held like a sword), a block item as a cube, and anything Minecraft draws in a
    special way (tinted items, a bow, a compass, a clock) as a flat picture. A custom item on a
    bow has no pull animation.
  * Every other item of that type looks exactly vanilla, with or without the pack: the base
    item's new definition falls back to Minecraft's own, copied verbatim. A file of your own in
    `pack/overrides/java/assets/minecraft/items/` wins; the log then says it must select
    `craftbridge:item/<id>` itself.
  * Players who decline the pack, and Bedrock players, see the plain base item with the same
    name, lore and recipes. Custom items built on player heads keep their skin and never get
    pack art.
  * The pack is now sent when a block uses `display.mode: model` **or** any custom item has art.
    With `resource-pack.url`, upload the new zip after every reload that changed the art. A pack
    without art is byte for byte the same as 0.14's (same SHA-1), so updating needs no upload.
  * If another resource pack (the clock pack, say) also changes the base item, only the pack
    higher in the player's list wins. Build textured custom items on an item no other pack
    changes.
  * Filled maps and light blocks cannot be a textured item's base: 26.2 and 26.3 draw them
    differently and the pack serves both.
  * When a reload leaves nothing that needs the pack (the last PNG removed while both blocks use
    `display.mode: head`), players online are told to drop it, so the art goes at once.
  * The look in game is untested.
* **Seeing what happened.** Start and reload log
  `Resource pack: N custom items have art (...), M skipped (...)` (a warning when something was
  skipped), plus one warning per problem. `/craftbridge pack` lists each textured item (base item, size,
  generated or custom model, where the item definition comes from) and each skipped item or file
  with the reason. The custom item editor shows `Pack art: found (16x16)` or `No art` with where
  to drop the file, whether the pack already has it ("Not in the pack yet: run /craftbridge
  reload"), and why the last build left it out.
* **Bedrock icons for custom items.** `/craftbridge geyser export` adds each textured item's PNG
  (the first frame of an animation) to the Bedrock pack and a Geyser mapping on its base item, so
  Bedrock players see the icon. A custom item with only a model of its own and no PNG gets no icon,
  and an icon whose path would reach 80 characters (consoles cannot load those) gets a short name.
  When items are included, the Bedrock pack's manifest version follows its content, because
  Bedrock clients never download a pack again while they have one with the same version cached.
  Untested, like the rest of the Bedrock side.
* **`bedrock.geyser-folder`.** Geyser's folder when it runs on a proxy on the same machine, in
  single quotes: `'C:\Users\server\MCServerManager\Servers\Velocity\plugins\Geyser-Velocity'`.
  `/craftbridge geyser export` copies the Bedrock pack and mappings (and the GeyserDisplayEntity
  mapping, when that extension is installed there) into it. Restart the proxy afterwards: Geyser
  only loads new packs and mappings when it starts. Blank looks for `plugins/Geyser-Spigot` as
  before.
* **The vanilla item tables.** Minecraft's own item definitions for 26.2 and 26.3 are bundled in
  the jar, made by `tools/extract_vanilla_items.py` from Mojang's client jars, and CI checks them
  against those jars on every build. A Minecraft version with no table (26.4 before a CraftBridge
  update) gets no custom item art and a warning, never a guessed fallback; a patch release such as
  26.3.1 uses its minor version's table.

### Changed

* **Every custom item carries a model tag**: `craftbridge:item/<id>` at index 0 of its
  `custom_model_data` strings, art or not, heads included. It is look only; recipes still match
  the `cb_item` tag.
* **Custom items made on 0.14 keep working.** On this Paper build recipes match custom items with
  `ExactChoice`, so a custom-item ingredient now accepts both the tagged and the untagged stack.
  Old items get the tag as players come across them: on join (inventory and ender chest), when a
  player opens a real container (the container and their own inventory, never a plugin GUI), when
  they pick one up, and on `/craftbridge reload` for everyone online. Nothing else about the stack
  changes. Side effects until everything is tagged:
  * the recipe book shows a custom-item ingredient in turn as its textured and its plain look;
  * an untagged stack does not stack with a tagged one;
  * a furnace whose output slot still holds an untagged custom item result from 0.14 cannot stack
    new results onto it, and stops until the output is taken or the furnace is opened (opening it
    tags the result).
* **Custom items built on blocks can no longer be placed.** Placed, they turn into the plain block
  and the custom item is gone. That covers anything that places a block of its own (seeds,
  string), potting a plant and putting a candle on a cake. The new `custom-items.placeable: true`
  allows it. Custom tools keep working (tilling, stripping, lighting). Heads are never placed
  either way, and the Linked Workbench and Combo Chest place-items are unaffected. Emptying a
  bucket, placing an entity and dispensers are not covered.
* **The resource pack also runs with only `features.recipes` on.** It used to need
  `features.linked-workbench`. Delivery, the hash check and the re-offer after a reload are
  unchanged.
* The default `resource-pack.prompt` mentions custom item textures. An existing config keeps its
  own prompt.
* **The config upgrade keeps your file for a setting that is last in its section.** A new setting
  with no later setting in its section to go before (like `bedrock.geyser-folder`) used to send
  the whole file through the YAML writer. It is now inserted after the section's last line, like
  every other new setting.

## 0.14.0

**Needs CraftBridge Client 0.4.0.** The client link is now protocol version 3. A 0.3.0 client
is told once to update and keeps working with phantom slots, without the storage panel.
`config.yml` is upgraded automatically (config-version 4), keeping your own values and comments.

### New

* **Custom block models (resource pack).** The Linked Workbench and Combo Chest can show their own
  block models instead of the textured heads (`<block>.display.mode: model`, the default).
  * The plugin builds `plugins/CraftBridge/pack/craftbridge-java.zip` on every start and logs its
    SHA-1. Upload it to your website and set `resource-pack.url`. The plugin always sends its
    own hash, and at startup it checks that the uploaded copy matches, warning when it is stale.
    Re-upload after any update that changes the pack.
  * A built-in web server is available instead (`resource-pack.host`, off by default, port 8765).
  * **Until a URL (or the host) is set, the blocks keep their heads**, so upgrading changes
    nothing until you upload the zip.
  * Players who decline the pack see the plain crafting table or barrel. `display.mode: head`
    brings the heads back for everyone.
  * Change the models by dropping files into `plugins/CraftBridge/pack/overrides/java/`
    (see `resourcepack/README.md`, Blockbench).
  * Bedrock: `/craftbridge geyser export` writes a `.mcpack`, a Geyser item mapping and a
    GeyserDisplayEntity mapping (and copies them into Geyser when it runs on this server).
    `bedrock.show-displays` is off by default. The Bedrock side is untested.
  * `/craftbridge pack` shows the pack's hash, URL and how many players loaded it.
* **Golem chests.** Craft a Golem Chest Marker (copper, honeycomb and a stick) and right-click a
  chest, double chest or barrel to mark it. The Linked Workbench, JEI transfers, the storage
  panel and the Combo Chest then always leave one item in every slot of a marked container, so
  copper golems keep sorting into it. Holding the marker shows sparkles on marked containers
  nearby (only to you). No chest is affected until someone marks it. `golem-chests.enabled`
  turns the feature off.
* **Middle-click sort.** Players with the client mod can middle-click a container, or their own
  inventory, to sort it. It is a per-player toggle in `/sort settings`
  (`sorting.middle-click.allowed` / `.default`) and follows `/sort`'s locks, claims and rules.
* **Choose how many to craft.** JEI transfers can ask for an exact number of crafts, or "All but
  one", which leaves one of every ingredient in storage.
* **The storage panel at the Combo Chest.** With the client mod, the panel appears beside an open
  Combo Chest and pulls from the terminal's storage. The GUI itself is unchanged.
* The client's JEI list is refreshed whenever recipes or custom items change, and it includes
  custom items that are not the result of any recipe.

### Fixed

* Grid items at a Linked Workbench were lost when the player died with it open. They now drop
  where the player died.
* A recipe, custom item or workbench entry that failed to load was erased by the next save, and a
  YAML syntax error in `recipes.yml` (or the other stores) made the next save wipe the whole file.
  Unreadable entries are now kept as written, and a file that failed to load is never saved over.
* A client transfer naming grid slots outside the 3x3 grid could delete the items it had taken.
* A Linked Workbench session could outlive a menu another plugin kept from opening.
* After `/craftbridge reload`, client-mod players had to rejoin to get their panel back. They are
  re-linked automatically now.
* Client link messages are rate-limited, and a malformed message is ignored instead of unlinking
  the player with a misleading "update" message.
* Storage pulls and sneak-punch sorting now check the lock and claim of both halves of a double
  chest.
* Editing a custom item now updates the recipes that make it without a reload.

## 0.13.3

**Item duplication fixes.** All three were found in an audit; none needed a modified client
to reach, though a modified one made them larger.

* **JEI [+] at a Linked Workbench could create items.** The phantom slots that show nearby
  storage are counted when the player last clicked; if a hopper, another player or a pull
  emptied a chest after that, the transfer still planned with the old counts. Storage then
  came up short, and only the crafting grid was trimmed: whatever the transfer had put in
  spare inventory slots or handed over as overflow reached the player anyway. Storage is now
  counted again at the moment of the transfer, in the same tick the items are taken, and any
  shortfall is taken back from overflow first, then the inventory, then the grid.
* **A JEI transfer could turn one item into another.** When a transfer used up a phantom
  slot and then put a different item into that (really empty) slot, the plugin only compared
  counts: it put phantom items that never existed back into storage and lost the other item.
  That item now goes to the player, and the phantom counts as fully used.
* **The Combo Chest could pull from a broken shulker box.** It pulled from the list of
  containers it scanned when the page was drawn; a shulker box broken since (by another
  player or a piston) dropped with its contents and could still be emptied from the menu.
  A pull now re-scans right before it takes, and no pull or deposit ever touches a container
  whose block is no longer storage.

## 0.13.2

**Updating is now drop-in-the-jar: an older `config.yml` is upgraded automatically.**
Bukkit never adds new keys to an existing config.yml, so until now every release that added a
setting left existing servers behind. The one you may have seen in the log:
`combo-chest.recipe.shape is unusable — row 1 uses 'H', which has no entry under ingredients
(found [HEH, CBC, HRH] with ingredients [])`. That came from a config.yml older than the
Combo Chest.

On startup (and on `/craftbridge reload`), a config.yml older than the jar is upgraded once:

* **Backed up first**, byte for byte, to `config.yml.bak-v<old version>`. A backup that
  already exists is never overwritten.
* **Missing settings are added** with their default values and their comments. A value you
  have set is never changed.
* **Lists get only what is new in that release, once.** For example,
  `jei.recipe-sync.types` gets `minecraft:brewing` (new in 0.13.1) when upgrading from before
  it, skipped if it is already there. A type you remove afterwards stays removed. An empty
  list, which means "all the built-ins", is left empty.
* **Incomplete recipe blocks are repaired.** `combo-chest.recipe` or `linked-workbench.recipe`
  with an empty or missing ingredient map, and a shape drawn with the stock letters, gets the
  stock ingredients. A recipe with your own letters is never merged with the stock ones.
* **One log line says what changed**, e.g.
  `Config migrated v0 → v2: added features.client-link, linked-workbench.phantom-slots,
  linked-workbench.phantom-reserve-empty-slots, combo-chest; added jei.recipe-sync.types
  [minecraft:brewing]; the old file is config.yml.bak-v0`.
* **Nothing happens once the file is current.** The new `config-version` key at the end of
  the file records that; a second boot changes nothing.

**Upgrading from 0.13 or 0.13.1 keeps your file exactly as you wrote it.** When an upgrade
only needs to add list entries and the version stamp, those lines are inserted into your text
and every other byte stays put: your layout, inline lists, quotes, and comments inside lists
(such as an entry you commented out). The edited text is parsed back and has to read exactly
like a full migration, or the full migration is used instead.

A bigger upgrade, such as a file from before the Combo Chest that needs whole sections, goes
through Paper's YAML writer. That keeps the comment above every setting and at the end of a
setting's line, but lays some things out anew, once. Inline lists like `['HEH', 'CBC', 'HRH']`
become one item per line, unneeded quotes go, and comments written *between the items of a
list* or after an inline list are dropped. New sections go at the end of their parent. Your
old layout is in the `.bak` file.

The migrator won't touch a file in these cases:

* **Not valid YAML:** it is left untouched, with an error in the log, rather than replaced.
* **Not UTF-8** (e.g. saved as Windows-1252): it is left untouched, with a warning, rather
  than having its accented characters damaged. Save it as UTF-8 and restart.
* **A newer `config-version` than the jar**, after a downgrade: it is left as it is, with a
  warning.

In the cases it does migrate:

* **A symlinked config.yml stays a link**, and the file keeps its permissions.
* **A setting deliberately left out stays out when its absence means something.**
  `linked-workbench.head-texture` missing means "show `display-item`", so it is never filled
  in with the textured head.
* **One entry can come back once.** A 0.13.1 install from which you had already removed
  `minecraft:brewing` gets it back on this one upgrade, because a file without
  `config-version` cannot say which release wrote it. The log line names it.

Only `config.yml` needs this. `recipes.yml`, `custom-items.yml`, `linked-workbenches.yml` and
`sort-players.yml` are written by the plugin, have no bundled defaults, and every change to
their layout so far has been additive with a fallback when reading. `recipes-peaceful-starter.yml`
has not changed since 0.1.0 and is only read by `/recipe import starter`.

Also fixed:

* **The "config.yml has no … section" notice never appeared.** It checked the jar's defaults
  instead of the file. It now names a section the file really lacks.
* **An empty `ingredients: {}` could be written into config.yml** by any
  `/craftbridge workbench|combochest display` tweak on an older config. Reading a missing
  ingredient map created an empty one in memory, and the tweak's save wrote it out. A missing
  map now reads as the built-in ingredients without creating anything.

## 0.13.1

* **Storage-panel pulls work on Paper 26.3.** 26.3 removed the
  `CraftItemStack.asBukkitCopy(ItemStack)` overload that a jar built against 26.2 calls. The
  first pull from the CraftBridge-Client storage panel threw `NoSuchMethodError`, and the
  client got no reply.
* **JEI's Brewing tab is filled on 26.3.** Minecraft 26.3 made brewing a recipe type and
  JEI 26.3 reads it from the server, so `minecraft:brewing` joins `jei.recipe-sync.types`. On
  26.2 it matches nothing and is skipped.
