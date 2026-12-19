# CraftBridge link protocol

The wire contract between the **CraftBridge Paper plugin** and the optional
**CraftBridge-Client** mod. Both codebases keep the same copy of `link/LinkProtocol.java`
(identical but for the plugin's one `import com.dierks.craftbridge.jei.VarInts;` line) and
of `link/SnapshotTracker.java`; if they ever diverge, the version byte at the head of every
payload makes the pair refuse to talk rather than misread each other.

The current version is **3**. Every payload starts with it as a VarInt.

| Version | Plugin | Change |
|---|---|---|
| 2 | 0.13 | storage panel pulls, `storage_ack` |
| 2 | 0.14 | (compatible additions) `sort_request` and the `FLAG_SORT` hello bit: an older client ignores both |
| 3 | 0.14 | `transfer_request` carries a craft count and "All but one" |
| 3 | 0.20 | (compatible additions) `recipes`, the `FLAG_RECIPES` hello bit, and identity keys in `item_catalog` entries: an older half on either side sees none of them |

**A mismatched pair degrades, it never misreads.** A v2 mod on a v3 server: its hello fails
the server's version check, the server tells the player once in chat and in the console
("CraftBridge link protocol version 2, but this side speaks version 3; update whichever is
older."), never links them, and they keep phantom slots and the `jei:recipe_transfer` path.
A v3 mod on a v2 server: the older server says the same the other way round; the mod gets
no hello back and stays dormant, and if the server does send it anything (a relink after a
reload) the mod logs the mismatch, says it in chat, and goes dormant for the connection.

## Why the mod exists

A vanilla crafting menu has 36 player-inventory slots, and JEI decides craftability on the
*client* by scanning the slots of the open menu. A server on its own therefore cannot show
more than 36 item types — that is the phantom-slot ceiling, and it is not a bug to be fixed
server-side. AE2 hit the same wall and solved it the same way: a client-side JEI plugin that
checks its own network alongside the inventory.

## Channels

| Channel | Direction | Purpose |
|---|---|---|
| `craftbridge:hello` | C→S, then S→C | Announce the mod; the reply switches it on and carries flags (below). The server may send it again at any time to update the flags |
| `craftbridge:storage` | S→C | Full snapshot or delta of everything in range, with a sequence number |
| `craftbridge:resync` | C→S | "I fell behind at sequence N, send me everything" |
| `craftbridge:storage_ack` | C→S | "I have snapshot N and I am (not) drawing it": only this turns the phantom slots off |
| `craftbridge:pull_request` | C→S | The player clicked an item in the storage panel: which item, which click |
| `craftbridge:transfer_request` | C→S | The player clicked `[+]`: this recipe, max-transfer, complete-sets, how many crafts, "All but one" |
| `craftbridge:sort_request` | C→S | The player middle-clicked in a container screen: which menu id, which half |
| `craftbridge:transfer_result` | S→C | Success, or the reason, for a transfer, a pull or a sort |
| `craftbridge:session_end` | S→C | Drop the cached snapshot (close, teleport, death, out of range) |
| `craftbridge:item_catalog` | S→C | Custom items, so JEI can give them their own tiles, and how each is told apart |
| `craftbridge:recipes` | S→C | The server's non-vanilla recipes with the exact stacks every slot takes, in parts (0.20; mod 0.5.0) |

### Hello flags

| Bit | Name | Meaning |
|---|---|---|
| 1 | `FLAG_PHANTOM_SLOTS_OFF` | the server has turned phantom slots off for this player (not set today: the `storage_ack` handshake decides) |
| 2 | `FLAG_SORT` | a middle-click will sort for this player: sorting on, `sorting.middle-click.allowed`, `craftbridge.sort`, and their own toggle. Without it the mod leaves middle-click alone |
| 4 | `FLAG_RECIPES` | the server sends `recipes` to clients that listen on that channel. A client that does not see it drops the recipes it stored for this server |

A client ignores bits it does not know, so a new flag never needs a version bump; the
server re-sends `hello` whenever a flag changes (a `/sort settings` toggle, a reload).

### `transfer_request` (v3)

`varint version, varint requestId, varint basedOnSequence, bool maxTransfer,
bool requireCompleteSets, varint craftCount, bool leaveOne, bool hasRecipeId`, then either
`string recipeId` or `varint slotCount` and per slot `varint gridIndex, varint choiceCount,
bytes choice...`.

* `craftCount` 0 is JEI's own behaviour (one set, or as many as possible with
  `maxTransfer`). Anything above 0 fills the grid for at most that many crafts, bounded by
  what the player carries plus what is in range, and by each ingredient's stack size.
* `leaveOne` ("All but one") makes every container the request reads keep at least one of
  each slot it takes from — the rule a golem chest always follows. The player's own
  inventory is spent as usual.

### `sort_request`

`varint version, varint requestId, varint containerId, string target` where `target` is
`CONTAINER` (the open container's slots) or `PLAYER` (the player's own rows). The server
refuses a `containerId` that is not the menu open right now, then applies `/sort`'s rules;
the answer is a `transfer_result` with the same `requestId`, whose message (possibly empty)
the mod shows in chat.

### `item_catalog`

`varint version, varint count`, then per entry `bytes item, string displayName, varint keyCount,
string key...`. The layout is unchanged since the catalog was added; what 0.20 defines is the
keys, which say how stacks like the entry are told apart (`link.ItemIdentity`, the same file in
both codebases):

| Key | Meaning |
|---|---|
| `pdc:<namespace:key>` | a plugin named this persistent-data key (`CraftBridgeJei.registerIdentity`). Any stack carrying it is told apart by its value alone |
| `data` | unnamed stacks of this entry's item are told apart by their `minecraft:custom_data` alone, not by every component (so not by `minecraft:item_model`) |

No keys (all a server before 0.20 sends) means the rule every mod version has: the custom name,
or else the whole component patch. A reader skips keys it does not know. The server only writes
`data` for an item when no two catalog entries of that item share their custom data and differ
in more than their model.

### `recipes`

`varint version, varint revision, varint part, varint parts, varint stackCount, bytes stack...,
varint recipeCount`, then per recipe `string id, string kind, varint width, varint height,
varint slotCount`, per slot `varint choiceCount, varint stackIndex...`, then `varint
resultIndex, varint cookTime, varint experienceTimes1000`.

* A set is split into `parts` payloads that share a `revision`; each part has its own stack
  table and stands on its own. The client swaps the set in when the last part arrives; an empty
  set is one part with no recipes.
* `kind` is `shaped`, `shapeless`, `smelting`, `smoking`, `blasting` or `campfire`. Every kind
  has the same layout, so a reader steps over one it does not know. Shaped: `width * height`
  slots row by row, an empty slot for an empty cell. Cooking: one slot.
* Stacks are item blobs (below), each once per part; slots and the result (count included)
  refer to them by index.
* A reader refuses a payload whose counts cannot be honest (more than 16 parts, 8192 stacks,
  4096 recipes, 9 slots or 64 stacks in a slot) and skips a single entry that is wrong in
  itself (`RecipeDisplay.problem`: an index outside the table, an unknown kind, a shape that
  does not add up).
* The server sends at most 2048 recipes in parts of about 256 KiB, 8 at most, and only to a
  client that registered the channel. Nothing asks for it: it follows the hello.

If no `hello` reply arrives, the mod does nothing at all — a vanilla server, or a server
without CraftBridge, is simply a server where JEI behaves normally.

## Trust

The client says **which recipe it wants** and nothing else. It never says what it has, how
much, or which slots to move. The server validates that the player has a live linked session
in range, that the items are still in the containers, and does the moving itself. A
`transfer_request` carries the storage sequence its craftability check was based on, so a
request made against a stale view is refused with a reason rather than acted on.

## Sizing: snapshot once, then deltas

A real base has hundreds to low thousands of distinct types in range of one workbench, and
the view is resent after every transfer and craft — so the full snapshot goes out once, on
open, and everything after it is a delta of just what changed. A count of zero in a delta
means the type is gone. Every message carries a sequence number one higher than the last;
the client applies deltas strictly in order and asks for a full snapshot the moment it sees
a gap, rather than letting a silently-wrong view offer crafts the server will refuse.

Measured with `LinkProtocol.estimatedBytes` (framing plus the item blobs, which dominate):

| Types in range | 8-byte stacks | 24-byte stacks | 64-byte stacks |
|---|---|---|---|
| 200 | 2.0 KiB | 5.2 KiB | 13.0 KiB |
| 500 | 5.3 KiB | 13.1 KiB | 32.6 KiB |
| 1000 | 10.6 KiB | 26.2 KiB | 65.3 KiB |
| 2000 | 21.4 KiB | 52.6 KiB | 130.7 KiB |

A typical delta — a dozen types changed by a craft — is **316 bytes**.

So **no compression is needed**: even a 2000-type base with fat component-carrying stacks is
131 KiB, an eighth of the 1 MiB custom-payload ceiling, and it is sent once per session
rather than per craft. If a base ever did approach the ceiling the fix is to page the initial
snapshot across several messages, not to compress — the steady state is already sub-kilobyte.

## Item stacks on the wire

Item stacks are opaque length-prefixed blobs, written by the game's own item codec on
whichever side is encoding. That keeps `LinkProtocol` free of both Bukkit and Minecraft
types, so it is pure framing that can be unit tested and shared verbatim between a Paper
plugin and a Minecraft mod.
