# World format, version 1

One file holds one world: its blocks, biomes, block entities, entities and whatever a game keeps with it. The package `save` reads and writes it. This page is enough to write another reader. The name is provisional; it is only in the 8 bytes every file starts with.

## Basics

Fixed-size numbers are little endian. `varint` is Minecraft's: 7 bits per byte, lowest first, the high bit set on all but the last, at most 5 bytes for 32 bits. Lengths, counts and places are varints that aren't negative. `zigzag` is a varint of `(n << 1) ^ (n >> 31)`, and `zigzag64` the same with 64 bits. A `string` is a varint with the number of bytes, then UTF-8. `nbt` is a byte with the tag's kind, then its content the way Bedrock's network has it, without a name: little endian, with `zigzag` for ints and list lengths, `zigzag64` for longs, and `varint` for string lengths. NBT is nested at most 64 deep. `crc` is CRC-32C (Castagnoli).

Chunks are saved in groups of 4 by 4: chunk `x`, `z` is in group `x >> 2`, `z >> 2`, as number `(z & 3) << 2 | (x & 3)`.

## Header

There are two, at byte 0 and at byte 512. Of those that are whole, the one with the higher turn counts. Everything else is from byte 1024 on, in any order, and may have gaps with old data between.

| Bytes | |
|---|---|
| 8 | `BHWORLD\n` |
| 4 | format, 1 |
| 4 | length of the list, compressed |
| 8 | turn |
| 8 | where the list starts |
| 4 | length of the list, uncompressed; at most 16 MiB |
| 4 | crc of the compressed list |
| 4 | crc of the 40 bytes above |

A header is whole if its two checksums are right and its list is inside the file. A reader refuses a whole header with a format it doesn't know, rather than take the other.

## List

One zstd frame:

- varint: Minecraft's data version, which the names below are from
- zigzag: the y of the lowest block
- nbt: the world's data, any kind of tag, `End` for none; at most 4,000,000 bytes
- varint, then as many strings: the blocks
- varint, then as many strings: the biomes
- varint, then as many groups, ordered by z, then x:
  - zigzag, zigzag: x and z, less those of the group before (0 before the first)
  - 2 bytes: a bit for each chunk it has, lowest first; not 0
  - zigzag64: where it starts, less the end of the group before (1024 before the first)
  - varint, varint: its length compressed and uncompressed; the second at most 64 MiB
  - 4 bytes: crc of the compressed group

Names are Java's: `stone`, `oak_stairs[facing=north,half=top]`. A name without a namespace is in `minecraft`. Properties left out have the block's default. Names that nothing uses anymore may stay.

**Upgrading.** If the data version isn't the reader's own, each name is replaced by what the thing is called now before anything is looked up. Chunks only count into these lists, so no chunk has to be rewritten. A writer that puts today's names into the list also writes today's data version. NBT isn't covered: each chunk says which version its own is from.

## Group

One zstd frame. For each chunk it has, in the order of the bits: a varint with its length, at most 4,000,000, then the chunk.

## Chunk

- varint: the data version its NBT is from
- varint, then as many sections, from the bottom; at most 128
- varint, then as many parts: a string with the name, a varint with the length, and the content

A section is 16 by 16 by 16 blocks:

- 1 byte: bits per block, 0, 4, 8 or 16; plus 128 if the biomes differ only between cubes of 4 by 4 by 4 blocks, or 64 if they differ within one
- unless it's 0 bits: varint, the number of blocks it has, 1 to 4096
- for each (one if 0 bits) a varint: its place in the list of blocks
- 4096 places in those, by y, then z, then x, each with that many bits, the lower half of a byte first
- its biomes, as places in the list of biomes:
  - with neither: one varint
  - with 128: 64 varints, one for each cube, by y, then z, then x
  - with 64: the four points above once more, for biomes instead of blocks, with nothing added to the bits

Parts:

| Name | Content |
|---|---|
| `block_entities` | varint `(y - lowest y) << 8 \| z << 4 \| x`, nbt; repeated until the end |
| `entities` | nbt, repeated until the end |
| `data` | nbt: the chunk's own data |
| `light` | for each section, and one more below and above: the light of the sky, then of blocks. Each is 1 byte: 0 dark, 1 all 15, 2 if 2048 bytes follow with 4 bits per block, ordered like places |
| `heightmaps` | string, Java's name for it such as `MOTION_BLOCKING`, then 256 times 2 bytes by z, then x: the highest block's y less the lowest y, plus 1, 0 if none; repeated until the end |

`light` and `heightmaps` are optional, and a reader may compute its own. Any other name is a game's own. A program that changes a chunk keeps the parts it doesn't know. It leaves out `light` and `heightmaps` if it changed blocks and doesn't compute them.

## Saving

1. Write each changed group, and then the list, into space that neither the groups nor the list of the newest header use, or at the end.
2. Wait until the disk has them.
3. Write the header with the next turn at byte `turn % 2 * 512`. It fits in one sector.
4. Wait again. Only now is the space of the old groups free, and the file may be cut after the last thing in use.

A crash at any point leaves the header of the last save or of this one, each with everything it points to. A new file is written whole next to its place and then renamed.

## What a reader checks

Every length and count against what is left before it's used, the limits above, the checksums, and that each frame gives as many bytes as promised, stopping there. Nothing may be left over after the list, a group or a chunk.

## Why it is like this

Measured with three kinds of worlds and Blood's zstd, `test/save` and `test/polar`:

- Groups of 4 by 4 instead of single chunks make a lobby 53% smaller and hills 27%. Groups of 8 by 8 gain 1 to 8% more, and one chunk would mean reading four times as much.
- Half a byte per block, as in memory, beats a whole one by 2 to 8%.
- Sorting a section's blocks by their place in the list saves 1 to 3%.
- Biomes that differ within a cube are stored like blocks. Vanilla makes them so since 26.4: 121 chunks of its overworld take 618 KB instead of the 489 KB with one biome per cube. Other sections pay nothing for it.
- Left out, because they gained nothing or too little: a shared dictionary (up to 78% larger), storing the same kind of data of a group together, larger windows, and storing identical sections once in a file (0 to 6%, and groups would depend on each other).

| | Lobby | Vanilla terrain | Town | Hills |
|---|---|---|---|---|
| Chunks | 1421 | 1022 | 576 | 4096 |
| Size, KB: this / Polar | 64 / 98 | 4172 / 5734 | 397 / 579 | 750 / 1136 |
| Full load, ms | 0.7 / 23 | 4.8 / 142 | 1.0 / 44 | 4.9 / 133 |
| Full load on one core, ms | 2.0 | 21 | 4.0 | 19 |
| One chunk, ms | 0.007 / 22 | 0.28 / 85 | 0.06 / 22 | 0.03 / 88 |
| Save after one block, ms | 0.2 / 10 | 1.7 / 249 | 0.4 / 31 | 0.1 / 87 |
| The same, on the disk for sure, ms | 3.4 | 5.1 | 3.3 | 3.0 |
| Memory of the process with all loaded, MB | 13 / 392 | 40 / 712 | 20 / 435 | 45 / 765 |

Measured on a shared 16-core PC with other work on it, so only large differences mean something. Polar 1.17.1 on Minestom 2026.12.08a and Java 25, the same blocks, no light in either. Its times are the middle of runs 31 to 60, when Java has compiled the code; the first run takes 1.4 to 5 times as long. Polar always reads and writes the whole file, which is why one chunk and small saves cost it so much; that is its format, not Java. Its full load uses the better of its two ways and includes making Minestom's chunks. Its memory is mostly Java's: the process keeps what the collector hasn't returned, and the live data is 43 MB for the lobby and 200 MB for vanilla terrain, because Polar keeps its own copy next to Minestom's. Polar doesn't ask the disk to confirm a save.

The lobby and the terrain are `emclobby.polar` and `bench_1205.polar` from Polar's own tests (MIT). The town and the hills are made by `test/save/worlds.blood`. None are in this repository.
