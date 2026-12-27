# bloodyhell

A Minecraft server library in [Blood](https://github.com/anomalyco/blood), for Java and Bedrock players in the same world. You bring the game; it brings no vanilla rules.

[docs/minestom.md](docs/minestom.md) lists everything Minestom has, which is what this library aims to match.

## State

Most of the checklist works, for players of both editions in one world: worlds, entities, physics, pathfinding, items and inventories, commands, forms, scoreboards, resource packs, saving and more. The checklist says for each feature what Bedrock can't show. The games in [examples](examples) each show a part of it.

A game chooses how players log in: unchecked, with their Mojang or Microsoft account, or for Java through Velocity, BungeeCord or a PROXY protocol. The example games have been joined with the real Java client, without accounts. Everything else was tested with protocol-level clients and stand-ins for the account services: no real Bedrock client and no real account has been used yet.

Encryption and account checks, for both editions, use Blood's own TLS and crypto packages and a small AES of ours for Java, which isn't constant-time. Nobody has audited any of it.

`just gen` once, then `just dev room` starts [an example](examples/room/room.blood) on ports 25570 (Java) and 25571 (Bedrock).

## Running a public Bedrock server

- Raise `net.core.rmem_default` (a few megabytes), or the system drops datagrams when many players send at once. Blood can't set it for one socket.
- Limit new connections per address to the TCP port in the firewall. Blood can't tell who connects, so all addresses share the limit of new players per second, and one machine could use it up.

## License

[MIT](LICENSE). What the generator downloads has [licenses of its own](docs/data-licenses.md).
