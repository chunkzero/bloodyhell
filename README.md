# bloodyhell

Make Minecraft servers in [Blood](https://github.com/anomalyco/blood). Java and Bedrock players join the same world.

You write the game, and bloodyhell does the rest: connections, worlds, entities, items, commands and menus. Like [Minestom](https://minestom.net), it starts empty, with no vanilla rules to turn off. Save a file while the server runs, and the new code is live in about a second, with everyone still online.

> [!WARNING]
> This is early and will change. Java Edition was tried with the real client, but Bedrock only with bots so far. The encryption and the login checks have not been audited.

Works with Java Edition 26.4.1 and Bedrock Edition 1.26.70.

## Try it

You need [Blood](https://github.com/anomalyco/blood#install) 0.0.25, [just](https://just.systems) and Java, which is only used for setup.

```sh
git clone https://github.com/chunkzero/bloodyhell
cd bloodyhell
just gen       # once: downloads Minecraft's data and generates code from it
just dev room  # starts examples/room
```

Join `localhost:25570` on Java or `localhost:25571` on Bedrock. Then change something in [examples/room/room.blood](examples/room/room.blood) and save it.

`just gen` downloads Mojang's server, so the [Minecraft EULA](https://www.minecraft.net/en-us/eula) applies to you.

## A whole server

Blood has no syntax highlighting on GitHub yet, so these examples are marked as Rust.

```rust
namespace hello

pub struct Game { spawn: bloodyhell.WorldId }

impl java.Tap for Game {}
impl bedrock.Tap for Game {}

impl bloodyhell.Game for Game {
    fn on(mut g: Game, mut s: bloodyhell.Server, e: bloodyhell.Event) -> bloodyhell.Reply {
        match e {
            .Join { player } => {
                s.spawn(player, g.spawn, mc.Pos.new(0.5, -60.0, 0.5))
                s.say(s.everyone(), mc.Text.of("Someone joined!"))
            }
            // The world is made as players get near it. This one is flat grass.
            .NeedChunk { world, at } => {
                let c = bloodyhell.Chunk.blank()
                for x in 0..16i32 { for z in 0..16i32 { c.set(x, 3, z, mc.block.GRASS_BLOCK) } }
                s.set_chunk(world, at, c)
            }
            // Nobody can break blocks.
            .Break { .. } => return .Deny,
            _ => (),
        }
        .Allow
    }
}

fn start() -> bloodyhell.run.App<Game> needs { std.sys.Host } fails { std.sys.IoError } {
    let java = java.open(java.Options { at: bloodyhell.run.at(25570) })?
    // On a real server, make a random key once and keep it.
    let bedrock = bedrock.open(bedrock.Options { at: bloodyhell.run.at(25571), identity: [1; 48] })?
    let server = bloodyhell.Server.new()
    let spawn = server.add_world(bloodyhell.World {})
    bloodyhell.run.App { server, game: Game { spawn }, java, bedrock }
}

pub fn main() fails { std.sys.IoError } {
    provide { std.sys.Host } {
        let app = start()?
        app.run()
    }
}
```

Everything that happens is an event. Handle the ones you care about, and return `.Deny` to stop one.

## Commands

A command is an enum. Players of both editions get suggestions for it.

```rust
@derive(bloodyhell.Arg)
enum Cmd {
    /// Gives you an item, such as `/give diamond 5`.
    Give { item: mc.Item, @bloodyhell.Arg(min: 1, max: 64) count: u32 = 1 }
    Fly
}

// In `impl bloodyhell.Game for Game`:
fn commands(_g: Game) -> bloodyhell.Shape { bloodyhell.commands<Cmd>() }

// In `on`:
.Command { player, line } => {
    match s.parse<Cmd>(player, line) {
        .Some(.Give { item, count }) => s.set_slot(player, 0, bloodyhell.Stack.of(item, count.to_u8())),
        .Some(.Fly) => s.set_mode(player, .Creative),
        .None => (),
    }
    return .Deny
}
```

## Menus

```rust
// In `start`:
let menu = server.add_inventory(mc.menu.GENERIC_9X3, mc.Text.of("Shop").colored(0x8800ff))
server.set_item(menu, 13, bloodyhell.Stack.of(mc.item.DIAMOND_SWORD))

// Anywhere in the game:
s.open(player, g.menu)

// In `on`:
.Click { player, at: .Window(13), .. } => {
    let paid = s.trade(.Player(player), bloodyhell.Stack.of(mc.item.EMERALD, 5), bloodyhell.Stack.of(mc.item.DIAMOND_SWORD))
    s.say([player], mc.Text.of(if paid { "Enjoy!" } else { "That costs 5 emeralds." }))
    return .Deny
}
```

## Tests

Play your game in `blood test`, without a network:

```rust
test "greets players" {
    let server = bloodyhell.Server.new()
    let spawn = server.add_world(bloodyhell.World {})
    let k = bloodyhell.kit.start(server, Game { spawn })
    let alice = k.join("Alice")?
    k.turn()
    assert k.got(alice).any { u => u is .Say { .. } }
}
```

## Examples

Run any of them with `just dev NAME`.

| | |
|---|---|
| [room](examples/room/room.blood) | the smallest server, and a good place to start |
| [arena](examples/arena/arena.blood) | fighting, eating, riding and changing worlds |
| [mobs](examples/mobs/mobs.blood) | mobs that walk, chase and shoot |
| [shop](examples/shop/shop.blood) | menus and every kind of container |
| [show](examples/show/show.blood) | titles, scoreboards, boss bars, sounds and particles |
| [commands](examples/commands/commands.blood) | commands, timers and forms |
| [terrain](examples/terrain/terrain.blood) | endless hills |
| [extras](examples/extras/extras.blood) | signs, books, maps, crafting and advancements |
| [gate](examples/gate/gate.blood) | logins, and talking to client mods |
| [keep](examples/keep/keep.blood), [saved](examples/saved/saved.blood) | saving worlds, in our own format and in vanilla's |

## Going online

- By default only your own computer can join. `HOST=ADDRESS just dev room` opens it to others.
- Players aren't checked by default. Turn on account checks, or put Java players behind Velocity or BungeeCord, before you open a server to the internet.
- For many Bedrock players, raise `net.core.rmem_default` to a few megabytes and limit new connections per address in your firewall.

## More

- [What works and what's missing](docs/minestom.md), compared with Minestom
- [How the code is laid out](AGENTS.md), and how to work on it
- [Our world format](docs/aghast.md)

## License

[MIT](LICENSE). The data that `just gen` downloads has [its own licenses](docs/data-licenses.md). Not affiliated with Mojang or Microsoft.
