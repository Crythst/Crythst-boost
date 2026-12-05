# 世界模型 GPU 变换（实验，Vulkan-only）

分支：`experiment/ar-text-integration`

`clientModelGpuTransform` 默认为 `true`。它把 **世界模型提交** 中原本在 CPU
上完成的 pose 矩阵变换移到一次原地 Vulkan compute pass，复用
`clientTextGpuTransform` 已经验证的 staged vertex buffer + raw Vulkan 同步模式。

世界文本（告示牌文字、地图、文本展示）通过 `ClientWorldTextGpuTransform` 采集
`TextFeatureRenderer` 的 glyph range，并与模型 run 一起提交给同一个
`ClientGpuRangeTransform`。

## 覆盖范围

覆盖：

- 实体渲染中通过 `ModelFeatureRenderer.Submit` 提交的 `Model.renderToBuffer`；
- 通过 `BlockModelFeatureRenderer` 提交的 baked block model（例如末影人/雪傀儡
  手里的方块、方块展示实体、TNT、部分矿车）；
- 世界文本 `TextFeatureRenderer`（告示牌文字、悬挂告示牌文字、地图、文本展示）。

不覆盖：

- 自定义方块实体 renderer 自己直接写 `VertexConsumer` 的几何；
- GUI/HUD 文本，仍由独立的 `clientTextGpuTransform` GUI 路径处理；
- 地形区块里的告示牌板子：它属于 chunk block model，由区块网格渲染，不走
  `BlockModelFeatureRenderer`；
- 粒子、绳索等不经过上述 feature renderer 的提交。

这不是完整的 Accelerated Rendering 式网格缓存，只是把已经由 vanilla 构建好的
顶点位置从 CPU 矩阵乘法改成 GPU compute 原地变换。`BlockModelFeatureRenderer`
路径额外按 `BlockStateModelPart` 缓存已展开的 quad 列表，避免每个实例重复遍历
方向/null quad 列表；这属于结构级 mesh 复用，不改变顶点内容。

## 捕获流程

1. `ModelFeatureRenderer.prepareModel` 开始时标记当前提交是否带 sheeted decal
   pose；
2. `RenderTypeFeatureRenderer$Group.getVertexBuilder` 返回后记录该组当前
   `StagedVertexBuffer.Draw`；只有 draw 有效时才捕获；
3. 重定向 `Model.renderToBuffer`：
   - 记录 `poseStack.last()` 的原始矩阵；
   - 把根 pose 设为 identity，用计数 `VertexConsumer` 执行模型；
   - 记录 `(draw, startVertex, vertexCount, matrix)`；
   - 恢复原始 pose；
4. 带 decal 的提交保留 vanilla pose（decal UV 依赖世界坐标），但仍计数以保证同一
   draw 内后续 run 的 `startVertex` 正确；
5. `BlockModelFeatureRenderer.putPartQuads` 被重定向到 `ClientBlockModelQuadCache`；
   展开后的 quad 列表按 part 缓存，GPU 路径使用 `putBlockBakedQuad(0, 0, 0, ...)`
   写入根局部坐标，避免 identity matrix 乘法和每顶点临时向量分配。

顶点格式要求：

- Position 必须是 `RGB32_FLOAT`；
- Position 偏移和 vertex stride 必须是 4 字节的整数倍；
- `DefaultVertexFormat.ENTITY` 和 `BLOCK` 都满足要求，实际 stride 从
  `VertexFormat.getVertexSize()` 读取，offset 从 Position 元素读取。

## 应用流程

`FeatureRenderDispatcher.prepareFrameWithContext` 调用
`stagedVertexBuffer.upload()` 之后、feature render pass 之前：

1. 通过 accessor 取得 `StagedVertexBuffer.currentVertexBuffer`，要求它是
   `VulkanGpuBuffer`；
2. 提交引擎尚未 flush 的 command encoder；
3. 在 compute queue/graphics queue 上执行 `model_transform.spv`；
4. push constants 传入 `mat4 transform`、`firstFloat`、`vertexCount`、
   `strideFloats`、`positionOffsetFloats`；
5. 使用 semaphore 等待 upload、dispatch 后做 `SHADER_WRITE -> VERTEX_INPUT`
   barrier，再在 graphics queue 上建立跨队列可见性；
6. 每帧同步等待 fence；descriptor pool、command pool、fence、semaphore 仍在
   finally 中销毁，但 descriptor set layout、pipeline layout、shader module 和
   compute pipeline 会按（`VkDevice` + SPIR-V 资源）缓存并跨帧复用。

`ClientGpuRangeTransform` 是与具体文本/模型无关的共享 raw Vulkan helper；未来实体/
方块实体路径可以直接复用它，不必重复 pipeline/descriptor/command pool 创建。
现有 GUI 文本路径保持原样，没有迁移到该 helper。

## 风险

- **法线未变换**：为了先验证位置路径，顶点法线仍然使用根局部 pose 构建。实体旋转
  后光照方向可能不正确；不要宣称法线正确。
- **decal 跳过**：带 sheeted decal pose 的模型 run 不做 GPU 变换，保持 vanilla，
  因此这些部位没有收益但也不会因 UV 计算方式改变而错位。
- **阻塞同步**：每帧提前 submit upload、等待 compute/graphics fence，帧时间会明显
  增加；这是实验路径，不是性能默认项。
- **部分资源每帧创建**：pipeline 链已缓存；descriptor pool、command pool、fence、
  semaphore 仍按帧创建，后续可以继续复用。
- **pipeline 缓存生命周期**：缓存以 `VkDevice` 句柄为 key，设备重建后旧句柄会失效；
  正常游戏流程不会重建 Vulkan 设备，但设备丢失场景需要重启客户端。
- **失败回退**：如果 GPU 资源创建或 dispatch 失败，当前帧已经写入的局部空间顶点
  可能位置错误；helper 会记录错误，模型路径对当前设备关闭，下一帧恢复 vanilla。
  重启客户端可重新尝试。
- **后端限制**：只在 RenderPearl Vulkan 后端生效；OpenGL 及其他后端完全保持
  vanilla。vertex buffer 需要作为 storage buffer 绑定，依赖该后端为
  `USAGE_VERTEX` buffer 附加 `STORAGE_BUFFER` usage。
- **不是完整覆盖**：自定义方块实体几何和地形区块里的告示牌板子不在本路径内。

当前按用户要求默认开启，但仍建议在 Vulkan 后端下对比验证；OpenGL 及其他后端
会自动保持 vanilla。
