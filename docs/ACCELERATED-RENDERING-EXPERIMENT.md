# Accelerated Rendering 风格 GPU 变换实验

分支：`experiment/accelerated-rendering-prototype`

## 结论

把“模型空间顶点 + 每个实例/实体的矩阵”交给 compute shader 批量变换，在纯变换环节可以获得明显收益：

- 8.39M 次变换：CPU 单线程约 26.7–34.9 ms/frame，GPU 约 3.0–4.0 ms/frame，约 **7–10×**；
- 16.78M 次变换：CPU 66.749 ms/frame，GPU 5.187 ms/frame，约 **12.87×**；
- 与 CPU 参考结果逐项比较，`max_error = 0`。

测试环境：AMD Radeon 集成显卡，Mesa 26.3.1，OpenGL 4.6，headless EGL。

## 实验代码

`tools/ar-compute/`

- `transform.comp`：OpenGL 4.3 compute shader；
- `main.c`：创建 headless EGL 上下文、上传顶点/矩阵、dispatch、GPU 计时、CPU 参考和结果校验；
- `run.sh`：编译并运行。

```sh
glslangValidator tools/ar-compute/transform.comp
tools/ar-compute/run.sh 256 65536 5
```

这不启动 Minecraft 客户端，也不创建可见窗口。

## 与 Accelerated Rendering 的关系

AR 的核心不是“实体距离剔除”，而是：

1. 缓存变换前的顶点/网格；
2. 每个 draw/实体只记录矩阵；
3. compute shader 并行变换位置和法线；
4. 可选的 GPU 朝向剔除；
5. 再走原版 RenderType/shader 绘制。

本实验验证了第 1–3 步的数学和性能基础。

## Vulkan 原型

`tools/ar-vulkan/` 用 Rust + ash 创建独立的 Vulkan 1.3 compute 设备，验证同一套变换：

```sh
tools/ar-vulkan/run.sh 256 32768 3
```

开发机（AMD RADV）结果：

| 变换次数 | CPU | GPU submit+wait | 加速 |
| ---: | ---: | ---: | ---: |
| 8,388,608 | 68.8–111.9 ms/frame | 3.78–6.29 ms/frame | 10.9–29.6× |

`max_error = 2.38e-7`，`RESULT: PASS`。

### 客户端内 Vulkan 探针

同一套 SPIR-V 已接入客户端命令：

```text
/crythstboost_vkgputest
```

它只会在 Vulkan 后端运行，使用 Minecraft 已经创建的 `VkDevice` 和 compute queue，自己创建 command pool、descriptor set、pipeline、fence 和 host-visible buffer，执行 transform + readback。它不接入引擎 command encoder，也不修改 Minecraft 的顶点 buffer。

这是 raw Vulkan 接入的第一步；它会 `vkQueueWaitIdle` 并阻塞 readback，因此是显式 debug 命令。由于没有启动客户端，运行时行为还没有实际验证，只完成了编译、SPIR-V 校验和独立 Vulkan harness 验证。

## 客户端内探针

同一套 compute shader 已接入客户端 Mod，作为显式测试命令：

```text
/crythstboost_gputest
```

它使用当前 Minecraft OpenGL 上下文运行 256 个模型空间顶点 × 2048 个实例 × 2 帧，与 CPU 参考结果比较并输出：

- CPU ms/frame；
- GPU ms/frame；
- speedup；
- max error。

这个命令只做变换和校验，不绘制实体，也不替换 Minecraft 的渲染提交路径。它是从离线实验走向客户端集成的第一步。

注意：

- 命令只在 OpenGL 后端运行；Vulkan 后端直接返回失败，不触碰 GL 状态。
- 时间戳查询和回读会让渲染线程等待 GPU 完成，因此默认负载故意保持较小。
- 最多允许 64 MiB 输出、16 MiB 输入、100 帧，并检查驱动的 compute work-group 上限。
- 探针保存并恢复当前 program、通用 SSBO 绑定以及 0/1/2 号 SSBO base binding；所有原生内存和 GL 对象在 finally 中释放。

## 尚未完成

- 没有接入 Minecraft 26.3 的 `SubmitNodeCollector` / `RenderTypeFeatureRenderer`；
- 没有顶点上传、材质合批、光照、阴影、name tag 和最终 draw；
- 没有 AR 的朝向剔除、Iris shader override 和 mod 兼容层；
- 不优化实体 AI、碰撞、网络或 tick。

真正接入需要修改渲染提交路径：缓存模型空间 mesh、追加 per-draw 矩阵、把 compute 结果写进帧内 vertex arena，并保持原 RenderType 的顺序。这是一次大于普通 mixin 的渲染器改造，应继续放在实验分支并加独立开关。
