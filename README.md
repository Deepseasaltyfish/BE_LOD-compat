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

- LT reads the complete material state and ARGB of each ordinary box, including child structures. Geometry is quantized to 1/256. In-bounds transforms use corner offsets and diagonal flips. External corners use LittleTiles clipping and cap geometry at capture time; DH workers only see immutable triangles. Over the configured budget (48 boxes by default), a bounded pass merges rectangular unions with identical state and paint. If necessary, the snapshot is reduced to 8³, then 4³, then one bounding box. An in-bounds transform emits up to 12 triangles. Clipping is capped at 48 triangles per box; unavailable or invalid clips fall back to bounds. Raising the cap increases CPU, memory and GPU costs.
- With DH transparency set to `COMPLETE`, LT models and their material previews use the average alpha of visible texture pixels multiplied by LT paint alpha. Clear pixels remain cutouts rather than making the rest of the face translucent. This is a per-face approximation, not per-pixel glass sorting. Coarse DH cubes and IR beds are unchanged.
- Unpainted vanilla oak, jungle, acacia, dark oak and mangrove leaves use the foliage color of the biome recorded in DH, including in mixed LT blocks and vertical runs. Birch and spruce use their fixed vanilla colors. Explicit LT paint replaces the tint and preserves its alpha. This does not sample live chunks or reproduce vanilla biome blending.
- When DH switches to textured cubes, the texture comes from an actual LT material or IR bed, not the holder. Color and texture selection use the same top-layer samples: all cells at 2×2 and 4×4, at most 16 beyond that. A separate memory cache holds LT representative materials and paint, plus IR bed heights and parent references. With previews enabled, color-only requests (including adjacent DH columns) normally read just this information instead of loading LT boxes into the model cache. Evicted models can also use these materials for textured cube fallback. A first cold read or an unknown position without preview information can still show a solid color. Edits refresh observed layers through 64×64 with a shared budget of two regions per tick (four at a backlog of 32 or more).
- IR draws only the bed, using each block's `height`, not `railHeight`. Gag blocks inherit the material, not the height. Rails, sleepers and snow are not modeled.
- Detailed snapshots use a separate SQLite cache by default: `<save>/belodcompat/details/` or `belodcompat_servers/<host_port>/details/`, one file per namespaced dimension (`UUID.nameUUIDFromBytes` of its UTF-8 ID). Multiplayer clients use the entered server host and port, falling back to the numeric socket address when resolved. Old alternate folders are not merged or removed. DH workers request missing chunks asynchronously; a cold cell may briefly use a cube. In singleplayer, model requests still missing after SQLite reads can fetch saved block entities without loading or generating chunks. Only the affected mesh is refreshed after a read. The hot cache shares identical snapshots (including paint and transforms) and evicts whole chunks. Mesh repairs are queued in arrival order per tier, with priority for the finest tier. When the cache is near capacity and fine repairs pile up, geometry reads pause briefly to let DH catch up. Data saved at lower budgets needs recapture to regain detail. The old SQLite cache and its dump/query commands do not contain geometry. Restarting with the option off restores the old processing path, not already rewritten DH data.
- **0.7.9a cache upgrade:** Back up the detail cache before testing if you might downgrade. Each 16×16 chunk now stores a compressed dictionary of exact binary snapshots and local position references. Existing V1/V2 rows are read immediately and packed in small transactions during idle time; no cache reset is needed. Large files shrink after a final SQLite `VACUUM` if enough disk space is available. Earlier versions cannot read packed chunks. This does not modify vanilla region files or DH's database.
- With `detailDebugColors=true` or `detailDebugPendingOnly=true`, magenta marks a missing LT model whose chunk had a pending database read or saved-chunk scan when the mesh was built, not a missing texture. It remains visible until DH replaces that mesh. Only singleplayer can scan saved chunks; on a remote server a position never received by this client may remain unknown. Amber means approximated geometry, including unsupported transforms. Singleplayer can recapture old V1 approximations on demand from saved LT data without clearing the database. In `[BE_LOD] Details`, compare changes in cumulative misses and evictions against current `readQueue` and `dirty` sizes. `loadedChunks` includes `previewReads`; `deferredBatches` counts pauses, not dropped requests.
- With detail persistence and either diagnostic coloring or debug logging enabled, `[BE_LOD] Zoom` summarizes snapshot reads, misses and peak repair queues 40 client ticks after zoom ends. Quick successive zooms share a window. Counts include concurrent work in that dimension, not DH build or GPU timings. The mod does not change DH zoom settings or scheduling.
- `gradlew detailSmoke detailDiagnosticsSmoke` checks the CPU geometry, diagnostic colors, and real SQLite round trips. Add `-PcheckLiveFormat=true` to compare against LT and CreativeCore in `libs/`. This is not an in-game rendering or performance test.
- Local `runClient` uses LT, CreativeCore, IR, UMC and TrackAPI from `libs/` when present; disable with `-PlocalDetailMods=false`. They are not bundled. The development runtime uses NeoForge 21.1.219.

## Requirements

- Minecraft: 1.20.1 (Forge) or 1.21.1 (NeoForge)
- Distant Horizons 3.4.0 or later for NeoForge 1.21.1 (3.0.2 or later for Forge 1.20.1)
- LittleTiles (optional)
- Immersive Railroading (optional)

## Configuration

A config file is generated at `config/belodcompat.cfg`. Changes to `detailDebugColors` and `detailDebugPendingOnly` take effect when you leave and rejoin the world or server. Other `detail*` settings, `enableDatabase` and `experimentalDetailModels` require a full restart. Remaining settings reload automatically. The following options are available:

| Option | Description | Default |
|--------|-------------|---------|
| `experimentalDetailModels` | Use LT and IR geometry in DH model LODs | `false` |
| `detailMaxBoxes` | LT boxes per block before simplification (8–128). DH distance tiers are controlled by DH horizontal quality. | `48` |
| `detailCacheMiB` | Estimated hot snapshot weight per dimension (16–512 MiB) | `256` |
| `detailPreviewMiB` | LT material and IR bed previews per dimension (0–128 MiB, 0 makes color reads load full snapshots); no on-disk format change | `32` |
| `detailPersistence` | Asynchronous SQLite for detailed snapshots, independent of legacy `enableDatabase` | `true` |
| `detailTransforms` | Render supported LT corner transformations and clipped planes | `true` |
| `detailTextureAlpha` | Use texture translucency on LT models (restart). Disable to keep paint alpha only, e.g. for comparison on glass-heavy builds. | `true` |
| `detailSkylight` | Recover zero skylight through estimated LT openings and from adjacent lit columns in the model tier. Does not change block light or the DH database. | `true` |
| `detailDebugColors` | LT only: green = exact, amber = approximate, magenta = pending read, red = missing, cyan = DH 1×1 cube, blue = coarser DH cube | `false` |
| `detailDebugPendingOnly` | Highlight only pending LT model reads in magenta. Overrides `detailDebugColors`; all other colors and textures stay normal. | `false` |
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