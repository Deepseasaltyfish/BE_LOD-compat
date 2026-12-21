# Neo Voxy：LittleTiles 与 Immersive Railroading

当前接入的是 **NeoForge 1.21.1 的修改版 Neo Voxy**，不是官方 Voxy，也不是仅凭版本号就能判断兼容的普通 Neo Voxy。使用带 `SectionModelApi` 的构建和 `-neo-voxy.jar`，不要同时安装 DH 版附属。编译和 IDEA 设置见[开发说明](Development.md)。

## LT 如何从方块实体变成远景

1. `voxy.VoxyCompat` 为四种 LT 宿主向 `SectionModelApi` 注册 `be_lod_compat:littletiles`。`VoxyTilesMixin` 把加载、更新和编辑通知交给 Voxy。区段摄取和宿主剔除由 Voxy 负责，不再并行运行旧的内置 LT 采集器。
2. `voxy.detail.LittleTilesProvider` 通过共享的 `LiveTileReader` 复制几何。同一 tick 的重复采集可复用结果，编辑时使缓存失效。后台只处理快照，不持有正在变化的 LT 盒子。读取异常不作为清空旧数据的指令。
3. 方块状态、ARGB、变形和裁切结果用共享 `detail` 格式保存，坐标量化到 1/256。普通盒直接输出面片，剔除同材质完全覆盖的内面。旧方案把一个满方块拆成 512 个 1/8 单元；新方案孤立满盒只需 6 个四边形。这个例子不是整城帧率对比。
4. `[littleTiles] detailMaxBoxes` 默认 48。超预算先合并可无损拼接的同材质同色盒，再尝试 8³、4³ 简化或包围盒。显式染色保留透明度，未染色材质可交给 Voxy 做群系着色。已按低预算保存的近似模型需要重新采集才能恢复细节。

## 存储、距离与冷加载

Neo Voxy 使用自身世界存储，按 16×16×16 区段维护 `models_v1_be_lod_compat:littletiles` 和 `models_v1_be_lod_compat:ir_beds`。不会读写 DH 版 SQLite，也不能从旧 `littletiles_sections` 的 1/8 数据恢复原始盒。升级后需要让原版客户端重新加载相应区块；仅导入普通地形不等于采集了 LT / IR。

客户端设置在 `config/be_lod_compat-client.toml`，修改距离或调试颜色后重进世界。

- `[voxy] detailDistance = 384`：按相机到区段中心的距离切换。远处只烘焙代表材质的外壳，近处用详细网格，32 格滞回减少边缘反复切换。`0` 表示走原生网格 LOD，不是禁用 LT。此项不控制道床、轨道和车。
- `[littleTiles] zoomBoost = true`：设置了正距离后，约 1.5 倍及以上缩放可提高视野内的详细半径，不超过 Voxy 渲染距离。退出缩放后短暂保留细节。
- `[voxy] debug = "ALL"`：绿为精细，黄为近似，蓝为远处外壳。`"OFF"` 恢复实际材质。诊断色不会写入快照。没有 DH 的洋红排队模式。
- 远处蓝色外壳是距离分级，不是加载占位。已有网格在替代网格准备好后切换；首次冷加载没有旧网格时仍可能短暂留空。Voxy 调试信息的 `unread` 是初次存储读取进度，`detail` / `shell` 是待处理及执行中的工作，`zoom` 是放大半径和提级区段数。

## IR 与光影

- **道床**：`voxy.ir.VoxyRailIntegration` 从 `TileRailBase` 读取本格 `getBedHeight()` 和材质，子轨可引用父轨。`RailBedProvider` 只继承父材质，不借用父高度；父数据晚到可触发重烘焙。材质覆盖参数不改写原始快照。
- **轨道**：共享 `ir.rail` 从 IR 图数据绘制，范围取 IR 的 `TrackRenderDistance`。暂跳过道岔、转盘。`distantRailVanillaBridge` 是 DH 专用，不参与 Voxy 绘制。
- **车辆**：共享 `ir.stock` 每 5 tick 向 IR 请求视野内的车辆数据，用车定义、涂装和带时钟的姿态样本绘制远景简模，不包含完整可动部件动画。客户端与服务端需要兼容的车辆视图协议。轨道和车辆都不保存在 LT 区段表。
- **绘制**：`VoxyRenderPass` 在不透明地形之后、Voxy 恢复原版深度标记之前提交。启用光影时，`VoxyModelShader` 让 IR 顶点接入 Voxy 的 `distant.frag` 和 `patchOpaqueShader`；普通管线可用未改写的片段程序。不按光影包哈希匹配，不修改光影包文件，也不保证任意管线都能输出。

## 排查顺序

先看日志是否有 `Neo Voxy section models registered`、`Neo Voxy IR beds registered`、`Neo Voxy model renderer registered, vehicles=true`（只检查已安装的联动）。只有道床时先核对 IR 图接口；有轨无车时核对客户端、服务端的 IR 版本和 `distantStockDistance`。再看 `[ir] distantRailDebug` / `distantStockDebug` 的提交数。只有光影下消失时，检查 `distantIrisModels`、首帧 `First IR shader submission` 和着色器错误。调试结束后关闭日志。
