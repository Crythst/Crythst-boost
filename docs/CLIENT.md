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

## 半透明模型

世界模型 GPU transform 只处理不参与 translucent quad sorting 的 draw。排序型半透明 draw 会保留原版 CPU pose，否则在 GPU 变换位置后会破坏上传前计算好的半透明索引顺序。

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

缓存使用有界 LRU（`clientTextCacheSize`，默认 2048，运行时钳制到 1..8192）和总 glyph 预算（`clientTextCacheGlyphBudget`，默认 32768，运行时钳制到 1..1000000）。`clientTextCache=false` 才是关闭缓存的开关。单条文本最多缓存 1024 个 glyph，超长条目直接拒绝缓存；`obfuscated` 文本也不会缓存，因为 vanilla 会故意随机化 glyph，而且这个检查发生在查询缓存之前。字体 provider 变化（Force Unicode/日语选项）、资源包重载和断开连接时都会清空缓存。

代价：每次命中仍需要 O(glyphs) 生成并比较快照（不使用只靠 hash 的 key，避免碰撞返回错误文本）。这比完整的 glyph 查找/`TextRenderable` 创建/bounds 计算便宜，但超长文本不会进入缓存。

注意：这是布局/glyph 列表缓存，不是把 glyph 顶点变换搬到 GPU。可选的 `clientTextGpuTransform` 已经在 Vulkan 上把 GUI/HUD 文本和 `TextFeatureRenderer` 世界文本的矩阵变换移到 GPU，但它仍是单帧阻塞的实验路径，详见下一节。

## GUI/HUD 文本 GPU 变换（实验，Vulkan-only）

`clientTextGpuTransform` 默认为 `true`。关闭后恢复 CPU pose；开启后处理 GUI/HUD 文本和告示牌/地图/文本展示等 world text：

- GUI/HUD 部分只拦截 `GuiRenderer` 中 `RenderPipelines.GUI_TEXT` 和 `GUI_TEXT_GRAYSCALE`；
- 世界文本部分拦截 `TextFeatureRenderer$GlyphRenderer.acceptRenderable`，覆盖告示牌、悬挂告示牌、地图和文本展示；
- 只在 RenderPearl 的 Vulkan 后端生效；OpenGL 或其他后端在 `beginElement` 阶段就判定为不支持，继续使用 vanilla 的 CPU 矩阵路径；
- 关闭、后端不支持、GPU 资源创建失败或运行时异常时都回退 vanilla，不会尝试部分变换。

捕获流程：

1. `GuiRenderer.addElementToMesh` 在调用 `StagedVertexBuffer.getVertexBuilder(draw)` 时记录当前 `Draw`，元素构建结束后清除；
2. `GlyphRenderState.buildVertices` 拦截 `TextRenderable.render`。如果当前 draw 是 GUI 文本 pipeline，就用单位矩阵和计数 `VertexConsumer` 执行原始 renderable，记录 `(draw, startVertex, vertexCount, poseMatrix)`；
3. 同一个 draw 内连续、矩阵相同的 run 会在提交前合并，减少 dispatch 次数。

应用流程（`GuiRenderer.draw()` 开头，位于 `render()` 的 `vertexBuffer.upload()` 之后）：

1. 通过 accessor 取得 `StagedVertexBuffer.currentVertexBuffer`，要求它是 `VulkanGpuBuffer`；
2. 校验顶点格式为 `POSITION_TEX_COLOR`、Position 偏移为 0、stride 是 4 字节的整数倍；
3. 先调用一次 `RenderSystem.getDevice().createCommandEncoder().submit()`，把引擎尚未提交的 upload copy 推入 graphics queue；
4. 用 compute pipeline、descriptor pool、command pool、fence 和 semaphore 在 compute queue 上执行对应 SPIR-V；
5. 用 push constants 传入 `mat4 transform`、`firstFloat`、`vertexCount`、`strideFloats`，SSBO binding 0 直接绑定引擎 vertex buffer；
6. dispatch 后做 `SHADER_WRITE -> VERTEX_INPUT` barrier，并通过 semaphore 在 graphics queue 上建立跨队列可见性；
7. 每帧等待 compute/graphics fence；descriptor/command pool、fence 和 semaphore 仍按帧创建，但 compute pipeline、pipeline layout、shader module 和 descriptor set layout 会按（设备 + SPIR-V 资源）缓存复用，避免每帧重新编译 pipeline。

同步和代价：

- 为了让 compute 读到已 upload 的顶点，必须提前提交引擎 command encoder；这会把当前帧的世界/GUI upload 提前 flush；
- compute dispatch 和 graphics barrier 都在当前帧同步等待，因此这是一个明确的阻塞实验路径，帧时间会明显增加；
- compute pipeline 已按设备和 shader 缓存；descriptor/command pool、fence、semaphore 仍按帧创建，后续可以继续复用；
- 为了让引擎 vertex buffer 可以作为 storage buffer 绑定，Vulkan 后端创建所有 `USAGE_VERTEX` buffer 时会额外带上 `VK_BUFFER_USAGE_STORAGE_BUFFER_BIT`；这不改变 RenderPearl 的 usage 语义，也不影响 OpenGL。

风险：

- 该路径绕过了 RenderPearl 的公开 compute API，直接使用 `VkDevice`/queue，必须保持默认关闭并单独验证；
- 如果 GPU 资源创建或 dispatch 失败，当前帧已经用单位矩阵写入的文本可能位置错误；helper 会记录错误并对当前设备关闭该路径，下一帧恢复 vanilla；
- 这不是完整的 glyph 批处理；GUI/HUD、世界文本和实体文本仍按 submit 逐个采集，第三方自定义 GUI pipeline 不在覆盖范围内。

建议只在开发环境、Vulkan 后端下短时间开启对比，不要作为默认配置。

## 世界模型 GPU 变换（实验，Vulkan-only）

`clientModelGpuTransform` 默认为 `true`。关闭后恢复 CPU pose；开启后处理通过
`ModelFeatureRenderer` 提交的世界模型（大多数实体，以及使用 `Model` 的方块实体）：

- 捕获 `Model.renderToBuffer`，用 identity 根 pose 写入根局部坐标，并记录原始
  submit pose 矩阵；
- 在 `FeatureRenderDispatcher.prepareFrameWithContext` 的
  `stagedVertexBuffer.upload()` 之后、feature draw 之前，用 Vulkan compute
  `model_transform.spv` 原地变换位置；
- 支持 `DefaultVertexFormat.ENTITY`、`BLOCK` 以及其他 Position 为
  `RGB32_FLOAT`、offset/stride 4 字节对齐的格式；不满足的 draw 回退 vanilla；
- 只变换位置，**法线尚未变换**；旋转实体的光照可能不正确；
- 带 sheeted decal pose 的 run 保留 vanilla 世界坐标，避免 decal UV 错误；
- 覆盖 `ModelFeatureRenderer` 和 `BlockModelFeatureRenderer`；
- `BlockModelFeatureRenderer` 的 quad 列表按 `BlockStateModelPart` 缓存并复用，避免每帧为每个实例重新遍历方向/null quad 列表；
- 不覆盖直接写 `VertexConsumer` 的自定义方块实体几何；
- **不覆盖地形区块里的告示牌板子**：告示牌板子属于 chunk block model，由区块网格渲染，不走 `BlockModelFeatureRenderer`。本路径只覆盖告示牌文字。
- 距离/数量剔除只影响告示牌文字（方块实体）；即使文字被剔除，板子仍然由地形渲染。

该路径与 GUI 文本路径一样是每帧阻塞的实验实现；pipeline 链已跨帧缓存，descriptor/
command pool 等仍按帧创建。同步和失败回退细节见
[docs/WORLD-MODEL-GPU-INTEGRATION.md](WORLD-MODEL-GPU-INTEGRATION.md)。

## Name tag 距离剔除

`EntityRenderer.submitNameDisplay` 在每帧提交 name tag 前检查 `EntityRenderState.distanceToCameraSq`（vanilla 提取 render state 时已计算）：

- `clientNameTagMaxDistance`：默认 48，单位方块；`0` 完全保持 vanilla；
- `clientSignMaxDistance`：告示牌专用距离上限，默认 `0`（不额外限制）；可设为 32 等值主动裁剪远处告示牌；
- 空白告示牌（正反两面都没有可见文字）会在提取前直接跳过，不创建 block entity render state，也不提交空文本行；
- `clientDisplayGroupBake`：默认 `true`，把静止、FIXED billboard、纯 block display 的 Axiom 骑乘树烘焙成组局部网格；只处理不透明 `ENTITY` 格式、无 special renderer 的成员，其余保持 vanilla；
- `clientDisplayModelCache`：默认 `false`，block display 的 block state 不变时直接复用上一帧的模型解析结果；资源重载时清空；
- `clientSkipStaticDisplayEntityTicks`：默认 `true`，跳过没有待处理更新且没有插值的静止展示实体 tick；有数据更新或插值时仍正常 tick；
- `clientSignMaxCount`：每帧最多提取/提交的告示牌文字数量，默认 `1024`；在 `extractVisibleBlockEntities` 之前按距离选出最近的一批，未入选的告示牌方块实体不会执行 `extractRenderState`；告示牌板子属于地形 chunk 网格，仍然全部显示；`0` 关闭限制（全部文字都提取，32768 个告示牌时 CPU 开销很大）；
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
  "clientTextCacheGlyphBudget": 32768,
  "clientNameTagMaxDistance": 48,
  "clientSignMaxDistance": 0,
  "clientSignMaxCount": 1024,
  "clientTextGpuTransform": true,
  "clientModelGpuTransform": true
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
- Accelerated Rendering 的“先缓存几何、再批量提交”思路只作为方向参考；本项目的 `clientTextGpuTransform` 是独立的 GUI 文本 compute pilot，不复制其渲染管线。

## 兼容性

- 只通过 vanilla 的 `BlockEntityRenderDispatcher`、`EntityRenderDispatcher`、`LevelExtractor`、`Level.tickBlockEntities` 和 `ClientLevel.tickNonPassenger` 入口工作；
- 不替换 renderer，不修改方块实体 NBT 或服务端逻辑；
- 资源包/模组自定义 renderer 仍然使用自己的 `shouldRender` 和 view distance；只有已知静态 vanilla renderer 会进入状态缓存；
- 客户端 mixin 位于 `crythst_boost.mixins.json` 的 `client` 段，专用服务器不会加载；
- `clientTextGpuTransform` 只支持 RenderPearl Vulkan 后端，OpenGL 及其他后端自动保持 vanilla；现在同时覆盖 GUI/HUD 和 `TextFeatureRenderer` 世界文本；
- `clientModelGpuTransform` 只支持 RenderPearl Vulkan 后端，覆盖 `ModelFeatureRenderer` 和 `BlockModelFeatureRenderer`；不改变自定义方块实体几何。
