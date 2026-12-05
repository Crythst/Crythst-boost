# 客户端方块实体剔除

客户端优化只影响渲染，不参与服务端方块更新调度。

## 普通方块实体

`BlockEntityRenderDispatcher.tryExtractRenderState` 在创建 render state 之前先经过：

1. `clientBlockEntityMaxDistance`：相机到方块中心的硬距离上限；
2. `clientBlockEntityFrustumCulling`：用方块 AABB 向外扩 2 格做视锥测试。

第 2 项不会改变真正可见的实体结果：vanilla 先按 section 做视锥/遮挡剔除，这里只是把 section 边缘、实际已离开视锥的实体提前剔除。2 格边距覆盖箱子、告示牌、旗帜等略微超出方块格的几何体。

距离上限比 vanilla renderer 自己的 `getViewDistance()` 更严格时才会生效；renderer 自定义的更短距离仍然优先。

## 全局方块实体

信标光束、末地传送门等由 vanilla 全局提交，不跟随 section 可见性。它们的渲染范围可能远大于方块本身，因此：

- 默认不做逐实体视锥剔除；
- 只有显式设置 `clientGlobalBlockEntityMaxDistance > 0` 才按距离剔除；
- 默认 `0` 表示完全保持 vanilla。

## 可选 tick 剔除

`clientBlockEntityTickDistance > 0` 时，超过该距离的客户端方块实体 ticker 不再执行。默认 `0` 关闭。

这个选项能减少大型仓库/机器区域里的箱子、告示牌等动画开销，但实体重新进入范围时动画可能跳变，因此不默认开启。

## 配置示例

```json
{
  "clientBlockEntityCulling": true,
  "clientBlockEntityMaxDistance": 48,
  "clientBlockEntityFrustumCulling": true,
  "clientGlobalBlockEntityMaxDistance": 0,
  "clientBlockEntityTickDistance": 0
}
```

更激进可以尝试：

```json
{
  "clientBlockEntityMaxDistance": 32,
  "clientBlockEntityTickDistance": 48
}
```

## 兼容性

- 只通过 vanilla 的 `BlockEntityRenderDispatcher` / `Level.tickBlockEntities` 入口工作；
- 不替换 renderer，不修改 render state，不影响方块实体 NBT 或服务端逻辑；
- 资源包/模组自定义 renderer 仍然使用自己的 `shouldRender` 和 view distance；
- 客户端 mixin 位于 `crythst_boost.mixins.json` 的 `client` 段，专用服务器不会加载。
