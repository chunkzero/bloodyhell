# bloodyhell

A Minecraft server library in [Blood](https://github.com/anomalyco/blood), for Java and Bedrock players in the same world. You bring the game; it brings no vanilla rules.

[docs/minestom.md](docs/minestom.md) lists everything Minestom has, which is what this library aims to match.

## State

Both editions can join, see each other move, chat, and build, in offline mode: nobody's account is checked yet. This was tested with protocol-level clients, not with the real games.

Bedrock connections use Blood's own TLS and crypto packages, which nobody has audited.

`just gen` once, then `just dev room` starts [an example](examples/room/room.blood) on ports 25570 (Java) and 25571 (Bedrock).
