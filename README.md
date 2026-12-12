The Minecraft 1.21.1 development build uses Distant Horizons 3.4.1 with its bundled API 7.3.0.
this mod needs Distant Horizons as dependency:https://modrinth.com/mod/distanthorizons

Current Supported mod:
LittleTiles
ImmersiveRailroading

# BeLodCompat

This mod improves how Distant Horizons renders blocks from certain mods. Without it, those blocks may look wrong or disappear entirely in the distance.

## Features

Without this mod, LittleTiles blocks are treated as avoided blocks by Distant Horizons (similar to flowers), making them mostly invisible or appearing as gray when visible. Immersive Railroading rails appear as pure white.

- **LittleTiles** – Extracts one tile's block state and color from LittleTiles blocks. Color blending requires database caching to be enabled and the Distant Horizons config option `common.lodBuilding.worldCompression` set to `"MERGE_SAME_BLOCKS"` for stable rendering.
- **Immersive Railroading** – Reads the rail bed fill material ID from the parent block's NBT. If the fixed block override is not enabled, database caching must be active to ensure reliable long‑distance display.
- **Database support** – Each dimension maintains its own SQLite database, stored in separate locations:
    - Singleplayer: `<save_folder>/belodcompat/<dimension>.db`
    - Multiplayer client: `.minecraft/belodcompat_servers/<server_ip>/<dimension>.db`
    - Dedicated server: `<world_root>/belodcompat/<dimension>.db`
      This per‑dimension isolation prevents data mixing and ensures correct LOD rendering across all dimensions.

## Experimental detailed models (NeoForge 1.21.1, DH 3.4.1)

Set `experimentalDetailModels=true` in `config/belodcompat.cfg` and restart. Use a **test copy** of the world. Enable DH block models, non-colliding block models and `MERGE_SAME_BLOCKS`; use complete transparency when testing painted glass. This mode keeps LT/IR holders in DH data instead of replacing them with vanilla blocks. Existing replacement LODs cannot recover the original holder from a color. Visit a newly generated or edited area, then move just outside vanilla render distance, staying within DH's highest-detail model tier.

- LT reads the complete material state and ARGB of each ordinary box, including child structures. Geometry is quantized to 1/256. Transformed boxes use bounds; over 16 visible boxes per block currently fall back to a bounding box with the largest box's material.
- IR draws only the bed, using each block's `height`, not `railHeight`. Gag blocks inherit the material, not the height. Rails, sleepers and snow are not modeled.
- Detail data is **session-only** (bounded per dimension); it survives chunk unload, not a disconnect. Missing cells use coarse cubes. The old SQLite cache and its dump/query commands do not contain geometry. Restarting with the option off restores the old processing path, not already rewritten DH data.
- `gradlew detailSmoke` checks the CPU geometry and color path with a synthetic level and atlas. This is not an in-game rendering or performance test.

## Requirements

- Minecraft: 1.20.1 (Forge) or 1.21.1 (NeoForge)
- Distant Horizons 3.4.0 or later for NeoForge 1.21.1 (3.0.2 or later for Forge 1.20.1)
- LittleTiles (optional)
- Immersive Railroading (optional)

## Configuration

A config file is generated at `config/belodcompat.cfg`. The file is automatically reloaded when changed (except for `enableDatabase` and `experimentalDetailModels`, which require a restart). The following options are available:

| Option | Description | Default |
|--------|-------------|---------|
| `experimentalDetailModels` | Use session-only LT and IR geometry in DH model LODs (restart required) | `false` |
| `debugLogging` | Enable debug logging (some debug messages may not be written to the log in certain situations) | `false` |
| `overrideIrRailBlock` | Force all IR rails to use a custom block instead of their bed fill material | `false` |
| `overrideIrRailBlockId` | Block ID used when override is enabled (falls back to `minecraft:soul_sand` if invalid) | `minecraft:soul_sand` |
| `getIrDataFromParentDirectly` | Retrieve bed fill color directly from parent rail (faster but may slow down slightly) | `false` |
| `replaceIrIfAir` | Replace the bed fill color with a fallback if the original is air | `false` |
| `enableDatabase` | Enable SQLite database caching (requires restart) | `true` |
| `useAsyncDbWrite` | Use asynchronous database writes (better performance but may lose data on crash) | `true` |

## Commands

The mod adds the `/belodcompat` command with the following subcommands:

| Command | Description |
|---------|-------------|
| `/belodcompat dumpIR [dimension]` | Dump all cached IR block states for the specified dimension (or current dimension if omitted) |
| `/belodcompat dumpLT [dimension]` | Dump all cached LT block states with colors |
| `/belodcompat showConfig` | Display current configuration values |
| `/belodcompat getLtColor <x> <y> <z> [dimension]` | Show the cached LT color at the given position |
| `/belodcompat getBlockStateOfLT <x> <y> <z> [dimension]` | Show the cached LT block state |
| `/belodcompat getBlockStateOfIR <x> <y> <z> [dimension]` | Show the cached IR block state |

## License

LGPL 3.0

## Project Links

GitHub: [https://github.com/Deepseasaltyfish/BE_LOD-compat](https://github.com/Deepseasaltyfish/BE_LOD-compat)