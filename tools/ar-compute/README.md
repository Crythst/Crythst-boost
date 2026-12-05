# AR-style GPU transform prototype

This is a branch-only experiment, not part of the mod runtime.

It reproduces the central idea of Accelerated Rendering:

1. keep a small model-space vertex stream;
2. upload one 4x4 matrix per entity/draw;
3. use an OpenGL 4.3 compute shader to transform every vertex in parallel;
4. upload/read back and verify against a CPU reference.

The harness is deliberately headless: it creates an EGL OpenGL 4.3 context, so
it does **not** launch Minecraft or a client window.

## Run

```sh
tools/ar-compute/run.sh [vertices] [instances] [frames]
```

Examples:

```sh
tools/ar-compute/run.sh 256 32768 5
tools/ar-compute/run.sh 256 65536 5
```

The shader is validated separately with:

```sh
glslangValidator tools/ar-compute/transform.comp
```

## Results on the development machine

AMD Radeon integrated graphics, Mesa 26.3.1, OpenGL 4.6.

| Transform count | CPU | GPU | Speedup |
| ---: | ---: | ---: | ---: |
| 8,388,608 | 26.7–34.9 ms/frame | 3.0–4.0 ms/frame | 7.1–9.8x |
| 16,777,216 | 66.749 ms/frame | 5.187 ms/frame | 12.87x |

`max_error: 0` in both runs. The CPU reference is a single-threaded C loop; the
GPU time is `GL_TIME_ELAPSED` around the dispatch only. The headless harness
still times with `GL_TIME_ELAPSED`; the in-game probe uses timestamp queries so
it cannot clobber another active elapsed-time query.

## What this proves

- Moving per-vertex model transforms to a compute shader can remove a large
  single-threaded CPU cost.
- The transform is numerically identical to the CPU reference on this driver.
- The approach is worth integrating for entity/block-entity geometry with many
  shared or repeated vertices.

## In-game probe

The same shader is bundled in the client mod as:

```text
/crythstboost_gputest
```

It runs a smaller transform/verify pass on Minecraft's own OpenGL context and
prints CPU/GPU frame times. It does not draw or replace entity rendering yet.

The command blocks the render thread while the GPU finishes and the output is
read back, so the default workload is 256 vertices x 2048 instances x 2 frames
(8 MiB of output). It is OpenGL-only: on Vulkan it returns a failed result
without touching GL state. The probe only restores the raw GL state it saved
(current program, generic SSBO binding, and SSBO base bindings 0-2). The debug
command rejects more than 64 MiB of output, more than 16 MiB of input, more
than 100 frames, or a dispatch that exceeds the driver's compute work-group
limit.

## What this does not prove

- It does not include vertex upload, material batching, lighting, shadows,
  name tags or the final draw.
- It does not implement Accelerated Rendering's orientation culling, shader
  overrides or Iris compatibility.
- It is not wired into Minecraft's `SubmitNodeCollector` / `RenderTypeFeatureRenderer`.
- It says nothing about entity AI, collision, networking or tick cost.

The next integration step would be to cache model-space meshes for eligible
renderers, append per-draw matrices, dispatch the transform into the frame's
vertex arena, and draw with the original RenderType. That is a larger renderer
change and belongs behind an experimental config flag.
