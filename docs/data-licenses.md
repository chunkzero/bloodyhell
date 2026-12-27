# Data licenses

`just gen` downloads these files, pinned by commit or version and by SHA-256 in [tools/gen/main.blood](../tools/gen/main.blood). Neither they nor the generated code are in this repository.

| Input | Source | License | What we take |
| --- | --- | --- | --- |
| `server.jar` | Mojang, Java server 26.4.1 | [Minecraft EULA](https://www.minecraft.net/en-us/eula), not open | What its own data generator reports: registries, tags, packet ids. Its data version |
| `minestom-data.jar` | [MinestomDataGenerator](https://github.com/Minestom/MinestomDataGenerator) 26.4.1-rv1 | Apache-2.0 in the published package, MIT in the repository | Properties of blocks and their states, sizes of entities, how items stack, wear out and are worn |
| `minestom_metadata.java` | [Minestom/Minestom](https://github.com/Minestom/Minestom) `MetadataDef.java` | Apache-2.0 | Which metadata each kind of entity has on Java, and its types |
| `geyser_blocks.nbt` | [GeyserMC/mappings](https://github.com/GeyserMC/mappings) `blocks.nbt` | MIT | The Bedrock block for each Java state |
| `geyser_items.json` | GeyserMC/mappings `items.json` | MIT | The Bedrock item and damage value for each Java item |
| `geyser_biomes.json` | GeyserMC/mappings `biomes.json` | MIT | The Bedrock id for each Java biome |
| `geyser_entities.java` | [GeyserMC/Geyser](https://github.com/GeyserMC/Geyser) `VanillaEntities.java` | MIT | Bedrock's names for Java's entities, and stand-ins for those it lacks |
| `bedrock_actors.nbt` | GeyserMC/Geyser `entity_identifiers.dat` | MIT | Bedrock's list of entities, sent as it is |
| `bedrock_biomes.json` | GeyserMC/Geyser `stripped_biome_definitions.json` | MIT | Bedrock's biome definitions, without chunk generation |
| `bedrock_blockStates.json` | [PrismarineJS/minecraft-data](https://github.com/PrismarineJS/minecraft-data) `bedrock/1.26.70` | MIT | The order of Bedrock's block states |
| `bedrock_items.nbt` | [df-mc/dragonfly](https://github.com/df-mc/dragonfly) `vanilla_items.nbt` | MIT | Bedrock's items: name, id, version and components |
| `bedrock_creative.nbt` | df-mc/dragonfly `creative_items.nbt` | MIT | The items and groups of Bedrock's creative inventory |
| `bedrock_vanilla_blocks.nbt` | df-mc/dragonfly `data_driven_blocks.nbt` | MIT | The vanilla blocks start_game has to describe |
| `bedrock_voxel_shapes.nbt` | df-mc/dragonfly `voxel_shapes.nbt` | MIT | Bedrock's block shapes |
| `geyser_sounds.json` | GeyserMC/mappings `sounds.json` | MIT | The Bedrock sound for each Java sound |
| `geyser_particles.json` | GeyserMC/mappings `particles.json` | MIT | The Bedrock particle for each Java particle |
| `geyser_effects.json` | GeyserMC/mappings `effects.json` | MIT | What Bedrock plays for Java's world events |
| `bedrock_level_event.go`, `bedrock_sound_event.go` | [Sandertv/gophertunnel](https://github.com/Sandertv/gophertunnel) `level_event.go`, `level_sound_event.go` | MIT | Bedrock's numbers and names for those |

The projects license their own work. The game data in their files was read out of Minecraft and stays Mojang's.

`test/anvil.sh` also downloads [Polar](https://github.com/hollow-cube/polar) (MIT) with [Minestom](https://github.com/Minestom/Minestom) (Apache-2.0) and what they need, pinned in [test/anvil/polar/run.sh](../test/anvil/polar/run.sh), and has vanilla's server make a world. It only runs them. Nothing of either is in this repository.
