# Plan

[minestom.md](minestom.md) is the checklist. This page holds what it doesn't: the order of work, and scope that was added later.

The bar is to manage at least what Minestom's core manages, with abstractions that fit Blood: events to `match` on, plain data and functions. It is not a port of Minestom's API.

1. **First milestone.** One flat room where a Java 26.4.1 and a Bedrock 1.26.70 player see each other move, chat, place and break blocks, and a code change reaches the running room.
2. **Stage 1, 2 and 3** of the checklist.
3. **A world format of its own**, in stage 2, as an optional module. It is `save/`, described in [world-format.md](world-format.md); the name is still open.

The first and the third are done, and the second for the most part.

## Bedrock transport

Bedrock 1.26.60 and later join servers over NetherNet: signaling over HTTP, then WebRTC data channels over UDP. [Aternos](https://support.aternos.org/hc/en-us/articles/39155890785053-NetherNet-protocol-Minecraft-Bedrock-Edition) reports that RakNet no longer works at all, the [wiki](https://minecraft.wiki/w/NetherNet) calls it deprecated, and dragonfly listens on NetherNet by default. So there is no RakNet here.

## World format

The goal is to beat [Polar](https://github.com/hollow-cube/polar) on size and speed for the same worlds.

- One small file, and a very fast full load.
- Read one chunk without the rest, and save only what changed.
- A crash while saving never loses the last good world.
- A damaged or hostile file fails with a typed error. It never traps.
- Blocks and biomes are stored by name and properties, for neither edition in particular, with the Minecraft data version and a way to upgrade.
- Holds block entities, entities, biomes, optional light and heightmaps, and custom data for the world and each chunk.
- Has a written, versioned specification.

Ideas to measure, keeping only what earns its lines: a chunk index over separately compressed groups, one palette for the file, storing identical sections once, a layout close to the one in memory, leaving out light, and a shared compression dictionary.

Proof: worlds imported from Polar and Anvil without loss, and a benchmark of a small lobby, a map full of builds and a large generated world. It compares file size, full load, loading one chunk, saving after a small change, and memory, and says where Polar's Java runtime explains a difference. The user picks the name.
