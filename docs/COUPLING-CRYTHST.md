# 与 Crythst 区域 tick 耦合

Crythst 正在实现 `WorldRegion` / `RegionTickSettings` / 区域 tick 服务。Crythst Boost 不复制这套逻辑，只提供两个明确的接入点。

## 1. 现有 Crythst API

Crythst 现有（或规划中）：

- `io.mikaple.crythst.api.world.WorldRegion`
  - `dimension()`
  - `bounds()`
  - `enabled()`
  - `tickSettings()`
- `RegionBounds`
  - `west()`, `north()`, `east()`, `south()`, `minY()`, `maxY()`
  - `chunkMinX()`, `chunkMaxX()`, `chunkMinZ()`, `chunkMaxZ()`
- `RegionTickSettings`
  - `randomTicks`
  - `blockTicks`（预留）
  - `fluidTicks`（预留）
  - `blockEntityTicks`（预留）

Crythst 的文档明确说明：`blockTicks` / `fluidTicks` / `blockEntityTicks` 目前是 reserved，vanilla 仍然拥有 scheduled tick。Crythst Boost 在 v0.1 也**不接管 scheduled tick**，因此两者不会重复驱动。

## 2. 推荐接入点

区域 tick 服务在 region 激活、加载或第一次 tick 前调用：

```java
CrythstBoostApi.ensureRegion(
    level,
    bounds.west(), bounds.minY(), bounds.north(),
    bounds.east(), bounds.maxY(), bounds.south()
);
```

这会为区域覆盖的所有 **已加载** 16³ section 建立空气位图。之后该区域内的方块变化会自动走 native updater（因为 `ServerLevel.neighborUpdater` 已经被替换），不需要按 region 再分发。

如果不想直接依赖 Crythst 类型，用反射适配器：

```java
for (WorldRegion region : service.regions()) {
    CrythstRegionCompat.prewarm(level, region);
}
```

`CrythstRegionCompat` 只读取 `enabled()`、`dimension()`、`bounds()`，因此 Crythst 不需要成为 Crythst Boost 的编译依赖。

## 3. 生命周期建议

| 时机 | 调用 |
| --- | --- |
| region 创建 / 加载 | `ensureRegion(...)` 或 `prewarm(level, region)` |
| region 边界改变 | 对新旧边界的并集再次 `ensureRegion(...)` |
| region 删除 | 不需要显式清理；chunk unload 会移除 section，未移除的镜像只是缓存 |
| 世界卸载 | `BoostServer.shutdown()` 已由 `SERVER_STOPPING` 调用 |

## 4. 不要做什么

- 不要为 region 再创建一个 `NativeEngine`。引擎是 per-`ServerLevel` 的，region 共享同一个 updater；否则会出现两套调度栈。
- 不要在 region tick 中直接调用 Rust `step`。保持 Java 侧唯一的 `NativeCollectingNeighborUpdater` 入口。
- 不要把 `blockTicks` / `fluidTicks` 同时交给 Crythst region tick 和 vanilla `LevelTicks`。默认两者都不接管；开启 `nativeScheduledTicks` 后 Crythst Boost 也只替换 next-index 扫描，不接管 tick 执行或持久化。未来真正接管时必须二选一。

## 5. 可选：native scheduled tick next-index

`nativeScheduledTicks=true`（默认 false）时，Crythst Boost 已为每个 `LevelTicks` 挂一个 Rust 最小堆，只加速“哪些 chunk 的 next tick 到期”的扫描。`LevelChunkTicks` 仍是权威来源，最终顺序不变。

如果 Crythst 区域 tick 也要接管 `blockTicks` / `fluidTicks`，建议：

1. Crythst 的 `RegionTickSettings.blockTicks` 为 true 时，由 region 服务向 Crythst Boost 注册该 region 的 chunk 集合；
2. Crythst Boost 从 vanilla `LevelChunkTicks` 镜像 due tick 到 native 优先队列；
3. region tick 服务只负责决定“哪些 chunk 现在可 tick”，实际 `Block.tick` / `Fluid.tick` 仍由 Java 执行；
4. 持久化仍使用 `LevelChunkTicks.pack/unpack`，native 索引只做运行时加速。

这样既保留 Crythst 的区域边界，也不破坏 vanilla 的 scheduled tick 持久化与优先级顺序。
