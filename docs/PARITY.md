# 微时序与正确性

目标：**方块更新的可观察行为与 vanilla 逐条一致**。这里列出论证、测试和已知的非玩法差异。

## 1. 调度顺序

vanilla `CollectingNeighborUpdater` 的语义：

```text
addAndRun(update):
  running = count > 0
  tooMany = max >= 0 && count >= max
  count++
  if !tooMany:
    if running: addedThisLayer.add(update)
    else:       stack.push(update)
  if !running: runUpdates()

runUpdates():
  while stack or addedThisLayer:
    push addedThisLayer in reverse onto stack
    clear addedThisLayer
    next = stack.peek()
    notify debug listener
    while addedThisLayer empty:
      if !next.runNext(level):
        stack.pop()
        break
  finally:
    clear stack/added; count = 0
```

Rust `Engine` 逐项复刻：

| vanilla | Rust |
| --- | --- |
| `count` | `count` |
| `stack` (ArrayDeque push=addFirst) | `Vec` 尾部为栈顶 |
| `addedThisLayer` | `added: Vec` |
| `runNext` 返回 false 时 pop | Simple/Full/Shape 直接 pop |
| Multi 的 `idx` | `Pending::Multi.idx` |
| `finally` 清空 | `finish()` / `reset()` |

`random_schedules_match_the_vanilla_reference_model` 用 300 组随机初始更新、随机子更新、随机链式上限，对拍 Rust 引擎与 Rust 侧独立参考模型；比较每一步的输出 `(kind, pos, direction)`。

## 2. 一次回调一条记录

vanilla 的 `runNext` 执行 Java 方块行为，行为可能调用 `level.setBlock` / `neighborChanged`，从而向 `addedThisLayer` 追加更新。Rust 在 Java 回调返回前无法预知这些更新，因此：

- `step` 返回一条可执行记录后停止；
- Java 执行回调，期间新提交的记录进入 input buffer；
- 下一次 `step` 先摄入这些记录，再按 vanilla 规则合并 `added`。

不会把当前 Multi 的后续方向排到新增更新之前。

## 3. 随机数

唯一在调度层消耗 `level.getRandom()` 的是 `MultiNeighborUpdate` 的延迟 `initialOrientation`：

```java
if (features.contains(REDSTONE_EXPERIMENTS)) {
    if (this.orientation == null) {
        this.orientation = ExperimentalRedstoneUtils.initialOrientation(
            level, skip == null ? null : skip.getOpposite(), null);
    }
    orientation = this.orientation.withFront(direction);
}
```

关键点：

1. **只在需要时**初始化（`orientation == null` 且 feature 开启）；
2. **只初始化一次**（保存在 Multi 状态中，后续方向复用）；
3. **在 `level.getBlockState(neighborPos)` 之后**初始化（vanilla 顺序）。

Rust 用 `EXEC_MULTI_INIT` 把“第一个方向 + 初始化请求”交给 Java；Java 按上述顺序执行，并通过 `resolveMultiOrientation` 把 base orientation 交回 Rust。

测试：

- `multi_orientation_is_lazily_requested_when_experiments_are_on`
- `multi_orientation_is_not_requested_when_experiments_are_off`
- `multi_orientation_is_requested_even_when_all_neighbours_are_air`
- 随机对拍覆盖 experiments=false；experiments=true 的单测覆盖初始化/复用。

## 4. 空气跳过

跳过条件：section 已镜像且 `state.isAir()`。

为什么安全：

- `AirBlock` 继承 `Block`，没有覆写 `neighborChanged` 或 `updateShape`；
- `BlockBehaviour.BlockStateBase.neighborChanged` 默认空实现；
- `BlockBehaviour.BlockStateBase.updateShape` 默认返回原状态；
- `Block.updateOrDestroy` 在 `newState == blockState` 时不做任何事。

因此跳过空气回调：

- 不改变方块状态；
- 不触发 block entity、粒子、音效；
- 不消耗 `level.getRandom()`。

未知 section 不做任何假设，交给 Java。

## 5. No-op 方块更新

`skipNoopBlockUpdates` **默认关闭**（客户端环境曾观察到 state 镜像/跳过逻辑带来额外开销和兼容风险）。开启后只跳过满足以下条件的目标：

- `state.isAir()`；或
- 方块类及其父类没有覆写 `neighborChanged`（`neighborChanged` 是 `BlockBehaviour` 的空实现）；或
- 方块类及其父类没有覆写 `updateShape`（默认返回原状态）。

flags 表按全局 state id 索引，由 Java 反射构建；Rust 只做查表。真正的方法调用仍然走 Java，镜像状态不会替代 `getBlockState`。如果反射误判（例如其他 mod 给 `BlockBehaviour` 注入了全局 mixin），可能跳过本应执行的逻辑；此时关闭 `skipNoopBlockUpdates`。

测试：Rust 侧的 flags 逻辑、`/crythstboost selftest`，以及 31×31 红石线压力测试（开启后 `executed` 从约 813 万降到 585 万，`limitSkipped=0`）。

## 6. 链式上限

`maxChainedNeighborUpdates` 从 `CollectingNeighborUpdater` 的私有字段读取（accessor mixin），与 level 构造器传入值一致。`count` 的递增/丢弃/清零时机与 vanilla 相同。

唯一差异：vanilla 在达到上限时用 `LOGGER.error` 打印第一个被跳过的位置；当前版本只累计 `limitSkipped` 计数，不打印同样的日志。这不影响方块状态或时序。

## 7. Debug listener

- Simple/Full/Shape：Java 在执行前通知目标位置，与 vanilla 的 `forEachUpdatedPos` 一致。
- Multi：第一个方向执行前通知 `UPDATE_ORDER` 中除 skip 外的 6 个位置，与 vanilla 一致。
- 极端情况：一个 Multi 的所有邻居都是空气，Rust 在第一次方向之后直接跳过剩余方向；如果这是该 Multi 的第一次输出且 experiments 关闭，debug listener 可能没有被调用。vanilla 会调用一次。这只影响 F3 邻居更新调试广播，不影响方块状态、随机数或 tick 顺序。

## 8. 红石粉 7 源顺序与功率求解器

- **7 源顺序**：Rust `source_order` 复刻默认 `HashSet<BlockPos>` 的哈希/桶/插入顺序；`/crythstboost wiretest` 对 5000 个随机坐标与真实 Java `HashSet` 逐项比较，全部一致。
- **功率求解器**：Rust `WireGrid::solve` 用固定点迭代计算最终 wire power；`wiretest` 用独立 Java 参考实现随机对拍 500 个网格。
- **当前默认行为**：`nativeWireSourceOrder=false`；Rust 顺序实现只作为精确性对照/后续基础，因为实测 JNI + 数组开销略大于 Java `HashSet`。
- **未启用**：固定点求解器没有替换默认 evaluator 的逐导线传播；它的最终状态与测试一致，但不声称复刻 42 次 NC 回调的 micro-timing。要启用必须做逐回调序列对拍。

## 9. 实验：callback 级 wire cache

`nativeWireCallbackCache=true` 时，Rust 在调度阶段对目标为红石线的 `neighborChanged` 做 section 版本签名检查：

- 每次 `setBlock` 递增所在 section 版本；
- 导线的签名由周围 3×3×3 section 版本组成；
- 签名与上次回调相同 → 直接跳过整个 `neighborChanged`，连 `canSurvive`/target 计算都不进入；
- 签名变化才执行原版回调。

结果：`executed` 从 813 万降到 511 万（约 -37%），但 31×31 压力总耗时 47.12 vs 47.2 ms/toggle，变化很小；原因是剩余成本在非导线回调、信号查询和状态读取。默认关闭。

## 10. 实验：导线更新 epoch 缓存

`cacheWireUpdates` 在 `DefaultRedstoneWireEvaluator` 外再包一层：每个 section 维护版本号，导线缓存签名由周围 3×3×3 个 section 的版本组成；签名未变时直接使用缓存 target，不再调用 `getBlockSignal`/`getIncomingWireSignal`。

- 语义上只跳过“周围 section 无写入时的重复计算”，状态写入/7 源顺序/邻居通知与原版一致；
- 实测 31×31 红石线 200 tick：开启 48.36 ms/toggle，关闭 47.2 ms/toggle；27 个 section 版本查询 + 命中率低，反而略慢；
- 默认关闭。下一步应改成更精确/更低开销的依赖版本（位置级或 callback 级），而不是继续加 section 查询。

## 11. 实验：native 导线 target（状态镜像）

`nativeWireTarget=true` 时，Rust 用 section state 镜像 + state flags + wire power 表计算：

- 邻接方块都不是信号源时，`wire_target_full` 直接返回完整 target（block signal 视为 0）；
- 否则 Java 取 `getBlockSignal`，Rust 只算 `getIncomingWireSignal`；
- 未知 section、未知 conductor flag、信号源、实验性红石都回退 Java。

语义上 target 计算与原版一致；但实测 31×31 红石线 200 tick：native target 47.89 ms/toggle，baseline 47.2 ms/toggle，仍无收益。原因是 target 计算本身占比较小，主要成本仍是 42 次 NC 回调和逐导线传播；JNI 调用也可能抵消节省。默认关闭。

## 12. 实验：native 导线网络求解

`nativeWireNetwork=true` 时，`NativeWireNetworkEvaluator`（批量应用期间还通过 native `suppress_wire_callbacks` 抑制导线回调，只保留非导线回调）：

1. BFS 收集有界导线连通分量（最多 4096 根、32768 格）；
2. 快照 wire/conductor/other、block signal、当前 power；
3. Rust 固定点求解最终 power；
4. 先批量 `setBlock(flag 2)`，再按每根变化导线的 7 源精确顺序发出 `updateNeighborsAt`。

随机世界测试 `wireworldtest 50`：50 个随机 wire/stone/redstone-block 电路，native 与 vanilla **最终方块状态**全部一致。

31×31 红石线 200 tick 的批量 worklist（含 suppression）实测 **57.8 ms/toggle**，比 baseline 47.2 更慢：BFS/快照/批量 apply 的开销远大于省下的导线回调。默认关闭。

**限制**：批量应用改变了 vanilla 逐导线交错更新的 micro-timing；因此默认关闭，不能宣称与 vanilla 逐回调一致。默认 evaluator 仍是原版；要默认开启必须先做逐回调序列对拍。

## 13. 持久导线图（nativeWireGraph）

`nativeWireGraph=true` 时，`NativeWireGraphEvaluator` 只把导线位置入队，`WireGraphRuntime` 在外层邻居级联结束时统一 drain：

- Rust `WireGraph` 长期保存“位置 -> 当前功率”，dirty worklist 去重；
- 每次方块写入把 3×3×3 内可能受影响的导线入队；
- drain 用 section state 镜像计算 target，变化时返回 `(pos, power)`；
- Java 按原版 7 源 HashSet 顺序执行 `setBlock(flag 2)` + `updateNeighborsAt`；
- flush 期间**不抑制**导线 `neighborChanged`，因此 vanilla 仍然执行 `canSurvive`、shape 更新和失去支撑导线的删除。

修正过程：

- 早期版本在 flush 中 suppress 所有导线回调，只靠 graph 处理功率，导致无支撑导线不会像 vanilla 那样被删除，`wireworldtest` 在 `local=6,2,3` 首次暴露；
- 改为保留导线回调后，vanilla 的 support/shape 路径自然触发，100 个随机电路 × 8 次逐操作对拍全部一致；
- 依赖扫描从保守的 5×5×5 收紧到 3×3×3（覆盖 `getIncomingWireSignal` 的直接邻居和上/下二阶依赖）；
- Rust 热路径 map/set 改用 FxHash，避免 SipHash；
- `wireSourceOrder` 改为无堆分配的固定 7 项桶排序。

31×31 红石线、300 tick、同一服务端环境下的重复测试：

| 配置 | 平均耗时 |
| --- | ---: |
| `nativeWireGraph=false` | 约 48.0–48.1 ms/toggle |
| `nativeWireGraph=true` | 约 44.1–45.3 ms/toggle |

约 -6% 到 -8%。默认开启。

**限制**：自动测试比较的是每次操作后的完整方块状态，不是逐回调 trace；但 graph 只替代目标功率计算，support/shape/非导线回调仍走 vanilla，因此没有改变回调顺序或随机数使用。

## 14. 可选计划刻 next-index

`nativeScheduledTicks` 只替换 `LevelTicks.sortContainersToTick` 的候选集合扫描，不替换：

- `LevelChunkTicks` 的优先队列；
- `ScheduledTick.INTRA_TICK_DRAIN_ORDER`；
- `subTickOrder` 分配；
- `drainContainers` / `rescheduleLeftoverContainers`。

因此最终执行顺序不变。需要证明的是“候选集合完全相同”：

- 每个 `nextTickForContainer` 的写入/删除都有对应 hook（`addContainer`、`removeContainer`、`updateContainerScheduling`、`clearArea`、`sortContainersToTick`）；
- 堆使用惰性删除，`beginDue` 用权威 map 校验，过期条目丢弃；
- 非 tickable 的到期 chunk 原值重新入堆，留给下一 tick；
- `beginDue` 是快照，处理期间新调度的条目不会在本 tick 被提前看到。

`containersToTick` 插入顺序不同，但 `CONTAINER_DRAIN_ORDER` 由 `priority` 和全局唯一 `subTickOrder` 决定，每次取出的最小值唯一，drain 顺序不变。

默认关闭；在计划刻对拍套件完成前不要默认开启。

## 15. 端到端自测

`/crythstboost selftest`：

1. 在 `(10000,100,10000)` 用 native 构建确定性红石线电路；
2. 临时卸载 native，恢复到 vanilla；
3. 在 `(10000,100,10040)` 用同样的操作构建；
4. 逐格比较 8×4×6 区域内的 `Block.getId(BlockState)`；
5. 重新安装 native。

覆盖：方向顺序、shape 更新、section 空气镜像、记录布局、JNI 往返、重装路径。

这不是完整的 tick-by-tick trace，但能在真实服务端上捕获绝大多数集成回归。

## 16. 已知非玩法差异

1. 上述 debug listener 的全空气 Multi 极端情况；
2. 达到链式上限时没有打印同样的 error 日志；
3. 空气回调不再产生 Java 栈帧，因此 profiler 的调用计数会低于 vanilla（这是优化的目的）；
4. `selftest` 会临时切换 updater，期间其他区块也使用 vanilla；命令是诊断用途，不建议在高峰期运行。
