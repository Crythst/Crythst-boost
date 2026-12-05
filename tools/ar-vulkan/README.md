# Vulkan compute transform prototype

Branch-only experiment. It is the Vulkan counterpart to `tools/ar-compute` and
does not launch Minecraft.

## Run

```sh
tools/ar-vulkan/run.sh [vertices] [instances] [frames]
```

`run.sh` compiles `transform.comp` to SPIR-V with `glslangValidator` and runs the
Rust/ash harness offline.

## Results

AMD Radeon integrated graphics (RADV REMBRANDT), Vulkan 1.3.

| Transform count | CPU | GPU submit+wait | Speedup | Max error |
| ---: | ---: | ---: | ---: | ---: |
| 8,388,608 | 68.8–111.9 ms/frame | 3.78–6.29 ms/frame | 10.9–29.6x | 2.38e-7 |

`RESULT: PASS`.

The GPU number is wall time around queue submit + fence wait, not a Vulkan
timestamp query, so it includes submission and synchronization overhead.
The comparison is still useful for the prototype: the transform is viable and
numerically correct on Vulkan.

## Limitations

- It creates its own `VkInstance`/`VkDevice`; it does not use Minecraft's
  RenderPearl device.
- It does not draw anything.
- It is a synthetic transform-only benchmark, not a text/entity renderer.
- It does not measure GPU timestamp, memory transfer or pipeline compilation.

## In-game probe

The same SPIR-V is bundled in the client mod as:

```text
/crythstboost_vkgputest
```

It uses Minecraft's RenderPearl `VkDevice` and compute queue, plus its own
command pool, descriptor set, pipeline and host-visible buffers. It is a
blocking debug command (queue wait idle + readback) and only runs on the
Vulkan backend. It does not yet touch the engine command encoder or vertex
arena, so it is a device-interop probe rather than a render-path integration.

## In-game path

RenderPearl 26.3 has no public compute API, but the Vulkan backend exposes
enough handles for a future raw-Vulkan probe:

- `VulkanDevice.vkDevice()`
- `VulkanDevice.computeQueue().vkQueue()`
- `VulkanGpuBuffer.vkBuffer()`
- `VulkanCommandEncoder.allocateAndBeginTransientCommandBuffer()`
- `VulkanCommandEncoder.execute(...)` / `submit()`

The mod would need its own descriptor pool/set, compute pipeline and SPIR-V
shader, then inject compute after the engine's buffer upload. This bypasses the
RenderPearl API contract, so it must stay OpenGL/Vulkan-backend-gated,
default-off and separately tested.
