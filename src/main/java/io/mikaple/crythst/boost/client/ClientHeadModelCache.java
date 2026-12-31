package io.mikaple.crythst.boost.client;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import io.mikaple.crythst.boost.CrythstBoost;
import net.minecraft.client.gui.Font;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.special.PlayerHeadSpecialRenderer;
import net.minecraft.client.renderer.special.SkullSpecialRenderer;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Caches the model submission produced by a head special renderer.
 *
 * <p>A block display of a skull uses a {@code SpecialModelRenderer} instead of
 * normal block-model quads. Resolving and setting up that renderer every bake
 * would make head-heavy groups unnecessarily expensive. The template is
 * captured once per renderer (the baked renderer object belongs to the
 * resource reload) and then re-rendered into the group's baked mesh with each
 * member's group-local pose and light.</p>
 */
public final class ClientHeadModelCache {
    private static final Object FAILED = new Object();
    private static final Map<SpecialModelRenderer<?>, Object> CACHE = new IdentityHashMap<>();

    private ClientHeadModelCache() {
    }

    public static void clear() {
        CACHE.clear();
    }

    public static boolean isSupported(SpecialModelRenderer<?> renderer) {
        return renderer instanceof SkullSpecialRenderer
                || renderer instanceof PlayerHeadSpecialRenderer;
    }

    public static Template get(SpecialModelRenderer<?> renderer) {
        Object cached = CACHE.get(renderer);
        if (cached != null) {
            return cached == FAILED ? null : (Template) cached;
        }
        Template template = capture(renderer);
        CACHE.put(renderer, template != null ? template : FAILED);
        return template;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Template capture(SpecialModelRenderer<?> renderer) {
        try {
            CaptureCollector collector = new CaptureCollector();
            PoseStack stack = new PoseStack();
            ((SpecialModelRenderer) renderer).submit(null, stack, collector,
                    0, OverlayTexture.NO_OVERLAY, false, 0);
            if (collector.models.isEmpty()) {
                return null;
            }
            return new Template(List.copyOf(collector.models));
        } catch (Throwable t) {
            CrythstBoost.LOGGER.warn("Could not capture display head model; using vanilla path", t);
            return null;
        }
    }

    /**
     * Captures an item-stack stack submission (for example a player-head item
     * displayed by an {@code item_display}) into a reusable model template.
     * Only submissions consisting solely of model render calls are accepted;
     * ordinary item quads fall back to the vanilla item path.
     */
    public static Template captureItem(ItemStackRenderState item) {
        try {
            CaptureCollector collector = new CaptureCollector();
            PoseStack stack = new PoseStack();
            item.submit(stack, collector, 0, OverlayTexture.NO_OVERLAY, 0);
            if (collector.unsupported || collector.models.isEmpty()) {
                return null;
            }
            return new Template(List.copyOf(collector.models));
        } catch (Throwable t) {
            CrythstBoost.LOGGER.warn("Could not capture display item head model", t);
            return null;
        }
    }

    private static Field renderTypeStateField;
    private static Field renderSetupTexturesField;
    private static Field textureBindingLocationField;

    private static Identifier findSampler0(RenderType renderType) {
        try {
            if (renderTypeStateField == null) {
                renderTypeStateField = RenderType.class.getDeclaredField("state");
                renderTypeStateField.setAccessible(true);
                Object setup = renderTypeStateField.get(renderType);
                renderSetupTexturesField = setup.getClass().getDeclaredField("textures");
                renderSetupTexturesField.setAccessible(true);
            }
            Object setup = renderTypeStateField.get(renderType);
            Object textures = renderSetupTexturesField.get(setup);
            if (!(textures instanceof java.util.Map<?, ?> map)) {
                return null;
            }
            Object binding = map.get("Sampler0");
            if (binding == null) {
                return null;
            }
            if (textureBindingLocationField == null) {
                textureBindingLocationField = binding.getClass().getDeclaredField("location");
                textureBindingLocationField.setAccessible(true);
            }
            Object location = textureBindingLocationField.get(binding);
            return location instanceof Identifier id ? id : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final class CapturedModel {
        private final Model<?> model;
        private final Object state;
        private final RenderType renderType;
        private final int overlayCoords;
        private final int tintedColor;
        private final UvMapping uvMapping;
        private final PoseStack.Pose pose;

        private CapturedModel(Model<?> model, Object state, RenderType renderType,
                              int overlayCoords, int tintedColor, UvMapping uvMapping,
                              PoseStack.Pose pose) {
            this.model = model;
            this.state = state;
            this.renderType = renderType;
            this.overlayCoords = overlayCoords;
            this.tintedColor = tintedColor;
            this.uvMapping = uvMapping;
            this.pose = pose;
        }
    }

    public static final class Template {
        private final List<CapturedModel> models;
        private final RenderType renderType;
        private final Identifier sourceTexture;
        private final boolean bakeable;

        private Template(List<CapturedModel> models) {
            this.models = models;
            RenderType first = null;
            boolean valid = !models.isEmpty();
            for (CapturedModel model : models) {
                if (model.model == null || model.state == null
                        || model.renderType == null
                        || model.renderType.isOutline()
                        || model.renderType.primitiveTopology() != PrimitiveTopology.QUADS
                        || !DefaultVertexFormat.ENTITY.equals(model.renderType.format())) {
                    valid = false;
                    break;
                }
                if (first == null) {
                    first = model.renderType;
                } else if (first != model.renderType) {
                    valid = false;
                    break;
                }
            }
            this.renderType = valid ? first : null;
            this.sourceTexture = this.renderType != null && this.renderType.hasBlending()
                    ? findSampler0(this.renderType)
                    : null;
            this.bakeable = valid;
        }

        public boolean isBakeable() {
            return bakeable;
        }

        public RenderType renderType() {
            return renderType;
        }

        /** Player-head skins are translucent; cutout mob skulls return null. */
        public Identifier sourceTexture() {
            return sourceTexture;
        }

        @SuppressWarnings({"rawtypes", "unchecked"})
        public void render(VertexConsumer target, PoseStack.Pose groupPose, int lightCoords) {
            for (CapturedModel captured : models) {
                PoseStack stack = new PoseStack();
                stack.last().set(groupPose);
                stack.mulPose(captured.pose.pose());
                VertexConsumer consumer = captured.uvMapping != null
                        ? captured.uvMapping.wrap(target)
                        : target;
                Model model = captured.model;
                model.setupAnim(captured.state);
                model.renderToBuffer(stack, consumer, lightCoords,
                        captured.overlayCoords, captured.tintedColor);
            }
        }
    }

    /** Minimal collector that records only model submissions. */
    private static final class CaptureCollector implements SubmitNodeCollector {
        private final List<CapturedModel> models = new ArrayList<>();
        private boolean unsupported;

        @Override
        public OrderedSubmitNodeCollector order(int order) {
            return this;
        }

        @Override
        public <S> void submitModel(Model<? super S> model, S state, PoseStack poseStack,
                                    RenderType renderType, int lightCoords, int overlayCoords,
                                    int tintedColor, UvMapping uvMapping, int outlineColor) {
            models.add(new CapturedModel(model, state, renderType, overlayCoords, tintedColor,
                    uvMapping, poseStack.last().copy()));
        }

        @Override
        public void submitShadow(PoseStack poseStack, float radius,
                                 List<EntityRenderState.ShadowPiece> pieces) {
        }

        @Override
        public void submitNameTag(PoseStack poseStack, Vec3 pos, int backgroundColor,
                                  Component name, boolean textShadow, int light,
                                  CameraRenderState camera) {
        }

        @Override
        public void submitText(PoseStack poseStack, float x, float y,
                               FormattedCharSequence text, boolean shadow,
                               Font.DisplayMode displayMode, int light, int color,
                               int backgroundColor, int packedLightCoords) {
        }

        @Override
        public void submitTextBackground(PoseStack poseStack, float x, float y,
                                         float width, float height, int color,
                                         Font.DisplayMode displayMode, int packedLightCoords) {
        }

        @Override
        public void submitFlame(PoseStack poseStack, EntityRenderState state,
                                Quaternionf rotation) {
        }

        @Override
        public void submitLeash(PoseStack poseStack, EntityRenderState.LeashState leashState) {
        }

        @Override
        public <S> void submitCrumblingOverlay(Model<? super S> model, S state,
                                               PoseStack poseStack, RenderType renderType,
                                               int lightCoords, int overlayCoords, int color,
                                               ModelFeatureRenderer.CrumblingOverlay overlay) {
        }

        @Override
        public void submitMovingBlock(PoseStack poseStack, MovingBlockRenderState state,
                                      int outlineColor) {
            unsupported = true;
        }

        @Override
        public void submitBlockModel(PoseStack poseStack, RenderType renderType,
                                     List<BlockStateModelPart> parts, int[] tintLayers,
                                     int lightCoords, int overlayCoords, int color) {
            unsupported = true;
        }

        @Override
        public void submitBreakingBlockModel(PoseStack poseStack,
                                             List<BlockStateModelPart> parts,
                                             int progress, boolean faceCulling) {
            unsupported = true;
        }

        @Override
        public void submitShapeOutline(PoseStack poseStack, VoxelShape shape,
                                       RenderType renderType, int color, float width,
                                       boolean depthWrite) {
            unsupported = true;
        }

        @Override
        public void submitItem(PoseStack poseStack, ItemDisplayContext context,
                               int lightCoords, int overlayCoords, int color,
                               int[] tintLayers, ItemQuads quads,
                               ItemStackRenderState.FoilType foilType) {
            unsupported = true;
        }

        @Override
        public void submitCustomGeometry(PoseStack poseStack, RenderType renderType,
                                         CustomGeometryRenderer renderer) {
            unsupported = true;
        }

        @Override
        public void submitQuadParticleGroup(QuadParticleRenderState state) {
        }

        @Override
        public void submitGizmoPrimitives(DrawableGizmoPrimitives.Group group,
                                          CameraRenderState camera, boolean depthWrite) {
        }
    }
}
