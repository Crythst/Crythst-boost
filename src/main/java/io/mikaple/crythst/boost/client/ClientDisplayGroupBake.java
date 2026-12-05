package io.mikaple.crythst.boost.client;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.mikaple.crythst.boost.BoostConfig;
import io.mikaple.crythst.boost.CrythstBoost;
import io.mikaple.crythst.boost.mixin.client.DisplayTickStateAccessor;
import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.entity.state.BlockDisplayEntityRenderState;
import net.minecraft.client.renderer.entity.state.DisplayEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/**
 * Bakes static block-display ride trees into one group-local mesh per
 * RenderType and replays it through {@code submitCustomGeometry}.
 *
 * <p>Only the safe subset is baked:</p>
 * <ul>
 *   <li>the root and all baked members are block displays with FIXED
 *       billboard;</li>
 *   <li>members are static (no pending update/interpolation);</li>
 *   <li>members share the root position (Axiom snaps them there and stores the
 *       visual offset in their transformation);</li>
 *   <li>the render type is an opaque {@code ENTITY} block/item sheet;</li>
 *   <li>no special model renderer.</li>
 * </ul>
 *
 * <p>Everything else keeps the vanilla per-entity path.</p>
 */
public final class ClientDisplayGroupBake {
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final double DEG_TO_RAD = Math.PI / 180.0;

    private static final Map<Entity, BakedGroup> CACHE = new WeakHashMap<>();
    private static final IdentityHashMap<Entity, DisplayEntityRenderState> STATES =
            new IdentityHashMap<>();
    private static final IdentityHashMap<DisplayEntityRenderState, BakedGroup> MEMBERS =
            new IdentityHashMap<>();
    private static final IdentityHashMap<DisplayEntityRenderState, BakedGroup> ROOTS =
            new IdentityHashMap<>();

    private static boolean runtimeFailed;

    private ClientDisplayGroupBake() {
    }

    public static void clearFrame() {
        STATES.clear();
        MEMBERS.clear();
        ROOTS.clear();
    }

    public static void clear() {
        CACHE.clear();
        clearFrame();
    }

    public static void record(Entity entity, Object state) {
        if (entity instanceof Display && state instanceof DisplayEntityRenderState displayState) {
            STATES.put(entity, displayState);
        }
    }

    public static BakedGroup member(DisplayEntityRenderState state) {
        return MEMBERS.get(state);
    }

    public static BakedGroup root(DisplayEntityRenderState state) {
        return ROOTS.get(state);
    }

    /**
     * Builds group bakes for the current frame. Runs after all visible entities
     * have been extracted and before submission.
     */
    public static void build() {
        BoostConfig config = BoostConfig.get();
        if (!config.clientDisplayGroupBake || runtimeFailed) {
            return;
        }
        try {
            buildUnchecked(config);
        } catch (Throwable t) {
            runtimeFailed = true;
            CrythstBoost.LOGGER.error(
                    "Display group baking failed; keeping the vanilla path", t);
        }
    }

    private static void buildUnchecked(BoostConfig config) {
        IdentityHashMap<Entity, List<Map.Entry<Entity, DisplayEntityRenderState>>> groups =
                new IdentityHashMap<>();
        for (Map.Entry<Entity, DisplayEntityRenderState> entry : STATES.entrySet()) {
            Entity root = entry.getKey().getRootVehicle();
            groups.computeIfAbsent(root, ignored -> new ArrayList<>()).add(entry);
        }

        for (Map.Entry<Entity, List<Map.Entry<Entity, DisplayEntityRenderState>>> group
                : groups.entrySet()) {
            Entity rootEntity = group.getKey();
            DisplayEntityRenderState rootState = STATES.get(rootEntity);
            if (rootState == null || !(rootEntity instanceof Display rootDisplay)) {
                continue;
            }
            if (rootEntity.isRemoved() || !isFixed(rootState) || !isStatic(rootEntity, rootState)) {
                continue;
            }
            List<Map.Entry<Entity, DisplayEntityRenderState>> entries = group.getValue();
            if (entries.size() < config.clientDisplayGroupBakeMinMembers) {
                continue;
            }
            int expectedBlocks = 0;
            for (Entity entity : rootEntity.getSelfAndPassengers().toList()) {
                if (entity instanceof Display.BlockDisplay) {
                    expectedBlocks++;
                }
            }
            int collectedBlocks = 0;
            for (Map.Entry<Entity, DisplayEntityRenderState> entry : entries) {
                if (entry.getKey() instanceof Display.BlockDisplay) {
                    collectedBlocks++;
                }
            }
            if (collectedBlocks != expectedBlocks) {
                continue;
            }

            long stamp = stamp(rootState, entries);
            BakedGroup bake = CACHE.get(rootEntity);
            if (bake == null || bake.stamp != stamp) {
                bake = bake(rootEntity, rootState, entries, stamp);
                if (bake.meshes.isEmpty() || bake.bakedMembers.isEmpty()) {
                    CACHE.remove(rootEntity);
                    continue;
                }
                CACHE.put(rootEntity, bake);
            }
            ROOTS.put(rootState, bake);
            for (Map.Entry<Entity, DisplayEntityRenderState> entry : entries) {
                if (bake.bakedMembers.contains(entry.getKey())) {
                    MEMBERS.put(entry.getValue(), bake);
                }
            }
        }
    }

    private static BakedGroup bake(Entity rootEntity, DisplayEntityRenderState rootState,
                                   List<Map.Entry<Entity, DisplayEntityRenderState>> entries,
                                   long stamp) {
        Quaternionf rootOrientation = orientation(rootState);
        Matrix4f inverseRoot = new Matrix4f().rotation(rootOrientation).invert();
        LinkedHashMap<RenderType, MeshBuilder> meshes = new LinkedHashMap<>();
        Set<Entity> bakedMembers = Collections.newSetFromMap(new IdentityHashMap<>());
        QuadInstance instance = new QuadInstance();
        instance.setOverlayCoords(OverlayTexture.NO_OVERLAY);
        PoseStack.Pose pose = new PoseStack.Pose();

        for (Map.Entry<Entity, DisplayEntityRenderState> entry : entries) {
            Entity entity = entry.getKey();
            if (entity == rootEntity || !(entity instanceof Display.BlockDisplay)) {
                continue;
            }
            DisplayEntityRenderState state = entry.getValue();
            if (!isFixed(state) || !isStatic(entity, state)) {
                continue;
            }
            // Axiom snaps group members to the root position; offsets live in
            // their own transformation. Anything else stays vanilla.
            if (Math.abs(state.x - rootState.x) > 1.0E-4
                    || Math.abs(state.y - rootState.y) > 1.0E-4
                    || Math.abs(state.z - rootState.z) > 1.0E-4) {
                continue;
            }
            if (!(state instanceof BlockDisplayEntityRenderState blockState)
                    || !(blockState.blockModel instanceof CrythstBlockModelSnapshot snapshot)) {
                continue;
            }
            List<BlockStateModelPart> parts = snapshot.crythstboost$modelParts();
            RenderType renderType = snapshot.crythstboost$renderType();
            if (parts == null || parts.isEmpty() || renderType == null
                    || renderType.hasBlending()
                    || !renderType.format().equals(DefaultVertexFormat.ENTITY)
                    || snapshot.crythstboost$specialRenderer() != null) {
                continue;
            }

            Matrix4f local = new Matrix4f(inverseRoot);
            local.rotate(orientation(state));
            var transformation = state.renderState.transformation()
                    .get(state.interpolationProgress);
            local.mul(transformation.getMatrix());
            Matrix4fc modelTransformation = snapshot.crythstboost$transformation();
            if (modelTransformation != null) {
                local.mul(modelTransformation);
            }

            int light = LightCoordsUtil.max(state.lightCoords,
                    snapshot.crythstboost$blockLightCoords());
            instance.setLightCoords(light);
            IntList tints = snapshot.crythstboost$tintLayers();

            MeshBuilder mesh = meshes.computeIfAbsent(renderType, ignored -> new MeshBuilder());
            pose.setIdentity();
            pose.mulPose(local);
            for (BlockStateModelPart part : parts) {
                for (Direction direction : DIRECTIONS) {
                    for (BakedQuad quad : part.getQuads(direction)) {
                        addQuad(mesh, pose, quad, tints, instance);
                    }
                }
                for (BakedQuad quad : part.getQuads(null)) {
                    addQuad(mesh, pose, quad, tints, instance);
                }
            }
            bakedMembers.add(entity);
        }

        return new BakedGroup(new Quaternionf(rootOrientation), meshes, bakedMembers, stamp);
    }

    private static void addQuad(MeshBuilder mesh, PoseStack.Pose pose, BakedQuad quad,
                                IntList tints, QuadInstance instance) {
        int tintIndex = quad.materialInfo().tintIndex();
        int color = tints != null && tintIndex >= 0 && tintIndex < tints.size()
                ? tints.getInt(tintIndex)
                : -1;
        instance.setColor(color);
        mesh.putBakedQuad(pose, quad, instance);
    }

    private static long stamp(DisplayEntityRenderState rootState,
                              List<Map.Entry<Entity, DisplayEntityRenderState>> entries) {
        long hash = 0x9E3779B97F4A7C15L;
        hash = hash * 31L + orientationBits(rootState);
        hash = hash * 31L + entries.size();
        for (Map.Entry<Entity, DisplayEntityRenderState> entry : entries) {
            DisplayEntityRenderState state = entry.getValue();
            hash = hash * 31L + System.identityHashCode(entry.getKey());
            hash = hash * 31L + System.identityHashCode(state.renderState);
            // Absolute position is applied by the root anchor at submit time,
            // so a pure translation must not invalidate the bake.
            hash = hash * 31L + Float.floatToIntBits(state.entityYRot);
            hash = hash * 31L + Float.floatToIntBits(state.entityXRot);
            hash = hash * 31L + Float.floatToIntBits(state.interpolationProgress);
            hash = hash * 31L + state.lightCoords;
            hash = hash * 31L + state.outlineColor;
            if (state instanceof BlockDisplayEntityRenderState blockState
                    && blockState.blockModel instanceof CrythstBlockModelSnapshot snapshot) {
                hash = hash * 31L + System.identityHashCode(snapshot.crythstboost$modelParts());
                hash = hash * 31L + System.identityHashCode(snapshot.crythstboost$renderType());
                hash = hash * 31L + System.identityHashCode(snapshot.crythstboost$tintLayers());
                hash = hash * 31L + snapshot.crythstboost$blockLightCoords();
                Matrix4fc matrix = snapshot.crythstboost$transformation();
                if (matrix != null) {
                    for (int i = 0; i < 16; i++) {
                        hash = hash * 31L + Float.floatToIntBits(matrix.get(i % 4, i / 4));
                    }
                }
            }
        }
        return hash;
    }

    private static long orientationBits(DisplayEntityRenderState state) {
        long hash = 17L;
        hash = hash * 31L + Float.floatToIntBits(state.entityYRot);
        hash = hash * 31L + Float.floatToIntBits(state.entityXRot);
        return hash;
    }

    private static boolean isFixed(DisplayEntityRenderState state) {
        return state.renderState != null
                && state.renderState.billboardConstraints()
                        == Display.BillboardConstraints.FIXED;
    }

    private static boolean isStatic(Entity entity, DisplayEntityRenderState state) {
        if (!(entity instanceof Display display) || display.isRemoved()) {
            return false;
        }
        if (state.renderState == null || state.renderState != display.renderState()) {
            return false;
        }
        if (state.interpolationProgress < 1.0F) {
            return false;
        }
        if (!(display instanceof DisplayTickStateAccessor stateAccessor)) {
            return false;
        }
        if (stateAccessor.crythstboost$updateRenderState()
                || stateAccessor.crythstboost$updateStartTick()
                || stateAccessor.crythstboost$updateInterpolationDuration()
                || display.getInterpolation().hasActiveInterpolation()) {
            return false;
        }
        int duration = stateAccessor.crythstboost$activeInterpolationDuration();
        return duration <= 0
                || display.tickCount - stateAccessor.crythstboost$interpolationStartTick()
                        >= duration;
    }

    private static Quaternionf orientation(DisplayEntityRenderState state) {
        float yaw = (float) (-state.entityYRot * DEG_TO_RAD);
        float pitch = (float) (state.entityXRot * DEG_TO_RAD);
        return new Quaternionf().rotationYXZ(yaw, pitch, 0.0F);
    }

    public static final class BakedGroup {
        private final Quaternionf rootOrientation;
        private final Map<RenderType, MeshBuilder> meshes;
        private final Set<Entity> bakedMembers;
        private final long stamp;

        private BakedGroup(Quaternionf rootOrientation, Map<RenderType, MeshBuilder> meshes,
                           Set<Entity> bakedMembers, long stamp) {
            this.rootOrientation = rootOrientation;
            this.meshes = meshes;
            this.bakedMembers = bakedMembers;
            this.stamp = stamp;
        }

        public Quaternionf rootOrientation() {
            return rootOrientation;
        }

        public void submit(SubmitNodeCollector collector, PoseStack poseStack) {
            for (Map.Entry<RenderType, MeshBuilder> entry : meshes.entrySet()) {
                collector.submitCustomGeometry(poseStack, entry.getKey(), entry.getValue()::replay);
            }
        }
    }

    private static final class MeshBuilder implements VertexConsumer {
        private float[] positions = new float[3 * 256];
        private float[] uvs = new float[2 * 256];
        private float[] normals = new float[3 * 256];
        private int[] colors = new int[256];
        private int[] overlays = new int[256];
        private int[] lights = new int[256];
        private int count;

        private void ensure() {
            if (count == colors.length) {
                int size = colors.length * 2;
                positions = java.util.Arrays.copyOf(positions, size * 3);
                uvs = java.util.Arrays.copyOf(uvs, size * 2);
                normals = java.util.Arrays.copyOf(normals, size * 3);
                colors = java.util.Arrays.copyOf(colors, size);
                overlays = java.util.Arrays.copyOf(overlays, size);
                lights = java.util.Arrays.copyOf(lights, size);
            }
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            ensure();
            int index = count++;
            positions[index * 3] = x;
            positions[index * 3 + 1] = y;
            positions[index * 3 + 2] = z;
            return this;
        }

        @Override
        public void addVertex(float x, float y, float z, int color, float u, float v,
                              int overlayCoords, int lightCoords,
                              float nx, float ny, float nz) {
            ensure();
            int index = count++;
            positions[index * 3] = x;
            positions[index * 3 + 1] = y;
            positions[index * 3 + 2] = z;
            uvs[index * 2] = u;
            uvs[index * 2 + 1] = v;
            normals[index * 3] = nx;
            normals[index * 3 + 1] = ny;
            normals[index * 3 + 2] = nz;
            colors[index] = color;
            overlays[index] = overlayCoords;
            lights[index] = lightCoords;
        }

        private int last() {
            return Math.max(0, count - 1);
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            colors[last()] = (a << 24) | (r << 16) | (g << 8) | b;
            return this;
        }

        @Override
        public VertexConsumer setColor(int color) {
            colors[last()] = color;
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            uvs[last() * 2] = u;
            uvs[last() * 2 + 1] = v;
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            overlays[last()] = (v & 0xFFFF) << 16 | (u & 0xFFFF);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            lights[last()] = (v & 0xFFFF) << 16 | (u & 0xFFFF);
            return this;
        }

        @Override
        public VertexConsumer setUv3(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            normals[last() * 3] = x;
            normals[last() * 3 + 1] = y;
            normals[last() * 3 + 2] = z;
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            return this;
        }

        public void replay(PoseStack.Pose pose, VertexConsumer buffer) {
            Matrix4f matrix = pose.pose();
            Vector3f position = new Vector3f();
            Vector3f normal = new Vector3f();
            for (int i = 0; i < count; i++) {
                matrix.transformPosition(positions[i * 3], positions[i * 3 + 1],
                        positions[i * 3 + 2], position);
                pose.transformNormal(normals[i * 3], normals[i * 3 + 1],
                        normals[i * 3 + 2], normal);
                buffer.addVertex(position.x, position.y, position.z, colors[i],
                        uvs[i * 2], uvs[i * 2 + 1], overlays[i], lights[i],
                        normal.x, normal.y, normal.z);
            }
        }
    }
}
