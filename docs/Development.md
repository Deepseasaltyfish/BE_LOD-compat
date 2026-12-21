# 1.21.1 开发与构建

## 选哪个包

两个后端共用 `be_lod_compat` 这个 mod ID，**选一个安装**。DH 版有服务端与客户端入口逻辑、DH 专用 Mixin 和 SQLite 缓存；Neo Voxy 版仅在客户端注册区段模型和渲染器。分包可以让加载器直接检查正确的前置，不需要在运行时屏蔽另一套 Mixin，也不必给没有 Voxy 的构建环境准备 Voxy。两端共用配置格式和快照代码，不共用世界数据库。

**同时装了两个 LOD 本体时**，建议只放 `-neo-voxy.jar`。两个附属都放进去时，NeoForge 21.1.219 的 FML 4.0.42 会在加载 Mixin 前按模组 ID 和版本去重。Voxy 版的内部版本带 `-neo-voxy` 后缀，同一发布版本下排序高于 DH 版，因此只会激活 Voxy 附属。跨版本仍按版本排序，新 DH 版可能压过旧 Voxy 版。此选择不检查前置是否可用：如果没有 Neo Voxy，要移除 Voxy 附属；专服也只装 DH 版。附属不更改两个 LOD 本体的开关，也不解决它们同时绘制地形导致的冲突。

## 打包与启动

只打包、不跑测试：刷新 Gradle 后，在 IDEA 的 **Gradle → Tasks → BE LOD** 里双击 `assembleDh`、`assembleVoxy` 或 `assembleBoth`。输出在 `build/libs/`，任务完成时会打印完整路径，即使文件已经是最新的也会显示。旧版无后缀的 DH 文件不会被新版覆盖，请以输出路径为准。

在项目根目录用 JDK 21 和 Gradle Wrapper。Windows 示例：

| 命令 | 结果 |
| --- | --- |
| `.\gradlew.bat build` | 构建 DH 版并运行通用、DH 及已启用的车辆测试，适合不具备 Voxy 的 CI |
| `.\gradlew.bat assembleDh` | 仅打包 DH 版 `build/libs/be_lod_compat-<version>-dh.jar` |
| `.\gradlew.bat assembleVoxy` | 仅打包 Neo Voxy 版 `build/libs/be_lod_compat-<version>-neo-voxy.jar` |
| `.\gradlew.bat assembleBoth` | 同时打两个包，共享源码只编译一次；不自动执行测试 |
| `.\gradlew.bat build assembleBoth voxySmoke -PrailCompat=true -PcheckLiveFormat=true` | 本地完整构建与验证，需要下述本地依赖 |
| `.\gradlew.bat runDhClient` | DH 开发客户端，目录 `runs/client`，不加载 Neo Voxy |
| `.\gradlew.bat runVoxyClient` | Neo Voxy 开发客户端，目录 `runs/voxyClient`，不加载 DH |

`<version>` 是 `gradle.properties` 里的 `mod_version`，已包含 Minecraft 版本。两个 jar 都不内嵌第三方模组。

IDEA 中的启动项在 `NeoGradle/Runs`，验证任务在 `verification`。`runDhServer` 是 DH 专服。原 `runClient`、`runServer`、`backendJars` 命令仍可用；`dhJar` 和 `voxyJar` 分别打包两个后端；Gradle 默认的 `assemble` 和 `jar` 仍只生成 DH 版。文件名上的 `-dh` 不参与内部版本比较。

两个启动项直接使用项目源码，**不必**把 BE_LOD 或 LOD 本体再放进 `mods/`。它们的存档、配置、光影包和日志各自独立。要对照同一存档，先退出游戏，再复制存档副本到另一个实例的 `saves/`。

## IDEA 中的 Voxy 依赖

1. 用 Gradle 打开项目根目录，Gradle JVM 选择 JDK 21。先在修改版 `voxy_neo` 工程构建 Neo Voxy。默认查找路径相对于**本项目根目录**：`../../voxy_neo/build/libs/neo-voxy-0.5.0-mc1.21.1-neoforge.jar`。
2. 路径不同才需要配置。在 IDEA 使用的 Gradle 用户目录（通常是 `%USERPROFILE%\.gradle`）的 `gradle.properties` 中写一行 `voxyJarPath=D:/dev/voxy_neo/build/libs/neo-voxy-0.5.0-mc1.21.1-neoforge.jar`，按实际路径替换，不加引号。也可以在命令行单次传 `"-PvoxyJarPath=D:/path/to/neo-voxy.jar"`，但这不会改变 IDEA 下一次导入。
3. 在 Gradle 面板执行 **Reload All Gradle Projects**。不需要手动加 Library、手动标记源码根或修改 `.iml`。更换 `libs/` 中的可选依赖后也要刷新。
4. 若仍标红，运行 `.\gradlew.bat compileVoxyJava compileVoxyTestJava`。提示找不到 jar，先核对路径；提示缺少 `SectionModelApi`，说明不是带扩展接口的构建。IR 还使用 Voxy 的渲染管线类，版本也须匹配。如果编译通过而 IDE 仍报错，检查最近一次 Gradle 同步是否成功、文件是否在 `voxy` / `voxyTest` 模块下。`main` 和 `shared` 不应能直接导入 `me.cortex.voxy`。

## 源码归属

包前缀是 `com.deepseasaltyfish.BeLodCompat`。每个目录只交给一个 Gradle 源集，后端依赖 `shared` 的产物，而不是再编译一遍它的源码。

| 源集 | 目录 | 包与职责 |
| --- | --- | --- |
| `shared` | `src/shared` | `config`、`detail`：双方 TOML、LT 读取、几何与快照编码、道床数据、共用资源包描述 |
| `shared`（可选） | `src/ir` | `ir.rail` 轨道、`ir.stock` 车辆、`ir.render` 公用渲染抽象 |
| `main` | `src/main` | `dh`：`DhCompat`、`chunk`、`detail`、`mixin`、`util`，含 DH 元数据与 Mixin 清单 |
| `main`（可选） | `src/dhIr`、`src/dhIris` | `dh.ir`：DH 渲染事件、过渡桥接、Iris 适配 |
| `voxy` | `src/voxy` | `voxy`：`VoxyCompat`、`detail` 提供者、`mixin`，含客户端元数据与 Mixin 清单 |
| `voxy`（可选） | `src/voxyIr` | `voxy.ir`：IR 数据采集、Voxy 绘制与着色器 |
| `sharedTest`、`dhTest`、`voxyTest` | 同名 `src/` 目录；`src/irTest` 按需加入 `sharedTest` | 独立 Java 测试程序，不进入发行包 |

`main` 保留 NeoGradle 默认源集名，方便原有的 `runClient`、`runServer`、`jar` 和 CI 沿用。开发运行时把 `main` 或 `voxy` 与 `shared` 合为同一个模组，IDEA 的主模块也随启动项切换。测试使用 `JavaExec`，不需要启动游戏或下载游戏音效、语言等资源；构建本身仍需 Gradle 和编译依赖。

## 可选依赖和验证

- `libs/` 中放 1.21.1 NeoForge 的 Immersive Railroading、UniversalModCore 和 TrackAPI，各留一套兼容版本。IR 需要 `TrackSingleGeometrySegment` 与 `VehicleData$Motion`。默认看到带这两个类的 IR 就启用轨道和车辆；`-PrailCompat=true` 要求完整依赖，`-PrailCompat=false` 明确不编入。后者保留 DH 的 NBT 道床，不含 Neo Voxy 的 IR 注册。
- DH 的可选 Iris 绘制还需要 `libs/iris-neoforge-1.8.14-beta.1+mc1.21.1.jar`。Voxy 的 Iris 路径通过 Voxy 管线适配，不直接依赖这个 Iris jar。
- 两个客户端默认从 `libs/` 取本地测试模组。`runVoxyClient` 使用与编译相同的 `voxyJarPath`，并需要 `libs/sodium-neoforge-0.8.13-beta.1+mc1.21.1.jar`。`-PlocalDetailMods=false` 下 DH 改用远端 Sodium/Iris 组合，Voxy 仍使用本地 Sodium 0.8，不加载可选测试模组；这不是关闭编译时 IR 的选项。
- `configSmoke` 检查 TOML 默认值和迁移；`dhDetailSmoke`、`dhDetailDiagnosticsSmoke` 检查 DH 快照、SQLite、模型和调试颜色；`stockSmoke` 在启用 IR 时检查运动插值。`voxySmoke` 单独运行，验证 LT 面片和道床，可传 `-PvoxySamples=<样本文件>` 回放。`voxySmoke` 和 `dhDetailSmoke -PcheckLiveFormat=true` 需要 `libs/` 下的 LittleTiles、CreativeCore。它们都不能替代进游戏检查遮挡、光影和实际帧率。

后端说明：[DH](LT-DH-3.4.md) · [Neo Voxy](Neo-Voxy-LT.md) · [配置表](../README.md#configuration)
