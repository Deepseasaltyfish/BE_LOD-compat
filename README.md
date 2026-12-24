# BeLodCompat

LittleTiles (LT) and Immersive Railroading (IR) in distant terrain. This branch targets **Minecraft 1.21.1 / NeoForge**. Install **one** of the following jars: they have the same mod ID and are not add-ons for each other.

| Artifact in `build/libs/` | Required backend | Scope |
| --- | --- | --- |
| `be_lod_compat-<version>-dh.jar` | Distant Horizons 3.4.0+ (developed against 3.4.1, API 7.3.0) | DH client and server integration; separate SQLite snapshot cache |
| `be_lod_compat-<version>-neo-voxy.jar` | The modified Neo Voxy build with `SectionModelApi` | Client only; models stored with the Voxy world |

If both LOD mods are installed, prefer the Neo Voxy edition. On NeoForge 21.1.219, installing both add-on jars from the same release selects the `-neo-voxy` variant before mixins load. This does not disable DH itself, check which renderer is active, or fall back when Neo Voxy is absent. Avoid mixing releases; FML selects by version. Use the DH edition only on dedicated servers.

A matching version number on a stock Voxy jar is **not** enough. Neither artifact bundles the backend or other mods. LT and IR are optional; install their respective dependencies when using them. For Forge 1.20.1 use the separate Forge version, not the jars built here.

## Build and development

Use JDK 21 and the Gradle wrapper. For packaging without tests, use **Gradle → Tasks → BE LOD** in IntelliJ or run `./gradlew assembleDh`, `./gradlew assembleVoxy` or `./gradlew assembleBoth`. These tasks print the paths to the jars in `build/libs/`. Older jars without a backend suffix are not updated. `./gradlew build` builds and checks the DH variant without requiring Voxy. `runDhClient` launches DH in `runs/client`; `runVoxyClient` launches Neo Voxy in `runs/voxyClient` with its own saves and settings. See [build setup and IntelliJ import](docs/Development.md) for the required local jars, `voxyJarPath`, IR feature selection and tests.

## Neo Voxy

The LT provider captures immutable boxes, paint and transforms instead of expanding blocks into 1/8 cells. Neo Voxy handles section storage, mesh scheduling, lighting and rendering. Revisit old areas to capture data: the old LT cell table and DH's SQLite cache are not sources of box geometry. Distant shells use a representative material. They are not temporary placeholders: a first cold read can leave gaps, while an existing mesh stays visible until its replacement is ready. See [Neo Voxy integration](docs/Neo-Voxy-LT.md).

## Immersive Railroading

Track beds, track geometry and vehicles use different data. DH can read bed NBT without the optional graph integration. The full builds add Neo Voxy beds and both backends' track and rolling stock renderers. Track range follows IR's `TrackRenderDistance`; switches and turntables are skipped. Distant stock uses IR's vehicle view, motion samples and liveries, not full entity animation. Multiplayer requires a compatible IR server and client. Iris support depends on the active pipeline; rendering IR does not itself enable DH block models in a shader pack.

## LT and IR snapshots (NeoForge 1.21.1, DH 3.4.1)

See [DH notes and earlier experiments](docs/LT-DH-3.4.md). This build always keeps LT and IR holders in DH data. Detailed models and ordinary DH cubes use the same snapshots; changing the DH distance tier does not switch databases. Enable DH block models, non-colliding block models and `MERGE_SAME_BLOCKS` for detailed geometry. Use complete transparency for painted glass.

**Upgrading from block replacement:** Old mode and database switches are ignored. Existing color-only databases are neither used nor deleted. LODs already rewritten as vanilla blocks cannot recover their original holder from a color. Revisit the affected chunks and have DH rebuild their data. Existing detailed snapshot databases remain compatible.

- LT reads the complete material state and ARGB of each ordinary box, including child structures. Geometry is quantized to 1/256. In-bounds transforms use corner offsets and diagonal flips. External corners use LittleTiles clipping and cap geometry at capture time; DH workers only see immutable triangles. Over the configured budget (48 boxes by default), a bounded pass merges rectangular unions with identical state and paint. If necessary, the snapshot is reduced to 8³, then 4³, then one bounding box. An in-bounds transform emits up to 12 triangles. Clipping is capped at 48 triangles per box; unavailable or invalid clips fall back to bounds. Raising the cap increases CPU, memory and GPU costs.
- With DH transparency set to `COMPLETE`, LT models and their material previews use the average alpha of visible texture pixels multiplied by LT paint alpha. Clear pixels remain cutouts rather than making the rest of the face translucent. This is a per-face approximation, not per-pixel glass sorting. Coarse DH cubes and IR beds are unchanged.
- Unpainted vanilla oak, jungle, acacia, dark oak and mangrove leaves use the foliage color of the biome recorded in DH, including in mixed LT blocks and vertical runs. Birch and spruce use their fixed vanilla colors. Explicit LT paint replaces the tint and preserves its alpha. This does not sample live chunks or reproduce vanilla biome blending.
- When DH switches to textured cubes, the texture comes from an actual LT material or IR bed, not the holder. Color and texture selection use the same top-layer samples: all cells at 2×2 and 4×4, at most 16 beyond that. A separate memory cache holds LT representative materials and paint, plus IR bed heights and parent references. With previews enabled, color-only requests (including adjacent DH columns) normally read just this information instead of loading LT boxes into the model cache. Evicted models can also use these materials for textured cube fallback. A first cold read or an unknown position without preview information can still show a solid color. Edits refresh observed layers through 64×64 with a shared budget of two regions per tick (four at a backlog of 32 or more).
- The IR block snapshot draws the bed, using each block's `height`, not `railHeight`. Gag blocks inherit the material, not the height. The optional IR graph and rolling stock renderers use their own model sources, not the snapshot database.
- Detailed snapshots use a separate SQLite cache by default: `<save>/belodcompat/details/` or `belodcompat_servers/<host_port>/details/`, one file per namespaced dimension (`UUID.nameUUIDFromBytes` of its UTF-8 ID). Multiplayer clients use the entered server host and port, falling back to the numeric socket address when resolved. Old alternate folders are not merged or removed. DH workers request missing chunks asynchronously; a cold cell may briefly use a cube. In singleplayer, model requests still missing after SQLite reads can fetch saved block entities without loading or generating chunks. Only the affected mesh is refreshed after a read. The hot cache shares identical snapshots (including paint and transforms) and evicts whole chunks. Mesh repairs are queued in arrival order per tier, with priority for the finest tier. When the cache is near capacity and fine repairs pile up, geometry reads pause briefly to let DH catch up. Data saved at lower budgets needs recapture to regain detail.
- **0.7.9a cache upgrade:** Back up the detail cache before testing if you might downgrade. Each 16×16 chunk now stores a compressed dictionary of exact binary snapshots and local position references. Existing V1/V2 rows are read immediately and packed in small transactions during idle time; no cache reset is needed. Large files shrink after a final SQLite `VACUUM` if enough disk space is available. Earlier versions cannot read packed chunks. This does not modify vanilla region files or DH's database.
- With `[dh] debug = "ALL"` or `"PENDING"`, magenta marks a missing LT model whose chunk had a pending database read or saved-chunk scan when the mesh was built, not a missing texture. It remains visible until DH replaces that mesh. Only singleplayer can scan saved chunks; on a remote server a position never received by this client may remain unknown. Amber means approximated geometry, including unsupported transforms. Singleplayer can recapture old V1 approximations on demand from saved LT data without clearing the database. In `[BE_LOD] Details`, compare changes in cumulative misses and evictions against current `readQueue` and `dirty` sizes. `loadedChunks` includes `previewReads`; `deferredBatches` counts pauses, not dropped requests.
- With detail persistence and either diagnostic coloring or debug logging enabled, `[BE_LOD] Zoom` summarizes snapshot reads, misses and peak repair queues 40 client ticks after zoom ends. Quick successive zooms share a window. Counts include concurrent work in that dimension, not DH build or GPU timings. The mod does not change DH zoom settings or scheduling.
- `gradlew dhDetailSmoke dhDetailDiagnosticsSmoke` checks the CPU geometry, diagnostic colors, and real SQLite round trips. Add `-PcheckLiveFormat=true` to compare against LT and CreativeCore in `libs/`. This is not an in-game rendering or performance test.
- Both development clients use LT, CreativeCore, IR, UMC and TrackAPI from `libs/` when present; disable these with `-PlocalDetailMods=false`. Neo Voxy still needs the local Sodium 0.8 jar. They are not bundled. The development runtime uses NeoForge 21.1.219.

## Configuration

Both 1.21.1 artifacts register the same NeoForge TOML files. Only the installed backend's sections are active. The first run imports matching keys from `belodcompat.cfg` and `be_lod_voxy-client.toml` if the respective new file does not exist. The old files are not modified or watched.

- `config/be_lod_compat-common.toml`: logging, shared LT capture settings (`[littleTiles]`), DH storage (`[dh]`) and IR track-bed overrides (`[ir]`). Restart for changes to capture and storage.
- `config/be_lod_compat-client.toml`: `[littleTiles]`, `[voxy]`, `[dh]` and `[ir]` render settings. Rejoin for debug colors and either detail distance; restart for DH texture alpha and skylight.

Voxy measures distance from the camera to each 16-block section center. DH uses horizontal distance to the center of each 64×64 model region. A 32-block hysteresis band avoids rebuilding repeatedly near the boundary. A replacement mesh is swapped in only when ready; there are no temporary loading cubes. Cold reads can still leave gaps. In Voxy debug text `unread` tracks the initial storage pass; `detail` and `shell` show queued + in-flight jobs. `zoom` shows boosted radius in blocks / number of promoted sections including the short cooldown.

| Option | Description | Default |
|--------|-------------|---------|
| `[littleTiles] detailMaxBoxes` | LT boxes per block before simplification (8–128). DH distance tiers are controlled by DH horizontal quality. | `48` |
| `[dh] detailCacheMiB` | Estimated hot snapshot weight per dimension (16–512 MiB) | `256` |
| `[dh] detailPreviewMiB` | LT material and IR bed previews per dimension (0–128 MiB, 0 makes color reads load full snapshots); no on-disk format change | `32` |
| `[dh] detailPersistence` | Persist LT and IR snapshots in SQLite. If disabled, evicted data cannot be restored from disk. | `true` |
| `[littleTiles] detailTransforms` | Render supported LT corner transformations and clipped planes | `true` |
| `[dh] detailTextureAlpha` | Use texture translucency on LT models (restart). Disable to keep paint alpha only, e.g. for comparison on glass-heavy builds. | `true` |
| `[dh] detailSkylight` | Recover zero skylight through estimated LT openings and from adjacent lit columns in the model tier. Does not change block light or the DH database. | `true` |
| `[dh] debug` | `PENDING` highlights pending LT reads in magenta. `ALL` also shows exact (green), approximate (amber), missing (red), DH 1×1 (cyan) and coarser cubes (blue). | `"OFF"` |
| `[littleTiles] zoomBoost` | Refine LT in the zoomed view. DH follows its own zoom cone. Neo Voxy scales the radius by optical magnification from 1.5× up to its render distance. Keep newly detailed meshes for about one second after leaving the zoomed view. | `true` |
| `[dh] detailDistance` | Additional LT model cap in blocks. Farther models become representative cubes (blue in ALL debug). `0` leaves distance entirely to DH. This does not enable geometry in DH's coarse tiers or change IR. | `0` |
| `[voxy] detailDistance` | LT detail radius in blocks. Farther sections bake representative material shells only. `0` uses native mesh LOD instead. | `384` |
| `[voxy] debug` | `ALL` shows exact (green), approximate (amber) and distant shell (blue). | `"OFF"` |
| `debugLogging` | Enable debug logging (some debug messages may not be written to the log in certain situations) | `false` |
| `[ir] overrideIrRailBlock` | Force all IR rails to use a custom block instead of their bed fill material | `false` |
| `[ir] overrideIrRailBlockId` | Block ID used when override is enabled (falls back to `minecraft:soul_sand` if invalid) | `minecraft:soul_sand` |
| `[ir] getIrDataFromParentDirectly` | Prefer a parent rail’s bed material even when the local material is known; retain local height | `false` |
| `[ir] replaceIrIfAir` | Replace the bed fill color with a fallback if the original is air | `false` |
| `[ir] distantRailModels` | Draw track geometry from the IR graph | `true` |
| `[ir] distantRailStartPercent` | Start at this percentage of the smaller of vanilla view distance and IR track range (0–90) | `50` |
| `[ir] distantRailVanillaBridge` | Cover the vanilla side of the DH fade (DH only) | `true` |
| `[ir] distantStockModels` | Draw rolling stock from the IR vehicle view | `true` |
| `[ir] distantStockStartPercent` | Start tracked vehicle LOD at this percentage of vanilla view distance (0–100). Lower values increase overlap. | `80` |
| `[ir] distantStockDistance` | Vehicle view radius in blocks (64–4096) | `256` |
| `[ir] distantIrisModels` | Allow distant IR rendering with compatible Iris pipelines | `true` |
| `[ir] distantRailDebug`, `[ir] distantStockDebug` | Log track / vehicle submissions | `false` |

## Commands (DH only)

`/belodcompat showConfig` displays the active persistence setting and configuration values. The old block-cache dump and query commands have been removed.

## License

LGPL 3.0

## Project Links

GitHub: [https://github.com/Deepseasaltyfish/BE_LOD-compat](https://github.com/Deepseasaltyfish/BE_LOD-compat)