# 架构

## 1. 分层

```text
Fabric server
  ServerLevel (vanilla)
    Level.neighborUpdater  <-- 被替换为 NativeCollectingNeighborUpdater
      NativeEngine (Java)
        NativeBridge (JNI)
          crythst_boost_core::Engine (Rust)
```

- `Level.neighborUpdater` 在 vanilla 中是 `protected final CollectingNeighborUpdater`。Mixin 通过 `@Shadow @Final @Mutable` 允许一次性替换。
- 客户端 `ClientLevel` 不安装（`ServerLevel` 构造器 TAIL 才调用 `BoostServer.install`）。
- 每个 `ServerLevel` 一个 Rust `Engine`，包括 Crythst 的辅助 void level。

## 2. 为什么替换 Updater，而不是 `@Overwrite`

`CollectingNeighborUpdater` 的 `NeighborUpdates` 是私有接口/私有 record；直接 `@Overwrite` 会与其他 mixin 冲突，也无法复用私有状态。

替换整个 updater 的好处：

- 只依赖公开构造函数和公开方法；
- 其他 mod 对 `CollectingNeighborUpdater` 的 mixin 仍然作用在父类上；
- native 失败时可以随时替换回 `new CollectingNeighborUpdater(level, maxChained)`。

`NativeCollectingNeighborUpdater` 继承 vanilla 类，并在 native 不可用时调用 `super`，因此回退路径不需要重新实现 Java 调度。

## 3. 记录布局

Java 与 Rust 共享 12 个 64 位字段，共 96 字节。所有字段都是 native-endian；Java 使用 `ByteBuffer.order(ByteOrder.nativeOrder())`。

| 字段 | 含义 |
| --- | --- |
| `kind` | 输入/输出类型 |
| `pos` | packed `BlockPos.asLong`（执行目标） |
| `aux_pos` | packed 辅助位置（shape 的邻居、multi 的 source） |
| `state_id` | `Block.getId(BlockState)` |
| `block_id` | `BuiltInRegistries.BLOCK.getId(Block)` |
| `orientation` | `Orientation.getIndex()`，`-1` 表示 null |
| `direction` | `NeighborUpdater.UPDATE_ORDER` 的下标 0..5，`-1` 表示 null |
| `update_flags` | shape flags；multi 的第一个方向标记 |
| `update_limit` | shape limit；multi 的 skip direction |
| `moved_by_piston` | full update 的 `movedByPiston` |
| `state_air` | full update 入队时捕获的状态是否空气 |
| `reserved` | 对齐/扩展 |

输入 kind：

- `KIND_SIMPLE`：`neighborChanged(pos, block, orientation)`；
- `KIND_FULL`：`neighborChanged(state, pos, block, orientation, moved)`；
- `KIND_MULTI`：`updateNeighborsAtExceptFromFacing(pos, block, skip, orientation)`；
- `KIND_SHAPE`：`shapeUpdate(direction, neighborState, pos, neighborPos, flags, limit)`。

输出 kind：

- `EXEC_SIMPLE`：Java 查 `getBlockState(pos)` 后执行 `executeUpdate`；
- `EXEC_FULL`：Java 用记录里的 `state_id` 执行；
- `EXEC_MULTI_INIT`：Java 执行 Multi 的第一个方向，并初始化 orientation；
- `EXEC_MULTI_DIR`：Java 执行 Multi 的后续方向；
- `EXEC_SHAPE`：Java 执行 `executeShapeUpdate`。

## 4. Rust 调度

Rust `Engine` 保存：

```text
max_chained: i32
skip_air: bool
redstone_experiments: bool
active: bool
count: i32
stack: Vec<Pending>
added: Vec<Pending>
sections: HashMap<SectionKey, SectionMask>
stats
```

`Pending` 是四种输入之一；`Multi` 额外保存：

```text
orientation: i32
orientation_pending: bool
debug_reported: bool
skip: i32
idx: u8
```

`push_record` 等价于 vanilla `addAndRun`：

```text
running = active || count > 0
too_many = max >= 0 && count >= max
count += 1
if too_many: 丢弃；如果原本空闲则 count = 0
else if running: added.push(update)
else: stack.push(update); active = true
```

`step` 等价于 vanilla `runUpdates` 的一次推进：

```text
if !active: return Idle
loop:
  if stack empty && added empty: reset count; active=false; return Idle
  while added not empty: stack.push(added.pop())
  top = stack.last()
  Simple/Full/Shape: pop; 检查空气; 返回执行记录或继续
  Multi: 如果有 pending orientation: 前进一个方向并返回 EXEC_MULTI_INIT
         否则前进一个方向; 检查空气; 返回 EXEC_MULTI_DIR 或继续
```

注意 `added.pop()` + `stack.push()` 的顺序：vanilla 对 `ArrayDeque` 的 `push` 是 addFirst，对 `addedThisLayer` 逆序迭代；Rust 用 Vec 尾部作为栈顶，因此从 `added` 尾部弹出再压栈，得到的顺序等价。

## 5. 微时序关键点

### 5.1 一次 step 只返回一个 Java 回调

vanilla 的 `runNext` 可能产生新的 `addedThisLayer`。在 Java 回调返回之前，Rust 无法知道会新增什么，因此 `step` 在返回一个可执行记录后立即停止。Java 执行回调时产生的记录写入 input buffer，下一次 `step` 先摄入，再按 vanilla 的“先处理当前层新增”规则继续。

这保证：

- 新更新一定在当前 Multi 的下一个方向之前处理；
- 不会出现“提前执行后续记录”的重排。

### 5.2 Multi orientation 的延迟初始化

vanilla `MultiNeighborUpdate.runNext`：

```java
BlockPos neighborPos = sourcePos.relative(direction);
BlockState state = level.getBlockState(neighborPos);
Orientation orientation = null;
if (level.enabledFeatures().contains(FeatureFlags.REDSTONE_EXPERIMENTS)) {
    if (this.orientation == null) {
        this.orientation = ExperimentalRedstoneUtils.initialOrientation(
            level, skip == null ? null : skip.getOpposite(), null);
    }
    orientation = this.orientation.withFront(direction);
}
NeighborUpdater.executeUpdate(level, state, neighborPos, sourceBlock, orientation, false);
```

`initialOrientation` 内部调用 `Orientation.random(level.getRandom())`，**会消耗随机数**。因此不能：

- 在入队时提前算；
- 每个方向各算一次；
- 在 `getBlockState` 之前算。

Rust 的协议：

1. 第一次遇到需要初始化的 Multi，Rust 前进一个方向并返回 `EXEC_MULTI_INIT`，同时保留 `orientation_pending=true`；
2. Java 严格按照 vanilla 顺序执行：
   - `notifyDebugMulti`（vanilla debug listener 在 `runNext` 之前）；
   - `level.getBlockState(neighborPos)`；
   - `ExperimentalRedstoneUtils.initialOrientation(...)`；
   - `NativeBridge.resolveMultiOrientation(handle, index)`；
   - `executeUpdate(..., base.withFront(direction), false)`；
3. Rust 记录 base orientation，后续方向只做 `withFront`。

这样随机数消费次数和位置都与 vanilla 一致。

### 5.3 空气跳过

只有 `state.isAir()` 的位置会被跳过：

- `AirBlock` 没有覆写 `neighborChanged`（默认空方法）和 `updateShape`（返回自身）；
- `Block.updateOrDestroy` 在 `newState == blockState` 时直接返回。

因此跳过空气回调不会改变方块状态、不会消耗随机数、不会触发 block entity 或粒子。

未知 section（未加载、未镜像、chunk 已卸载）**不会跳过**，直接交给 Java 保守执行。

### 5.4 链式上限

Rust 的 `count` 与 vanilla 相同：每次入队 +1，整轮 cascade 结束后归零。`maxChainedNeighborUpdates` 来自 level 构造器（通过 accessor mixin 读取），默认不覆盖。

## 6. Section 镜像：空气位图 + 状态 ID

`SectionMirror` 为每个 16³ section 维护：

- 4096 bit 空气位图（64 个 `long`）；
- 4096 个全局 `Block.getId(state)` 状态 ID。

首次需要某 section 时：

1. 用 `ServerChunkCache.getChunkNow` 非加载式读取；
2. 如果 `hasOnlyAir()`/`maybeHas(!isAir)` 为 false，填空气 state id；
3. 否则遍历 4096 格，同时写 bit 和 state id；
4. 通过 JNI 把位图和 state id 交给 Rust。

`LevelChunk.setBlockState` RETURN hook 读取**最终状态**，同时更新 bit 和 state id；chunk unload 时删除该 chunk 的所有 section。镜像只在 loaded chunk 上建立，因此不会为了优化而加载新区块。

Java 另外构建一张按全局 state id 索引的 flags 表：

- `AIR`：`state.isAir()`；
- `NEIGHBOR_NOOP`：方块类及其父类都没有声明 `neighborChanged`（即使用 `BlockBehaviour` 的默认空实现）；
- `SHAPE_NOOP`：没有声明 `updateShape`（默认返回原状态）。

Rust 只把这些 flags 用于**跳过可证明无副作用的回调**；真正的 `getBlockState`/`neighborChanged`/`updateShape` 调用仍然由 Java 执行。`skipNoopBlockUpdates=false` 可以完全关闭这一层。

> 注意：通过反射只能识别 Java 覆写，无法识别其他 mod 对 `BlockBehaviour` 注入的全局 mixin；装了这类 mixin 的服务器应关闭 `skipNoopBlockUpdates`。

## 7. 失败与回退

- `NativeBridge` 加载失败：`BoostServer.install` 不替换 updater，完全 vanilla。
- `step` 返回 `-1`、JNI 异常、未知记录：`NativeEngine.fail` 标记失败；当前 cascade 通过 `reset` 清理；后续调用 `NativeCollectingNeighborUpdater.submit*` 返回 false，走 `super`。
- 配置 `enabled=false`：`reload` 时卸载引擎并恢复 vanilla updater。

## 8. 红石粉：7 源顺序与功率求解器

TechMC 的红石粉章节指出：红石粉功率变化时，把 `{pos} ∪ pos.relative(Direction.values())` 放进默认 `HashSet`，再按它的迭代顺序对 7 个位置调用 `updateNeighborsAt`。7 个元素不会扩容，所以顺序由：

- `BlockPos.hashCode() = (y + z*31)*31 + x`
- JDK `HashMap` spread：`h ^ (h >>> 16)`
- 16 个 bucket 的索引 `& 15`
- 同 bucket 的插入顺序

共同决定。Rust `wire::source_order` 精确复刻这套规则；`/crythstboost wiretest` 会用真实 `HashSet<BlockPos>` 对 5000 个随机坐标逐项比较。

Rust 还实现了 `WireGrid::solve`：给定一个有界网格的 wire/conductor/other 类型、每个格子的 block signal 和当前 wire power，迭代到固定点，计算最终 wire power。

`nativeWireNetwork=true` 时，`NativeWireNetworkEvaluator` 会 BFS 收集有界导线连通分量、构建快照、调用 Rust 求解、批量应用功率，再按每根变化导线的 7 源顺序发邻居更新。它能通过随机世界电路的**最终状态**对拍，但批量应用改变了 vanilla 的逐回调 micro-timing，所以默认关闭；默认 evaluator 仍然逐导线更新，保持原版时序。

`nativeWireSourceOrder=true` 时，默认 evaluator 的 7 源顺序改用 Rust；实测该 JNI/数组开销略大于 Java HashSet，因此默认关闭，只作为精确性对照和后续优化的基础。

## 9. 可选：计划刻 next-index

`nativeScheduledTicks=true` 时，每个 `LevelTicks`（每维度 block + fluid 各一个）额外挂一个 Rust 最小堆：

```text
key = ChunkPos.pack
value = container.peek().triggerTick()
```

它只替换 `LevelTicks.sortContainersToTick` 中“遍历 `nextTickForContainer` 找到期 chunk”的 O(chunks) 扫描：

1. `NativeTickIndex.beginDue(currentTick)` 从堆中取出所有 `tick <= currentTick` 的快照；
2. Java 逐个按 vanilla 逻辑：
   - container 不存在 / peek 为空 → 从 map 移除；
   - peek 已晚于 currentTick → 更新 map 并重新入堆；
   - `tickCheck` 通过 → 从 map 移除并加入 `containersToTick`；
   - 不通过 → 保留 map，原值重新入堆；
3. `LevelChunkTicks` 仍然是计划刻的唯一权威来源；`priority` / `subTickOrder` / 持久化都在 Java。

同步点（mixin）：

- `addContainer` / `removeContainer`；
- `updateContainerScheduling`；
- `sortContainersToTick`；
- `clearArea`（重建索引）。

堆使用惰性删除：`put` 只更新 map 并压入新条目，旧条目在 `beginDue` 时用 map 校验并丢弃。`beginDue` 先做快照，因此 Java 处理过程中新 `put` 的条目留到下一次 tick，与 vanilla 的一次 map 遍历一致。

`containersToTick` 的插入顺序与 vanilla 不同，但 `CONTAINER_DRAIN_ORDER` 由 `ScheduledTick.INTRA_TICK_DRAIN_ORDER`（priority + 全局唯一 subTickOrder）决定，是全序；每次 poll 的最小值唯一，因此 drain 顺序不变。

## 10. 线程模型

所有入口都在 server thread：

- `ServerLevel` 构造；
- `LevelChunk.setBlockState`；
- `ServerChunkEvents.CHUNK_UNLOAD`；
- 命令执行；
- `ServerLifecycleEvents`。

Rust 引擎没有内部锁，也不跨线程共享。

## 11. 性能模型

每次方块变化：

- Java 写 96 字节到 direct buffer（若干 `putLong`）；
- 一次 JNI `step` 摄入当前 pending 记录，返回一条可执行记录；
- 如果目标 section 已知且为空气：Rust 内部连续跳过，不返回记录，Java 不分配 `BlockPos`、不查 chunk；
- 如果目标非空气：Java 分配一个 `BlockPos`（vanilla 也会分配）、执行原版回调。

主要收益来自：

1. 空气邻居更新不再进入 Java；
2. 队列/层叠/方向遍历不再使用 `BlockPos.relative` + `ArrayDeque` + 私有 record 分配；
3. 大 section 镜像一次建立，后续 O(1) 查询。

成本：

1. 每条非空气更新一次 JNI 往返；
2. section 首次镜像的 4096 次读取。

因此收益与“空气更新占比”正相关；红石/流体/大型自动化场景通常占比很高。
