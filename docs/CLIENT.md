# 客户端渲染优化

客户端优化只影响渲染和客户端动画，不参与服务端方块更新调度。

## 普通方块实体

`BlockEntityRenderDispatcher.tryExtractRenderState` 在创建 render state 之前先经过：

1. `clientBlockEntityMaxDistance`：相机到方块中心的硬距离上限；
2. `clientBlockEntityFrustumCulling`：用方块 AABB 向外扩 2 格做视锥测试。

第 2 项不会改变真正可见的实体结果：vanilla 先按 section 做视锥/遮挡剔除，这里只是把 section 边缘、实际已离开视锥的实体提前剔除。2 格边距覆盖箱子、告示牌、旗帜等略微超出方块格的几何体。

距离上限比 vanilla renderer 自己的 `getViewDistance()` 更严格时才会生效；renderer 自定义的更短距离仍然优先。

## render state 缓存

`clientBlockEntityStateCache` 缓存静态方块实体的 render state：

- 告示牌/悬挂告示牌；
- 旗帜；
- 头颅；
- 装饰陶罐；
- 讲台；
- 书架；
- 可疑的沙子/沙砾；
- 活塞头；
- 铜傀儡雕像；
- 带包围盒的方块实体。

每帧仍会刷新 `BlockEntityRenderState.extractBase`，所以光照、破坏进度和方块状态不会过期。以下情况会立即失效：

- `setChanged`；
- `setBlockState`；
- `setLevel` / `setRemoved` / `clearRemoved`；
- 客户端 NBT/组件加载；
- 资源包重载。

另外 `clientBlockEntityStateCacheMillis` 提供最长缓存时间，防止模组绕过 `setChanged` 修改数据。

## 提交分组

Minecraft 26.3 的 `SubmitNodeStorage` / `RenderTypeFeatureRenderer` 已经把真正的绘制按 RenderType 合批。Crythst Boost 只额外按 `BlockEntityType` 对 render state 做稳定分组，改善 renderer/type 查找局部性，不改变同一类型内部的顺序。

## 全局方块实体

信标光束、末地传送门等由 vanilla 全局提交，不跟随 section 可见性。它们的渲染范围可能远大于方块本身，因此：

- 默认不做逐实体视锥剔除；
- 只有显式设置 `clientGlobalBlockEntityMaxDistance > 0` 才按距离剔除；
- 默认 `0` 表示完全保持 vanilla。

## 实体剔除

Vanilla 已经做实体视锥和 per-entity render distance 检查。这里再增加可配置距离上限：

- `clientItemEntityMaxDistance`：掉落物，默认 32；
- `clientExperienceOrbMaxDistance`：经验球，默认 16；
- `clientProjectileMaxDistance`：箭和投掷物，默认 48；
- `clientEntityMaxDistance`：所有非玩家实体硬上限，默认 0（保持 vanilla）。

玩家永远不会被剔除。

## 可选 tick 剔除

- `clientBlockEntityTickDistance`：默认 64。超过该距离不 tick 方块实体；信标、潮涌核心、末地折跃门等全局渲染类型除外。
- `clientEntityTickDistance`：默认 96。超过该距离不 tick 客户端实体动画/插值；玩家、玩家载具和玩家乘客除外。

`0` 表示保持 vanilla。远处实体本来就在渲染距离之外，但重新进入范围时动画仍可能有轻微跳变。

## 文本缓存

Minecraft 26.3 每帧都会对每个文本提交重新执行 `Font.prepareText`：遍历样式、查 glyph、创建 `TextRenderable`、计算 bounds。对于静态 HUD、聊天、告示牌、name tag 等重复文本，这部分非常浪费。

`clientTextCache` 覆盖世界/feature 文本（`TextFeatureRenderer`）以及 HUD、聊天、界面文本（`GuiTextRenderState.ensurePrepared`）。缓存相同的：

- `Font`；
- 文本的不可变内容快照：每个 glyph 的 codepoint、`Style` 和位置，外加 `obfuscated` 状态；
- 本地 x/y；
- 颜色、阴影、背景色、`includeEmpty`；
- 8 向描边颜色。

不能用 `FormattedCharSequence` 对象身份作为 key：`Language.getVisualOrder` 返回的是围绕可变组件的 lambda，组件内容变化时 sequence 对象不会更换，旧 key 会命中过期布局。这里每次调用先遍历文本生成快照，再查缓存；缓存未命中时也用该快照执行 `prepareText`，保证缓存键与实际布局内容一致。

缓存使用有界 LRU（`clientTextCacheSize`，默认 2048，运行时钳制到 1..8192）。`clientTextCache=false` 才是关闭缓存的开关。单条文本最多缓存 1024 个 glyph，超长条目直接拒绝缓存；`obfuscated` 文本也不会缓存，因为 vanilla 会故意随机化 glyph，而且这个检查发生在查询缓存之前。字体 provider 变化（Force Unicode/日语选项）、资源包重载和断开连接时都会清空缓存。

代价：每次命中仍需要 O(glyphs) 生成并比较快照（不使用只靠 hash 的 key，避免碰撞返回错误文本）。这比完整的 glyph 查找/`TextRenderable` 创建/bounds 计算便宜，但超长文本不会进入缓存。

注意：这是布局/glyph 列表缓存，不是把 glyph 顶点变换搬到 GPU。真正的 glyph GPU 批处理仍需要类似 Accelerated Rendering 的渲染管线改造。

## Name tag 距离剔除

`EntityRenderer.submitNameDisplay` 在每帧提交 name tag 前检查 `EntityRenderState.distanceToCameraSq`（vanilla 提取 render state 时已计算）：

- `clientNameTagMaxDistance`：默认 48，单位方块；`0` 完全保持 vanilla；
- 玩家和没有 `entityType` 的 render state 永不剔除；
- 只跳过文本提交，不改动实体本体、名称或 vanilla 的 `shouldShowName` 规则。

远处 name tag 本来也可能因太小而难以辨认，但自定义名称/队伍颜色等信息会因此不可见；需要时把该值调大或设为 `0`。

## 配置示例

```json
{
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
  "clientTextCache": true,
  "clientTextCacheSize": 2048,
  "clientNameTagMaxDistance": 48
}
```

更激进可以尝试：

```json
{
  "clientBlockEntityMaxDistance": 32,
  "clientBlockEntityTickDistance": 48,
  "clientItemEntityMaxDistance": 24,
  "clientProjectileMaxDistance": 32,
  "clientEntityTickDistance": 64,
  "clientNameTagMaxDistance": 32
}
```

## 参考

- Horizon 的方块实体按视锥剔除、实体按视锥和 render distance 剔除，以及 simulation distance 外的 tick 裁剪；
- Minecraft 26.3 自带的 `SubmitNodeStorage` / `RenderTypeFeatureRenderer` RenderType 合批；
- Accelerated Rendering 的“先缓存几何、再批量提交”思路只作为方向参考，本实现不复制其 GPU compute 管线。

## 兼容性

- 只通过 vanilla 的 `BlockEntityRenderDispatcher`、`EntityRenderDispatcher`、`LevelExtractor`、`Level.tickBlockEntities` 和 `ClientLevel.tickNonPassenger` 入口工作；
- 不替换 renderer，不修改方块实体 NBT 或服务端逻辑；
- 资源包/模组自定义 renderer 仍然使用自己的 `shouldRender` 和 view distance；只有已知静态 vanilla renderer 会进入状态缓存；
- 客户端 mixin 位于 `crythst_boost.mixins.json` 的 `client` 段，专用服务器不会加载。
