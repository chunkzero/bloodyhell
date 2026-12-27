# Java test peer

Judges a server with Mojang's own Minecraft 26.4.1 packet codecs. It needs JDK 27 and the unpacked vanilla server in
`.cache/vanilla`; `run.sh` compiles each version of the source once, to `.cache/test-java`.

```sh
test/java/run.sh decode < packets.txt
test/java/run.sh bot 127.0.0.1:25570 Alice
test/java/run.sh status 127.0.0.1:25570
```

## decode

Input lines are `<state> <clientbound|serverbound> <hex of packet id and body>`, without frame length or compression.
States: `handshake`, `status`, `login`, `configuration`, `play`. Blank lines and `#` comments are skipped.
Each packet gives one line:

- `ok`: decoded with nothing left over, and vanilla writes the same bytes.
- `ok-reordered`: vanilla writes the same bytes in another order, as it does for tags and NBT compounds.
- `mismatch`: decoded, but vanilla writes other bytes (`sent=`, `vanilla=`). The client may still accept the packet,
  for example text components with an explicit `"type":"text"`.
- `error`: the vanilla exception, or bytes left over.

Play packets use vanilla's registries, or those in the input if it contains a configuration phase up to
`finish_configuration`. Exit code: 0 all ok, 1 any mismatch or error, 2 wrong usage.

## bot

Commands on stdin, one per line. Those that act in the world wait until the bot has spawned.

| Command | |
| --- | --- |
| `move x y z yaw pitch` | one position per tick; no physics or collision |
| `chat text`, `command text` | command without the slash |
| `suggest text` | asks the server to complete a command, like Tab |
| `check text` | whether the client's own parser takes a command, or shows it in red |
| `press button {i0:1b}` | presses a button of the open dialog, by its place, the one of Escape last. Inputs keep what they start with unless given |
| `break x y z [ticks]` | waits for the bare-hand time in survival, or so many ticks |
| `place x y z face [dx dy dz]` | uses the held item on that face of the block, at a point from 0 to 1 |
| `pick_block x y z` | asks for the item of a block |
| `hold slot` | 0 to 8 |
| `creative slot item[components] count` | container slot (hotbar is 36 to 44); count 0 clears it |
| `click slot button kind`, `drag button slot...` | in the open window, with vanilla's kinds: `pickup`, `quick_move`, `swap`, `clone`, `throw`, `pickup_all`. Vanilla's own menus guess the outcome |
| `pick slot index` | chooses an item in a bundle |
| `button n`, `rename text`, `trade n` | what windows have besides slots |
| `key action` | `swap_item_with_offhand`, `drop_item`, `drop_all_items` |
| `window`, `close` | reports or closes the open window |
| `click` | clicks the last chat line where it runs a command |
| `swing`, `sneak on\|off`, `respawn` | |
| `attack entity`, `interact entity` | an id, a player's name, or a type for the last one of it, like `pig` |
| `use [off]`, `release` | the item in the main or off hand, in the air |
| `input keys` | the keys held from now on: `forward backward left right jump sneak sprint` |
| `fly on\|off`, `vehicle x y z` | |
| `block x y z` | reports the block from the received chunks |
| `light` | lights the received blocks with vanilla's engine and reports how many places the server lit differently |
| `status` | server list ping on a second connection |
| `wait ms`, `quit` | end of input also quits |

Events on stdout, one JSON object per line with an `event` field:

| Event | Fields |
| --- | --- |
| `logged_in` | `name uuid options` |
| `joined` | `id dimension gameMode viewDistance simulationDistance maxPlayers hardcore` |
| `spawned` | `id x y z yaw pitch dimension gameMode`; the real client would now leave the loading screen |
| `respawned` | `dimension gameMode`; another `spawned` follows |
| `teleported` | `id x y z yaw pitch` |
| `chat` | `kind` (system, overlay, disguised, player) `text sender message`, and `content` with all styles for the first two |
| `player_listed`, `player_unlisted` | `uuid name`, and `gameMode listed` when listed |
| `entity_added`, `entity_moved`, `entity_removed` | `id type x y z yaw pitch`, `name` for players |
| `entity_velocity` | `id x y z`, in blocks per tick |
| `entity_data` | `id data` |
| `commands` | `usage`: every way to write the commands the server sent |
| `suggestions` | `start length texts`; the slash is at 0 |
| `dialog`, `dialog_closed` | `title inputs buttons` |
| `checked` | `line result why`; `NO_ISSUES` if the client takes it |
| `chunk`, `chunk_unloaded` | `x z` |
| `block_change` | `x y z state` |
| `block` | `x y z loaded state stateId biome skyLight blockLight blockEntity` |
| `opened`, `closed`, `content` | `id kind title`, and `size` for the content |
| `slot`, `cursor` | `item`, `before`: the server put a guess right or changed something. `slot_confirmed` if it changed nothing |
| `window_data`, `trades` | `property value`, `offers` |
| `window` | `id kind slots cursor`, the answer to `window` |
| `sent`, `block_ack` | `sequence` ties a `break` or `place` to its answer |
| `health`, `game_event`, `status`, `abilities`, `experience` | |
| `attributes` | `id values`, with vanilla's sum of the base and all modifiers |
| `effect`, `effect_removed` | `id effect`, and `amplifier ticks`, -1 for forever |
| `damaged`, `died`, `entity_event` | `id`, and `kind cause direct`, `message` or `what` |
| `passengers`, `leashed`, `equipment`, `camera`, `taken`, `cooldown` | |
| `shown` | `type data`: titles, sounds, particles, boards, teams, tab list, time, border, packs and cookies, with every field |
| `packet` | `type`, for every packet without an event of its own |
| `warning` | `message`: the real client hides this, but the server is wrong. Tests should fail on it |
| `error` | `message`: a bad command, or a failed `status` |
| `disconnected` | `reason`, and `error` when the bot rejected a packet. Always last |

Exit code: 0 after `quit`, 1 after any other disconnect.

The bot does not sign in, so it cannot join a server that checks accounts. It accepts resource packs without
downloading them.
