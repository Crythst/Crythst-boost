# 新架构：持久导线图 + 增量 worklist

## 为什么换

前几轮实验的共同问题：

- 每次导线更新 BFS + 整盒快照，复杂度 O(volume)；
- 批量 apply 改变 vanilla 逐回调时序；
- 单纯 cache 命中率低，且不能减少 42 次 NC 回调的实质工作。

真正可行的方向是**长期存在的 native 导线图**，只处理受影响节点：

```text
方块写入
  -> 更新 section state 镜像
  -> 只把受影响的导线标脏
  -> native worklist 处理脏节点
  -> 返回“哪些导线功率变成多少”
  -> Java 执行 setBlock + 非导线邻居回调
```

不再每次重建 BFS/快照。

## 组件

### 1. `WireGraph`（已落地）

`native/crates/boost-core/src/wiregraph.rs`

- `powers: HashMap<pos, power>`
- `dirty: VecDeque<pos>`
- `queued: HashSet<pos>`
- `insert_wire` / `remove_wire` / `set_power` / `enqueue` / `next_dirty`

重复的邻居更新会合并成一个 dirty 项；真正是否变化由 target 计算决定。

### 2. Engine feed / drain（下一步）

- `set_block` 时：
  - wire -> wire：更新 power，enqueue；
  - wire -> 非 wire：remove；
  - 非 wire -> wire：insert；
  - 任何写入：把周围可能受影响的导线 enqueue。
- `set_section_states` 初始化时扫描 section 内的 wire。
- `drain_wire_graph(max)`：
  - 取 dirty wire；
  - 用 section state 镜像 + flags 计算 target（优先 `wire_target_full`，未知回退）；
  - target 改变则更新 graph power，enqueue 受影响导线，输出 change。

### 3. Java executor

`NativeWireGraphEvaluator`（尚未接入）：

- 一次调用 drain 得到一批 `(pos, newPower)`；
- 按原版 7 源 HashSet 顺序 `setBlock(flag 2)` + `updateNeighborsAt`；
- 非导线邻居照常回调 Java；
- 导线回调由 graph 内部吸收，不再走 Java 调度。

必须保留：

- `canSurvive`；
- PP/shape 更新；
- 实验性红石随机数；
- 未知 section/模组方块/方块实体回退 vanilla。

### 4. 对拍

- `wiretest`：7 源顺序 + 求解器；
- `wireworldtest`：随机电路最终状态；
- **新增**：逐回调序列对拍（位置、顺序、`neighborChanged` 次数），通过后才允许默认开启。

## 当前状态

- Phase 1：`WireGraph` 核心 + Rust 单测已落地；
- Phase 2：Engine feed/drain 已接入（`enable_wire_graph`、`set_block` 增量更新、`drain_wire_graph`）；
- Phase 3：Java `NativeWireGraphEvaluator` 已接入（`nativeWireGraph`，默认关）；
- Phase 4：改为**级联末尾统一 flush**，不再每个导线回调都 JNI drain；
- 31×31 红石线 200 tick：**41.3 ms/toggle**（baseline 47.2，约 -12.5%）；
- 已加入有序 fallback 队列：graph drain 失败时清空部分图状态，并按 enqueue 顺序对 pending 导线执行 vanilla `updatePowerStrength`；
- 已补：graph 真正生效、section flags/powers、graph 节点全量 support 校验、`canSurvive` 删除、support 变化时移除上方导线；
- 自动逐操作测试**仍失败**：`local=6,2,3` native 残留 redstone_wire，vanilla 已变 air；
- 说明 vanilla 删除该导线的路径仍未被 graph 的 section/flush 校验覆盖，可能来自 shape/PP 更新或 section 未 known 时的直接写入；
- `nativeWireGraph` 保持默认关闭；当前没有可用的性能收益结论。

## 预期

持久图避免每次 BFS/snapshot，理论上能把批量 worklist 的 O(volume) 开销降到 O(受影响导线)。是否能超过 vanilla，取决于：

- 受影响导线比例；
- 非导线回调/信号查询成本；
- 图维护和 JNI 往返成本。

必须用 31×31 红石线压力测试和随机电路对拍验证后才能默认开启。
