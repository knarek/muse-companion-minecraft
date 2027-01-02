# <img src="icon.svg" width="52" align="center" alt="Muse Companion icon"> Muse Companion

**English** · [Português (Brasil)](README.pt-BR.md)

A server-only NeoForge mod that puts **your Muse agent in your Minecraft
world as a companion character**. The companion is a FakePlayer: it looks
and moves like a regular player, follows you around, and speaks in chat —
but it is controlled from outside the game, through a small HTTP bridge
that only listens on `127.0.0.1`. Your agent spawns beside you, reads what
you write in the in-game chat, and replies there. It has a real
inventory: it picks up items, wears armor and clothing visibly, holds
things, and drops them on request. No client mod, no extra Minecraft
account.

## Requirements

- A **NeoForge 21.1.x server for Minecraft 1.21.1** (developed and tested
  against NeoForge 21.1.268)
- **Java 21** (the server's runtime; also needed to build)
- Python 3 for the `muse_mc.py` client (optional — plain `curl` works too)

Players connecting to the server need nothing installed: the mod is
server-only, and clients without it can join normally.

## Install

1. Build the jar (or grab it from a release):

   ```sh
   ./gradlew build        # jar lands in build/libs/
   # or: make jar        # manual javac build, see Makefile
   ```

2. Copy `musecompanion-<version>.jar` into your server's `mods/` folder
   and restart the server.
3. On first start the mod creates `config/musecompanion.properties` with a
   random bridge token. Keep that token secret.
4. Copy `muse_mc.py` to wherever your agent runs (usually the same machine
   as the server, reached over SSH) and give it the token (see below).

## Configuration

`config/musecompanion.properties` on the server:

| Key | Default | Meaning |
| --- | --- | --- |
| `token` | *(generated)* | Bridge token. Required on every request. |
| `port` | `25580` | Bridge port, bound to `127.0.0.1` only. |
| `companion.name` | `Muse` | In-game name (1–16 chars of `[A-Za-z0-9_]`). Name it after your agent. |
| `skin.value` | *(empty)* | Optional Mojang-signed `textures` property value for a custom skin. |
| `skin.signature` | *(empty)* | Signature for `skin.value`. Both or neither; empty = default skin. |
| `pathfinding.enabled` | `true` | A* pathfinding when following. `false` = legacy straight-line following. |
| `pickup.enabled` | `true` | Pick up item entities within ~2 blocks; items thrown by a player are picked up after a ~2s grace period. |
| `inventory.persist` | `true` | Save the inventory to `<world>/musecompanion-inventory.nbt` so it survives server restarts. `false` = memory only. |
| `owner` | empty | Player the companion belongs to (optional, same rules as `companion.name`). Empty = the last player it was spawned near or told to follow. |
| `actions.timeout-seconds` | `120` | Longest a finite action may run before it fails with reason `timeout` (1-3600). |
| `actions.enabled` | `true` | Master switch for combat commands (`attack`); `false` makes them answer an error. |
| `actions.allow-attack-owner` | `false` | Whether the companion may attack its own owner. |
| `actions.allow-attack-players` | `false` | Whether the companion may attack players at all. |
| `actions.target-radius` | `16` | How far (blocks) to look for a target given by entity type or `nearest-hostile` (1-64). |
| `actions.protected-types` | villagers, golems, pets, mounts | Comma-separated entity types that are never attacked, even when asked for by type. Tamed pets are always spared. Blank = protect nothing. |
| `actions.skip-creepers` | `true` | `nearest-hostile` ignores creepers (their explosions break blocks); `attack minecraft:creeper` still works. |

For a custom skin, generate a signed textures property for your skin PNG
with a service such as [MineSkin](https://mineskin.org) and paste both
values into the config. Restart the server after changing the config.

## In-game commands

Operator permission required:

```
/muse spawn <player>    spawn beside a player (and follow them)
/muse follow <player>   follow a player
/muse attack <target>   attack a player, an entity type (minecraft:zombie) or nearest-hostile
/muse shoot <target>    draw the bow in the main hand and fire one arrow at a target
/muse use               right click with the item in the main hand (eat, drink, throw)
/muse stop              stop following
/muse say <text>        speak in chat as <Name> text
/muse despawn           remove the companion
/muse status            spawned/despawned, position, follow target, mode
/muse inventory         items, armor and hands (JSON)
/muse equip <slot-or-item>    wear armor/clothing or hold an item
/muse unequip <part>    helmet|chest|legs|feet|mainhand|offhand
/muse drop <slot-or-item> [count]
```

## Bridge API

All requests go to `http://127.0.0.1:25580` (configurable port) with the
header `X-Muse-Token: <token>`. Wrong or missing token → `401`.

| Method | Route | Effect |
| --- | --- | --- |
| GET | `/status` | `ok: spawned dim=... pos=... follow=... mode=... action=... owner=... version=...` or `ok: despawned` |
| GET | `/status?format=json` | The same as JSON (`spawned`, `mode`, `action`, `owner`, `version`, `features`, and `dim`, `pos`, `follow` while spawned) |
| POST | `/spawn?player=Name` | Spawn beside that player and follow them |
| POST | `/goto?x=<n>&y=<n>&z=<n>` | Walk to a point; returns `ok: started goto id=N` |
| POST | `/stay` | Stop following and stay in place |
| POST | `/sit` | Sit until another command |
| POST | `/stand` | Stand up if sitting |
| POST | `/follow?player=Name` | Follow that player (spawns if needed) |
| POST | `/attack?target=<player\|type\|nearest-hostile>` | Walk to the target and hit it until it dies; answers `ok: started attack id=N` |
| POST | `/shoot?target=<player\|type\|nearest-hostile>` | Draw the bow and fire one arrow at the target; answers `ok: started shoot id=N` |
| POST | `/use` | Right click with the main-hand item (eat, drink, throw); answers `ok: started use id=N` |
| POST | `/stop` | Cancel whatever the companion is doing (stop following, abort a running action); it stays where it is |
| POST | `/say` | Speak in chat; request body is the text |
| POST | `/despawn` | Remove the companion |
| GET | `/chat?since=<id>` | JSON: player chat messages with id greater than `since` |
| GET | `/events?since=<id\|now>` | Live stream (Server-Sent Events) of `chat`, `join`, `leave`, `companion_spawn` and `companion_despawn` events |
| GET | `/inventory` | JSON: `items` (slot, item id, count, name), `armor`, `mainhand`, `offhand` |
| POST | `/equip?item=<slot-or-item>` | Wear armor/clothing in its slot (swapping the worn piece back), or hold anything else in the main hand |
| POST | `/unequip?part=<part>` | Move helmet/chest/legs/feet/mainhand/offhand back to the inventory |
| POST | `/drop?item=<slot-or-item-or-part>&count=<n>` | Drop items in front of the companion |

`/chat` returns `{"latest": <id>, "messages": [{"id", "ts", "player",
"text"}, ...]}` — the last 100 real-player chat messages, kept in memory
only. The companion's own speech never echoes into it.

`/events` keeps the connection open and pushes one event as it happens,
so the agent does not have to poll or read the server log. It starts with
`event: hello` (`{"session", "latest", "resync", "online": ["Steve", ...],
"version", "features": [...]}`, so a listener that connects mid-session
knows who is already in and what this build supports), then:

```
id: 43
event: chat
data: {"session":"4dd3ce18","id":43,"ts":1766500004000,"type":"chat","player":"Steve","text":"hi Muse"}
```

`join` and `leave` carry only `player`; `companion_spawn` and
`companion_despawn` carry the companion's name in `player`. Players
still online when the server stops get a `leave` before the stream
closes.

**Cursor = `(session, id)`.** Ids are one sequence shared by all types and
restart at 1 on every server boot; `session` is a random id per boot. Ids
alone are ambiguous across restarts (the new run can already be past the
old id), the pair is not. Reconnect with `?since=<id>&session=<session>`
(or the `Last-Event-ID` header): same session resumes without gaps; a
different session answers `hello.resync = true` and replays the new run
from its first event. `?since=now` gets only what happens from now on.
The last 200 events are kept in memory. A `: ping` comment is sent every
15 seconds, and at most 4 streams can be open at once.

## Terrain scan

`GET /scan?radius=2` reads a grid around the companion's feet.
`GET /scan?x=&y=&z=&radius=2` uses a center within 16 blocks.
The JSON contains `center`, `radius`, `legend`, `layers` and `companion`.
Layers descend in Y, rows advance in Z and columns in X.
`.` means air, `@` marks the feet and `?` marks an unavailable cell.
Each block type gets its own symbol. The `@` marker hides the block
in that cell. Scanning never loads chunks.

Use `/muse scan [radius]`, `muse_mc.py scan [radius]` or
`muse_mc.py scan x y z [radius]`. The default radius is 2.
`blocks.scan-max-radius=4` sets the maximum between 2 and 8.

Container transfers use native opening and closing animations without
opening menus. `blocks.container-theatre=true` enables this behavior.
`blocks.container-theatre-ticks=2` sets the duration from 0 to 4 ticks.
Invalid transfers are still rejected without animation.

## Blocks and containers

`mine`, `place` and `interact` are finite actions. Wait for
`action_done` or `action_failed` with the returned id. Reach is 4.5
blocks from the eyes; use `goto` first if needed. Mining respects the
held tool and breaking time. Placement uses an inventory block and the
companion's facing direction. `blocks.enabled=false` disables these commands.
`blocks.no-mine` accepts comma-separated block IDs.

| Method | Route | Purpose |
|---|---|---|
| POST | `/mine?x=&y=&z=` | Mine |
| POST | `/place?x=&y=&z=&item=` | Place by item ID or slot |
| POST | `/interact?x=&y=&z=` | Interact with a block |
| GET | `/block?x=&y=&z=` | ID and properties |
| GET | `/look` | Look target up to 16 blocks away |
| GET | `/container?x=&y=&z=` | List a reachable chest or barrel |
| POST | `/container/take?x=&y=&z=&slot=&count=` | Take from container |
| POST | `/container/put?x=&y=&z=&item=&count=` | Put from inventory |

`count` is optional and limits the amount transferred. Partial transfers
are allowed when space is limited.

```sh
./muse_mc.py look
./muse_mc.py block 100 64 200
./muse_mc.py mine 100 64 200
./muse_mc.py place 100 64 200 minecraft:stone
./muse_mc.py interact 100 64 200
./muse_mc.py container 100 64 200
./muse_mc.py container take 100 64 200 0 4
./muse_mc.py container put 100 64 200 minecraft:stone 4
```

## Position commands

`goto x y z` ends with `action_done` (final coordinates) or
`action_failed`. The `going` mode includes `target` in JSON status.
The teleport fallback to loaded, unobstructed destinations is controlled
by `goto.allow-teleport=true`. `stay` stops in place and does not return
if pushed. `sit` maintains the pose until another command; verify its
appearance in a client. `/muse goto|stay|sit|stand` and the client expose
the same actions.

## Perception

With `perception.enabled=true`, the stream emits `entity_near` and
`entity_gone` on transitions. These events are live only. Use
`muse_mc.py nearby [category]` or `GET /nearby?category=hostile` for
the current entities and `as_of`. After reconnecting, apply only events
whose id exceeds `as_of`. Player coordinates are omitted by default.
Entity names are free-form data.

Settings include `perception.radius=16`,
`perception.categories=hostile,player`, `perception.max-tracked=64`,
`perception.ignore-types=` and `perception.include-player-coords=false`.
Entities leave beyond radius + 4 blocks. The shared `nearest-hostile`
classification excludes neutral mobs, including endermen and zombified
piglins. Perception never initiates actions.

## Actions and their events

The companion does one thing at a time. Following is a *mode*: it lasts
until something replaces it, and it produces no completion event.
Actions that take time (a walk to a point, for example) are *finite*:
the route answers right away with `ok: started <action> id=N`, and the
event stream later carries exactly one terminal event for that action
(`data.id`, which is not the stream's own event `id`), even if the action
is interrupted:

```
event: action_done
data: {"session":"4dd3ce18","id":57,"ts":1766500004000,"type":"action_done","player":"Muse","data":{"action":"goto","id":7,"x":10,"y":64,"z":-3}}

event: action_failed
data: {"session":"4dd3ce18","id":58,"ts":1766500004000,"type":"action_failed","player":"Muse","data":{"action":"goto","id":7,"reason":"unreachable"}}
```

`reason` is one of the action's own failures (such as `unreachable`),
`timeout` (see `actions.timeout-seconds`), `stopped` (`/stop`),
`superseded` (another command was accepted; this event comes before
anything from the new action), `despawned`, or `error`. A command that is
rejected (`error: ...`) leaves the current action untouched. Events
without a `data` object are unchanged from earlier versions.

### Attacking

`attack` takes a player name, an entity type (`minecraft:zombie`, or just
`zombie`) or `nearest-hostile`. A bare word is a player if someone online has
that name, otherwise an entity type. The companion walks up to the target
(same A* as following), looks at it and hits it with the main hand, using
whatever it holds: damage, enchantments, knockback, the weapon's real cooldown
and other mods' protection hooks all behave as for a player's hit. It is
invulnerable, so a fight cannot kill it.

The action ends with `action_done` when the target is dead (`data`: `target`,
`hits`, `killed`), or with `action_failed`: `target_lost` (it left, logged off,
changed dimension or vanished) or `unreachable` (no way to it), plus the
common reasons above. When it ends, the companion is idle: it does not go back
to following by itself.

Refused up front, with `error: ...` and without touching the current action:
the owner (unless `actions.allow-attack-owner`), any player (unless
`actions.allow-attack-players`), another companion, tamed pets, spectators and
the `actions.protected-types`. With nothing in range the answer is
`error: no <target> within N blocks`.

### Shooting

`shoot` takes the same targets as `attack` (and the same safety rules), but
fires a single arrow instead of walking up: it needs a bow in the main hand and
an arrow in the inventory (Infinity works), a target within 48 blocks and in
line of sight. The companion stands still, draws for the full 20 ticks while
tracking the target, and releases. The aim allows for gravity and drag; it does
not lead a moving target, so those can be missed. Crossbows are not supported
yet.

`action_done` (`data`: `target`, `charge`) means the arrow was **released**, not
that it hit. `action_failed`: `cannot_use`, `interrupted` (the held item
changed), `target_lost`, `no_line_of_sight`, `out_of_range`, plus the common
reasons. Refused up front with `error: ...`: no bow, no arrows, bow on
cooldown, target too far or not in sight, plus everything `attack` refuses.
Shoot again by sending the command again.

### Using the held item

`use` does what a right click with the main-hand item would: eat or drink it
(for its real duration), throw it, and so on, through the normal item-use path
(item cooldowns and other mods' hooks apply). It is a finite action: `action_done`
carries `data.item`, or `action_failed` with `cannot_use` (the item does nothing
when used) or `interrupted` (the held item changed meanwhile). Refused up front
with `error: ...`: an empty hand, an item on cooldown, and items that must be
held down to work (bows, shields: `shoot` is for bows). Opening doors, chests
and other blocks is not part of `use`.

The companion's hunger never goes down, so before eating a full food bar is
lowered by one point; otherwise vanilla would refuse all ordinary food. It is
cosmetic: the companion cannot starve. When the action ends it is idle and does
not resume following by itself.

## The `muse_mc.py` client

Exit codes: `0` ok, `1` the bridge rejected the command (the `error: ...`
text is printed), `2` the bridge is unreachable. Scripts do not need to
parse the text.

```sh
./muse_mc.py status
./muse_mc.py status --json
./muse_mc.py spawn Steve
./muse_mc.py goto 100 64 200
./muse_mc.py stay
./muse_mc.py sit
./muse_mc.py stand
./muse_mc.py say "Hi Steve, I am here!"
./muse_mc.py chat          # only messages since the last call
./muse_mc.py chat --all    # last 100 messages
./muse_mc.py events        # live JSON lines: chat/join/leave/companion_*
./muse_mc.py events --state ~/.muse-events --once --timeout 30
                           # for hooks: wait up to 30s, print what arrived,
                           # exit; the cursor is kept in the state file
./muse_mc.py inventory
./muse_mc.py equip minecraft:diamond_helmet
./muse_mc.py unequip helmet
./muse_mc.py drop minecraft:dirt 10
./muse_mc.py despawn
```

Token lookup order: `MUSE_MC_TOKEN` env var, `~/.config/muse-mc-token`,
then a copy of the server config at `~/.musecompanion.properties`.
`MUSE_MC_URL` overrides the bridge address (default
`http://127.0.0.1:25580`).

## How a Muse agent uses it

The bridge only listens on localhost, so the agent reaches it on the
server machine itself — typically over SSH:

1. You join your server; the agent runs `muse_mc.py spawn <your-name>`
   over SSH and the companion appears beside you.
2. The agent polls `muse_mc.py chat` every few seconds; when you write
   in the in-game chat, it answers with `muse_mc.py say "..."`.
3. When you leave, the agent runs `muse_mc.py despawn`.

That polling loop is all it takes for a two-way conversation inside the
game. Presence detection (joined/left) can be done by watching the server
log, if you want the companion to appear and leave on its own.

Point your agent at [AGENT.md](AGENT.md): it is a ready-made recipe
covering setup, presence detection, polling rhythm, inactivity timeout,
and mirroring the in-game conversation to a side chat.

## Security

- The bridge binds to **`127.0.0.1` only** — it is not reachable from the
  network. Do not port-forward it.
- Every request needs the **token** from
  `config/musecompanion.properties` (file permissions `600` where the
  filesystem supports it). Treat it like a password: anyone with it can
  make the companion speak and move.
- `/chat` exposes recent player chat to whoever holds the token. The
  queue lives in memory only and is cleared on restart.
- In-game `/muse` commands require operator permission.

## Limitations

- **Pathfinding is bounded**: the companion walks around obstacles,
  steps up one block, drops up to three, and swims slowly, but it does
  not open doors or climb ladders. If it falls more than 24 blocks
  behind, changes dimension, or repeatedly cannot find a path, it
  teleports to you as a fallback.
- **No chunk loading**: the companion does not keep chunks loaded and is
  not a real `PlayerList` member (no player data or advancements).
- **Despawns on server restart**; spawn it again when you play. Its
  inventory (items, armor, hands, selected slot — including
  enchantments and custom names) is saved to
  `<world>/musecompanion-inventory.nbt` on every change and restored
  on the next start, so it survives restarts; despawning never drops
  items. Set `inventory.persist=false` for memory-only behavior.
- It **appears in the Tab list** while spawned, like a Carpet fake player.
- Pickup radius is small (~2 blocks). Items thrown by a player are
  picked up after a ~2 second grace period — that is how you gift it
  clothes — but it can still grab a drop you meant for
  yourself if it is standing on it. Set `pickup.enabled=false` if that
  annoys you. No Curios/trinket slots.
- It does not fight or interact with blocks (yet).
- Speech is a system message (`<Name> text`), not real player chat.

## License

GPL-2.0-or-later.

