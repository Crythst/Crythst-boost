# Text GPU integration notes

Branch: `experiment/ar-text-integration`

This branch combines:

- the headless Accelerated-Rendering-style GPU transform prototype;
- the in-game `/crythstboost_gputest` probe;
- the `Font.prepareText` layout cache;
- the client name-tag distance culling experiment.

## Two text paths in 26.3

### World/feature text

Signs, name tags, maps and text displays eventually go through:

```text
SubmitNodeStorage.submitText
  -> SubmitNodeCollection.submitTextPart
  -> TextFeatureRenderer.Submit
  -> TextFeatureRenderer.buildGroup
  -> Font.prepareText
  -> PreparedText.visit
  -> GlyphRenderer.acceptRenderable
  -> TextRenderable.render
  -> VertexConsumer.addVertex(pose, ...)
  -> StagedVertexBuffer CPU staging
```

The existing `TextFeatureRendererMixin` covers this path.

### GUI/HUD text

HUD, chat, screens and tooltips do **not** use `TextFeatureRenderer`:

```text
GuiGraphicsExtractor.text
  -> GuiRenderState.addText(GuiTextRenderState)
  -> GuiTextRenderState.ensurePrepared
  -> Font.prepareText
  -> PreparedText.visit
  -> GuiRenderer.addGlyphToCurrentLayer
  -> GlyphRenderState.buildVertices
  -> TextRenderable.render
  -> GuiRenderer.vertexBuffer (StagedVertexBuffer)
```

HUD caching therefore needs a separate hook on
`GuiTextRenderState.ensurePrepared()`.

## Recommended GPU scope

Do **not** replace `RenderTypeFeatureRenderer` or `StagedVertexBuffer` for the
first integration. The narrowest viable candidate is GUI/HUD text only:

1. Capture glyph runs from `GlyphRenderState.buildVertices` at
   `TextRenderable.render`.
2. Run the CPU renderable with an identity pose and record the original matrix,
   draw range and vertex count.
3. After `StagedVertexBuffer.upload()`, bind the OpenGL vertex buffer as an
   SSBO and transform only the recorded text subranges in place.
4. Let vanilla `GuiRenderer.draw()` issue the same indexed draws.

This preserves RenderType setup, batching, scissor and texture state. The
current in-game probe is OpenGL-only and needs raw GL; RenderPearl 26.3 has no
compute API. A standalone Vulkan compute prototype passes in `tools/ar-vulkan`,
and the Vulkan backend exposes `VkDevice`, compute queue and `VkBuffer` handles,
but an in-game Vulkan path still needs raw descriptor/pipeline/synchronization
work.

## Why it is not a performance feature yet

- Text is only four vertices per glyph; CPU matrix transform is not the main
  cost.
- Per-run compute dispatch plus barriers can be slower than vanilla.
- The larger win is glyph-instance expansion or avoiding layout/glyph creation,
  not transforming already-built quads.
- Real performance work should first measure:
  - `Font.prepareText` layout;
  - glyph vertex submission;
  - text draw call count;
  - HUD vs world text.

## Planned phases

| Phase | Scope | Risk |
| --- | --- | --- |
| 1a | GUI identity compute pilot: capture `GUI_TEXT` ranges, identity dispatch after upload, verify no visual/GL change | Low–medium |
| 1b | Apply stored GUI matrices in compute; pixel parity at several scales/poses | Medium |
| 2 | World text (signs/name tags/maps/text displays), including lightmap/fog/OIT/POLYGON_OFFSET | High |
| 3 | Metadata SSBO / one dispatch per draw, or glyph-instance expansion | High |
| 4 | Portable vertex-shader transform using a custom pipeline/RenderType | High |

## Current decision

- Keep text layout caching and name-tag culling as the real text optimizations.
- Keep the GPU transform as an explicit probe until phase 1a demonstrates a
  reason to continue.
- Do not enable any automatic GPU text path by default.
