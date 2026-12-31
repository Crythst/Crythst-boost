# Crythst Boost

**Crythst Boost** 是面向 **Minecraft / Fabric 26.4.1** 的性能模组：服务端把**方块更新调度层**用 Rust 原生实现，客户端提供方块实体/展示实体/文字/粒子等提取与渲染优化；两边都保留原版行为/渲染回退路径。

- 模组 ID：`crythst_boost`
- 包名：`io.mikaple.crythst.boost`
- 运行环境：Java 25、Fabric Loader 0.20.1+、Fabric API 0.169.5+26.4.1
- 平台：Windows / macOS / Linux（x86_64、arm64）、Android（arm64-v8a、armeabi-v7a、x86、x86_64）
- 许可证：MIT

> 目标不是重写所有方块逻辑，而是把**邻居更新/形状更新的队列、顺序、层叠和空气快速路径**搬到 native。原版（以及模组注册的）方块 `neighborChanged` / `updateShape` 仍然在 Java 中执行，因此行为与模组兼容。
>
> 默认开启的 `skipAirUpdates` 只跳过**可证明无副作用**的空气更新：`AirBlock` 没有覆写 `neighborChanged` / `updateShape`，`updateOrDestroy` 在状态相同时也直接返回。它不会改变更新顺序、不会消耗 `level.getRandom()`。

## 它做了什么

原版 `CollectingNeighborUpdater` 在每次方块变化时维护一个“栈 + 当前层新增列表”：

1. 方块更新入栈；
2. 逐个执行邻居回调；
3. 回调中产生的新更新进入当前层，当前层清空后才继续下层；
4. 有链式更新上限。

Crythst Boost 把这套调度搬进 Rust：

- Rust 维护与 `CollectingNeighborUpdater` 完全相同的栈/层语义；
- Java 只负责把 4 种入口（`shapeUpdate`、`neighborChanged` 两种重载、`updateNeighborsAtExceptFromFacing`）写成 96 字节的定长 record；
- Rust 返回“下一条要执行的 record”，Java 调用 `NeighborUpdater.executeUpdate` / `executeShapeUpdate`；
- 每个 section 的“是否空气”位图和方块 state id 按需镜像到 Rust；空气位置直接跳过，不进入 Java；
- Java 用反射构建一份 state flags：`neighborChanged`/`updateShape` 为默认空实现的方块（石头、泥土、玻璃等）直接跳过，不进入 Java；
- 所有记录通过一个 direct `ByteBuffer` 传递，避免逐条 JNI 对象分配。

因此：

- **更新顺序、层叠、方向顺序、链式上限**与 vanilla 一致；
- **随机数顺序**与 vanilla 一致，包括 `MultiNeighborUpdate` 的延迟 `Orientation` 初始化；
- **mod 方块行为**仍然走 Java，不需要为每个 mod 写 native 适配；
- 大量红石/流体场景中，空气邻居更新不再产生 Java 调用；
- 客户端可对普通方块实体做距离/视锥剔除，并可选地跳过远处方块实体动画 tick。

## 不做什么（v0.1）

以下子系统仍由 vanilla 负责，以保证微时序完全一致：

- 方块实体 tick（客户端可选 64 格距离剔除）；
- 随机刻；
- 方块行为本身的 native 重写（红石线、比较器、活塞等仍调用 Java）。

计划刻 `LevelTicks` 提供一个**默认关闭**的实验加速：`nativeScheduledTicks` 只把“哪些 chunk 的 next tick 已到期”的 O(chunks) 扫描换成 Rust 最小堆，`LevelChunkTicks` 仍然是计划刻的权威来源，最终 `priority`/`subTickOrder` 顺序和持久化都不变。默认关闭，待计划刻对拍套件完整后再默认开启。

这些是后续路线图，不以“半原生”实现换取行为差异。

## 构建

### 只构建当前平台

需要 Rust stable（本项目验证于 1.95）和 JDK 25：

```sh
./glasew build
```

`./glasew` 与 `./gradlew` 等价，项目内自带 `gradle/glasew/glasew` 二进制。构建会：

1. `cargo build --release -p crythst-boost-jni`；
2. 把 `libcrythst_boost.so` / `.dll` / `.dylib` 放到 `build/generated/native-resources/native/<os>/<arch>/`；
3. 打包进 mod jar。

产物：`build/libs/crythst-boost-26.4.1-0.1.0.jar`。

如果只想编译 Java 侧（例如 CI 已经提供 `native/prebuilt`）：

```sh
./glasew build -PskipRust=true
```

默认产物是 `"environment": "*"`，客户端和专用服务器都会加载。这样单机和客户端集成服务器可以直接测试，专用服务器也能正常使用：

```sh
./glasew build
```

如果只想构建**专用服务器** jar：

```sh
./glasew build -Pmod_environment=server
```

把 jar 放进对应实例的 `mods/`。连接远程服务器时客户端侧不会生效，远程服务器仍然需要自己安装。

### 交叉编译 / 全平台

`native/build-targets.sh` 把产物复制到 `native/prebuilt/<os>/<arch>/`，构建脚本会自动收集：

```sh
cd native
./build-targets.sh --all
```

或指定 target：

```sh
./build-targets.sh x86_64-unknown-linux-gnu aarch64-linux-android
```

环境要求：

| 目标 | 要求 |
| --- | --- |
| Linux x86_64 / arm64 | `cross`（Docker）或本机工具链 |
| Windows x86_64 | Windows 原生，或 Linux 上的 `cross` |
| macOS x86_64 / arm64 | 必须在 macOS runner 上构建（Apple SDK） |
| Android | `ANDROID_NDK_HOME` 或 `ANDROID_HOME/ndk/<version>`，NDK r27+ |

GitHub Actions 工作流 `.github/workflows/build.yml` 会构建全部桌面/Android 目标并打包最终 jar。

## 配置

首次启动生成 `config/crythst-boost.json`：

```json
{
  "enabled": true,
  "nativeEngine": true,
  "nativeScheduledTicks": false,
  "skipAirUpdates": true,
  "skipNoopBlockUpdates": false,
  "nativeWireSourceOrder": false,
  "nativeWireNetwork": false,
  "cacheWireUpdates": false,
  "nativeWireTarget": false,
  "nativeWireCallbackCache": false,
  "nativeWireGraph": false,
  "allowExperimentalWireGraph": false,
  "maxChainedUpdatesOverride": -1,
  "logEngineErrors": true,
  "debugStats": false,
  "prewarmCrythstRegions": true,
  "clientBlockEntityCulling": true,
  "clientBlockEntityMaxDistance": 48,
  "clientBlockEntityFrustumCulling": true,
  "clientBlockEntityStateCache": true,
  "clientBlockEntityStateCacheMillis": 2000,
  "clientBlockEntityTypeBatching": true,
  "clientGlobalBlockEntityMaxDistance": 0,
  "clientBlockEntityTickDistance": 64,
  "clientEntityCulling": true,
  "clientEntityMaxDistance": 0,
  "clientItemEntityMaxDistance": 32,
  "clientExperienceOrbMaxDistance": 16,
  "clientProjectileMaxDistance": 48,
  "clientEntityTickDistance": 96,
  "clientSkipStaticDisplayEntityTicks": true,
  "clientDisplayModelCache": true,
  "clientBlockModelFaceCull": true,
  "clientDisplayGroupBake": true,
  "clientDisplayGroupBakeMinMembers": 2,
  "clientDisplayGroupGpuBuffers": true,
  "clientTextCache": true,
  "clientParticleOptimizations": true,
  "clientTextCacheSize": 2048,
  "clientTextCacheGlyphBudget": 32768,
  "clientNameTagMaxDistance": 48,
  "clientSignMaxDistance": 0,
  "clientSignMaxCount": 1024,
  "clientTextGpuTransform": false,
  "clientModelGpuTransform": false,
  "clientAutoGpuTransform": false
}
```

| 字段 | 说明 |
| --- | --- |
| `enabled` | 总开关；关闭后所有维度保持 vanilla 更新器 |
| `nativeEngine` | 是否使用 Rust 引擎；用于 A/B |
| `nativeScheduledTicks` | 实验：用 native 最小堆替代 `LevelTicks` 的 O(chunks) 扫描（默认关） |
| `skipAirUpdates` | 跳过可证明无副作用的空气更新（默认开） |
| `skipNoopBlockUpdates` | 跳过 `neighborChanged`/`updateShape` 为默认空实现的方块更新（默认关；客户端/全局 mixin 兼容性考虑，确认服务端环境后再开） |
| `nativeWireSourceOrder` | 用 Rust 精确复刻红石粉 7 个二阶更新源的 JDK HashSet 顺序；默认关（实测 JNI/数组开销略大于 Java HashSet） |
| `nativeWireNetwork` | 实验：Rust 求解有界导线网络并批量应用功率；最终状态随机对拍通过，但不保证逐回调 micro-timing，默认关 |
| `cacheWireUpdates` | 实验：同一导线在无方块写入时跳过重复功率计算；实测 31×31 红石线几乎无收益，默认关 |
| `nativeWireTarget` | 实验：用 native section 状态镜像计算 redstone wire target；未知 section/信号源回退 Java，实测当前压力场景无收益，默认关 |
| `nativeWireCallbackCache` | 实验：section 未变化时连导线 `neighborChanged` 整个回调都跳过；executed 降约 37%，但 31×31 压力总耗时变化很小，默认关 |
| `nativeWireGraph` | 实验：持久导线图 + 级联末尾批量 flush；导线功率由 Rust 计算。简单 lever→wire→lamp 用例仍可能让导线保持 power 0，**默认关闭**；关闭后 native 邻居引擎仍正常工作 |
| `allowExperimentalWireGraph` | 显式允许实验性导线图。没有此开关时，即使旧配置里 `nativeWireGraph=true` 也会被强制关闭 |
| `maxChainedUpdatesOverride` | `-1` 使用 Minecraft 传入的链式上限；不建议改 |
| `logEngineErrors` | native 失败时是否打印堆栈 |
| `debugStats` | `/crythstboost status` 显示更多计数 |
| `prewarmCrythstRegions` | Crythst 区域激活时预热 section 空气镜像 |
| `clientBlockEntityCulling` | 客户端方块实体额外剔除总开关（默认开） |
| `clientBlockEntityMaxDistance` | 普通方块实体硬距离上限，单位方块；`0` 关闭（默认 48） |
| `clientBlockEntityFrustumCulling` | 普通方块实体逐实体视锥剔除（默认开，带 2 格安全边距） |
| `clientBlockEntityStateCache` | 静态方块实体 render state 缓存（告示牌、旗帜、头颅、花盆、书架等，默认开） |
| `clientBlockEntityStateCacheMillis` | 缓存最长存活时间，毫秒；数据变更会立即失效（默认 2000） |
| `clientBlockEntityTypeBatching` | 提交前按方块实体类型分组，改善 renderer/type 局部性；26.4.1 本身已按 RenderType 合批（默认开） |
| `clientGlobalBlockEntityMaxDistance` | 全局渲染方块实体（信标光束、末地传送门等）距离上限；`0` 保持 vanilla（默认 0） |
| `clientBlockEntityTickDistance` | 超过该距离不 tick 客户端方块实体；`0` 保持 vanilla（默认 64，信标/潮涌核心/末地折跃门除外） |
| `clientEntityCulling` | 客户端实体额外距离剔除总开关（默认开；玩家永不剔除） |
| `clientEntityMaxDistance` | 所有非玩家实体的硬距离上限；`0` 保持 vanilla（默认 0） |
| `clientItemEntityMaxDistance` | 掉落物距离上限（默认 32） |
| `clientExperienceOrbMaxDistance` | 经验球距离上限（默认 16） |
| `clientProjectileMaxDistance` | 箭/投掷物等弹射物距离上限（默认 48） |
| `clientEntityTickDistance` | 超过该距离不 tick 客户端实体动画/插值；`0` 保持 vanilla（默认 96） |
| `clientTextCache` | 缓存重复文本的 `Font.prepareText` 布局/字形列表，覆盖世界文本和 HUD/聊天/界面文本（默认开） |
| `clientTextCacheSize` | 文本缓存最大条目数，运行时钳制到 1..8192，超限按 LRU 淘汰（默认 2048；关闭缓存请用 `clientTextCache=false`） |
| `clientTextCacheGlyphBudget` | 文本缓存总 glyph 预算，运行时钳制到 1..1000000；用于限制缓存内存（默认 32768） |
| `clientNameTagMaxDistance` | 实验：跳过该距离外的实体 name tag 提交，单位方块；玩家永不剔除，`0` 保持 vanilla（默认 48） |
| `clientSignMaxDistance` | 告示牌/悬挂告示牌专用距离上限；`0` 不额外限制（默认 0） |
| `clientDisplayGroupBake` | 把静止 Axiom 骑乘树中的 FIXED block/item display 烘焙成组局部网格，包括头颅 special model（Skull/PlayerHead 模型缓存后按成员局部矩阵烘焙）；不同玩家头颅皮肤会合入共享 RGBA atlas，减少每皮肤一个 RenderType 的 draw call；独立静态 block/item display 缓存提取结果；每 RenderType 每帧只提交一次，组根仍走 vanilla，已烘焙成员跳过逐实体可见性/提取/提交。默认开 |
| `clientDisplayGroupBakeMinMembers` | 组至少包含多少个成员才尝试烘焙（默认 2） |
| `clientDisplayGroupGpuBuffers` | 把烘焙组顶点/索引常驻 GPU buffer，用自定义 entity 兼容管线按组模型矩阵绘制，不再每帧 CPU replay 到 staged vertex buffer；不支持的 RenderType 自动回退 staged 路径。默认开 |
| `clientDisplayModelCache` | 复用 block display 未变化方块状态的已解析模型（并读取 Fabric `MutableMesh`），避免每帧 `BlockModelResolver.update`；默认开 |
| `clientBlockModelFaceCull` | 剔除 baked block model 中位置完全重合、朝向相反且两边都带显式 `cullface` 的内部面，缓解大量 cube 堆叠模型；没有 `cullface` 的面永不删除。默认开 |
| `clientSkipStaticDisplayEntityTicks` | 跳过完全静止的展示实体 tick（无待处理更新、无插值）；默认开，精细模型场景减少每 tick 开销 |
| `clientParticleOptimizations` | CPU 侧粒子优化：提取阶段数组快照迭代、复用 facing quaternion、缓存 layer storage；不改变粒子 tick/生命周期/绘制方式。默认开 |
| `clientSignMaxCount` | 每帧最多提取/提交的告示牌文字数量，提取前按距离保留最近的一批；空白告示牌直接跳过；告示牌板子属于地形，不受影响；`0` 关闭（默认 1024） |
| `clientTextGpuTransform` | 实验：Vulkan-only，把 HUD/界面文本和告示牌等世界文本 glyph 的位置矩阵从 CPU 移到 GPU compute，在 staged vertex buffer 上原地变换；使用 timeline semaphore 非阻塞同步，OpenGL/其他后端自动回退 vanilla；GPU 瓶颈场景可能负优化，默认关闭 |
| `clientModelGpuTransform` | 实验：Vulkan-only，把 `ModelFeatureRenderer` 和 `BlockModelFeatureRenderer` 提交的世界模型位置/法线矩阵从 CPU 移到 GPU compute，在 staged world vertex buffer 上原地变换；非阻塞同步；排序型半透明 draw 自动回退 CPU，默认关闭 |
| `clientAutoGpuTransform` | 实验：周期性 A/B 测量 GPU 变换开/关的帧时间并自动选择更快的一项，结果持久化；场景变化时可能误判，默认关闭 |

文本缓存使用不可变内容快照（每个 glyph 的 codepoint、Style 和位置）作为 key，而不是 `FormattedCharSequence` 对象身份，因此可变组件内容变化后不会命中旧布局。单条文本最多缓存 1024 个 glyph，超长或 `obfuscated` 文本直接走 vanilla；字体 provider 变化（Force Unicode/日语选项）、资源包重载和断开连接时都会清空缓存。由于每次调用需要遍历一次文本生成/比较快照，长文本会多一次 O(glyphs) 成本；单条超长文本不缓存。

## 客户端渲染优化

客户端额外提供：

- 普通方块实体的距离上限和逐实体视锥剔除；完全没有静态模型、只能靠 BER 渲染的方块（箱子、潜影盒、床、旗帜等）不受硬距离上限影响；
- 静态方块实体 render state 缓存（告示牌、旗帜、头颅、陶罐、书架等）和提交前类型分组；
- 掉落物/经验球/弹射物和可选全局实体距离剔除；远处方块实体与实体的客户端 tick 剔除；
- 展示实体组烘焙：静止 Axiom 骑乘树中的不透明 FIXED block display 合并为组局部网格，按 RenderType 每帧重放一次；组根仍走 vanilla，已烘焙成员跳过逐实体可见性/提取/提交；replay 缓存旋转/法线矩阵，每帧只叠加平移；
- 单展示实体提取缓存：独立静态 `BlockDisplay` 复用首次提取的 render state，仍走原版 submit，不重复绘制；
- 方块模型内部面剔除：在 `QuadCollection` 层删除位置完全重合、朝向相反且两边都带显式 `cullface` 的面；无 `cullface` 的面（铁链、玻璃板、脚手架薄板等）永不删除；
- 文字渲染：修复每个 glyph 都新建 draw 的 O(n²) 问题、文本缓存快照哈希预计算、告示牌预算无意义时跳过扫描；
- 粒子 CPU 优化：提取阶段数组快照迭代、facing quaternion 复用、layer storage 缓存；不改粒子 tick、生命周期或绘制方式；
- 重复文本的 `Font.prepareText` 布局/字形列表缓存；
- 远处实体 name tag 的距离剔除（玩家除外）；
- 可选 Vulkan GUI/HUD 文本、世界模型 GPU 变换（`clientTextGpuTransform` / `clientModelGpuTransform`，默认关闭）；`clientAutoGpuTransform` 自动 A/B 默认也关闭。

信标光束、末地传送门等全局渲染实体默认保持 vanilla；玩家、玩家载具和乘客不会被实体剔除。详见 [docs/CLIENT.md](docs/CLIENT.md)。

## 命令

需要管理员权限（`LEVEL_GAMEMASTERS`）：

```text
/crythstboost status               # 配置、native 加载状态、每个维度引擎状态
/crythstboost stats                # 聚合计数
/crythstboost selftest             # 同一红石电路分别用 native / vanilla 构建并逐格比较
/crythstboost wiretest [cases]     # 随机校验 Rust 7 源顺序和导线功率求解器
/crythstboost wireworldtest [cases] # 随机世界电路：native 网络求解 vs vanilla 最终状态
/crythstboost reload               # 重新读取配置并重装所有 level 引擎
/crythstboost on|off               # 运行时开关
```

`stats` 里的关键字段：

- `pushes`：进入 native 的更新记录数；
- `executed`：返回给 Java 的可执行记录数；
- `airSkipped`：Rust 直接判定为空气并跳过的更新数（不产生 Java 调用）；
- `noopSkipped`：目标方块的 `neighborChanged`/`updateShape` 是默认空实现而跳过的更新数；
- `wiretest`：随机位置逐项比较 Rust 顺序与真实 `HashSet<BlockPos>`，并用独立 Java 参考实现随机对拍 Rust 功率求解器；
- `limitSkipped`：被链式上限丢弃的更新数；
- `maxDepth`：调度栈最大深度；
- `sections`：已镜像的 16³ section 数；
- `unknownSections`：镜像未知、因此保守交给 Java 的空气判断次数；
- `scheduledTickIndexes`：已挂载的 native 计划刻索引数量（每个维度 block + fluid 各一个）。

## 正确性

详细论证见 [docs/PARITY.md](docs/PARITY.md)。要点：

1. **顺序**：Rust 复刻 `CollectingNeighborUpdater` 的 `stack` / `addedThisLayer` / `count` 语义，随机调度对拍测试覆盖 300 组随机序列。
2. **随机数**：`MultiNeighborUpdate` 的 `ExperimentalRedstoneUtils.initialOrientation` 只在 vanilla 会调用的同一逻辑点调用一次；Rust 用 `EXEC_MULTI_INIT` 请求 Java 初始化，然后继续同一方向。
3. **空气跳过**：只跳过 `state.isAir()` 的位置；`AirBlock` 没有覆写 `neighborChanged` / `updateShape`，`Block.updateOrDestroy` 在同状态时无操作。
4. **未知 section**：不猜，直接执行 Java，保证 chunk 未加载/未镜像时不会漏更新。
5. **链式上限**：与 vanilla 使用同一个 `maxChainedNeighborUpdates`。
6. **Debug listener**：普通更新按 vanilla 位置通知；`MultiNeighborUpdate` 在第一次方向执行前通知全部 6 个位置。全空气且无任何输出的极端情况只影响调试广播，不影响方块状态。

`/crythstboost selftest` 会在服务端跑一个确定性红石线电路，分别用 native 和 vanilla 构建并逐格比较。

## 新架构方向

`docs/WIRE-GRAPH.md` 记录了从“每次 BFS + 快照 + 批量 apply”切换到**持久导线图 + 增量 worklist** 的迁移方案。当前 `WireGraph`、Engine feed/drain、Java flush executor 均已接入；逐操作随机对拍通过，31×31 红石线压力测试相对关闭 graph 约有 6–8% 的平均耗时下降。

## Crythst 区域 tick 耦合

Crythst 正在实现 `WorldRegion` / 区域 tick。Crythst Boost 暴露了：

- `io.mikaple.crythst.boost.api.CrythstBoostApi.ensureRegion(...)`：预热某个区域的 section 空气镜像；
- `io.mikaple.crythst.boost.api.CrythstRegionCompat.prewarm(ServerLevel, WorldRegion)`：通过反射读取 `WorldRegion`，不新增编译依赖；
- `CrythstBoostApi.engine(ServerLevel)`：取得该维度的 native 引擎。

区域 tick 服务在激活 region 时调用 `ensureRegion` / `prewarm` 即可；邻居更新本身已经由 level 上的 native updater 接管，不需要额外接线。详见 [docs/COUPLING-CRYTHST.md](docs/COUPLING-CRYTHST.md)。

## 架构

```text
Java server thread
  ServerLevel.neighborUpdater
    = NativeCollectingNeighborUpdater
        | submit 96-byte record
        v
  direct ByteBuffer (input)
        |
        | JNI step(input, count, output)
        v
  Rust Engine
    - vanilla stack / addedThisLayer / count
    - section air bitmaps
    - Multi orientation request
        |
        | one executable record
        v
  NativeEngine.execute()
    - NeighborUpdater.executeUpdate / executeShapeUpdate
    - Multi lazy orientation init
```

更多细节见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## 目录

```text
src/main/java/io/mikaple/crythst/boost/
  nativebridge/     JNI 桥、记录布局、section 镜像、引擎封装
  mixin/            Level/ServerLevel/LevelChunk 注入
  api/              公开 API 与 Crythst 反射耦合
  BoostServer.java  每维度引擎生命周期
  ParitySelfTest    native/vanilla 确定性对拍
native/
  crates/boost-core 纯 Rust 调度引擎与测试
  crates/boost-jni  JNI 边界
  build-targets.sh  交叉编译与 prebuilt 收集
docs/               架构、正确性、Crythst 耦合
```

## 许可

MIT；详见 [LICENSE](LICENSE) 与 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。
