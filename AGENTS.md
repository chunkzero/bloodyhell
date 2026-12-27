# bloodyhell

A Minecraft server library in Blood for Java 26.4.1 and Bedrock 1.26.70 players in one world. No CLI, no vanilla rules. `docs/minestom.md` is the checklist, `docs/plan.md` the order and the scope beyond it.

## Setup

The toolchain is pinned to Blood 0.0.25: `export PATH=$HOME/.blood/toolchains/v0.0.25:$PATH`. Blood's own guide is `blood guide`, and `blood map --sig 'std.x.*'` finds what already exists.

| | |
|---|---|
| `just gen` | downloads pinned data and writes every `generated/` folder; needs Java. Run it once per checkout and after changing `tools/gen/` or a `.schema` |
| `just share PATH` | links another checkout's downloads into this one |
| `blood check`, `blood test PACKAGE` | |
| `just dev room` | runs `examples/room` and reloads it on save. `HOST=ADDRESS` lets others than this machine join |
| `test/NAME.sh` | on `test/shared.bash`: a Java and a Bedrock client play `examples/NAME`; `room` also reloads its code under them, and `views` plays `show` with two of each. 5 to 45 s each |
| `test/alone COMMAND` | runs it in a network of its own, so checkouts can test at the same time |
| `test/bench/run.py` | the same crowd of bots on bloodyhell and on Minestom; how is at its top |
| `test/java/run.sh`, `test/bedrock/run.sh` | the independent clients and packet decoders behind it |

## Layout

Blood's own repository is the model, and its [style guide](https://github.com/anomalyco/blood/blob/main/docs/style.md) decides what isn't said here. A folder with a `package.blood` is a package, and `a.b` is in `a/b/`.

| Folder | Holds |
|---|---|
| `pkg/` | what games use |
| `apps/` | programs: folder and package in kebab-case, `main` in `main.blood` |
| `examples/` | games, one for each part of the library |
| `tools/gen/` | the generator |
| `test/` | clients and tests that aren't only Blood. Blood's tests are in `*_tests.blood` beside the code |

Each package may use only what is listed. The core knows neither edition, and the editions don't know each other, so a game leaves one out by not depending on it.

| Package | Holds | May use |
|---|---|---|
| `mc` | bytes, NBT, text, positions | |
| `mc.data` | blocks, items, entity kinds and other registries | `mc` |
| `bloodyhell` | the core: worlds, entities, players, events | `mc`, `mc.data` |
| `bloodyhell.kit` | a server without sockets, for a game's tests | `mc`, `mc.data`, `bloodyhell` |
| `java.wire`, `bedrock.wire` | every packet as a type, from `*.schema` | `mc` |
| `bedrock.net` | NetherNet: signaling, ICE, DTLS, SCTP | |
| `java`, `bedrock` | the front end: connections, core updates to packets, packets to core calls | all above of its own edition |
| `bloodyhell.run` | the loop of a game for both editions and its live reload. Others write their own | all above but the kit |
| `aghast` | worlds in files, `docs/aghast.md`. The core doesn't know it | `mc`, `mc.data`, `bloodyhell` |
| `anvil` | vanilla's worlds, read and written, and Polar files, read. Used like `aghast` | `mc`, `mc.data`, `bloodyhell` |
| `web` | HTTPS requests off the tick, for games that check accounts | |

## Rules

- A turn is `front.receive`, `server.tick`, `front.flush`, `server.clear`. Rest with `bedrock.rest(server.rest())`: a plain sleep loses Bedrock datagrams. The core posts an `Update` once and players hold places in the list; a front end encodes each update once for all its players.
- Events are matched, not registered: a running game's state has to be plain data (`std.Storable`), or it can't survive a reload.
- Nothing from a client may trap, because a trap ends the server. Read with the `Option` readers, bound every count, and check indexes.
- Unsafe code only in `apps/bloodyhell-dev`. Say so in the report if that ever changes.
- Repetitive code comes from `tools/gen/` or a schema. Handwritten lines are a budget.
- Judge packets with the clients in `test/`, never with our own readers. A bot is not a real client; say which one was used.
- Never commit Mojang's or Microsoft's files or what is extracted from them. New inputs go into `tools/gen/main.blood` with a hash, and into `docs/data-licenses.md`.
- Bugs and gaps in Blood go into `docs/blood-gaps.md`.
- Tests bind to 127.0.0.1 and never to port 25565.
- A slower reload is a bug. Put a game's event code in a plain function that the `impl` calls.
