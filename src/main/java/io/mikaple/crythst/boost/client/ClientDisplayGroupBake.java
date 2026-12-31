package io.mikaple.crythst.boost.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.mikaple.crythst.boost.BoostConfig;
import io.mikaple.crythst.boost.CrythstBoost;
import io.mikaple.crythst.boost.mixin.client.DisplayTickStateAccessor;
import it.unimi.dsi.fastutil.ints.IntList;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.MeshView;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadView;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockModelRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.model.BlockModel;
import net.minecraft.client.renderer.entity.DisplayRenderer;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.renderer.entity.state.BlockDisplayEntityRenderState;
import net.minecraft.client.renderer.entity.state.DisplayEntityRenderState;
import net.minecraft.client.renderer.entity.state.ItemDisplayEntityRenderState;
import net.minecraft.client.renderer.entity.state.TextDisplayEntityRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.util.FormattedCharSink;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.WeakHashMap;

/**
 * Bakes static block-display ride trees into one group-local mesh per
 * RenderType, then reuses the baked mesh and the cached member render states
 * across frames while the group data is unchanged.
 *
 * <p>Only the safe subset is baked:</p>
 * <ul>
 *   <li>the root and all baked members are block displays with FIXED
 *       billboard;</li>
 *   <li>members are static (no pending update/interpolation);</li>
 *   <li>members share the root position (Axiom snaps them there);</li>
 *   <li>the render type is an opaque {@code ENTITY} block/item sheet;</li>
 *   <li>skull/player-head special models are captured through a cached
 *       model template and baked as ordinary head geometry.</li>
 * </ul>
 *
 * <p>Unsupported members and groups keep the vanilla per-entity path.</p>
 */
public final class ClientDisplayGroupBake {
    private static final Direction[] DIRECTIONS = Direction.values();
    private static final double DEG_TO_RAD = Math.PI / 180.0;

    private static final Map<Entity, BakedGroup> CACHE = new WeakHashMap<>();
    private static final Map<Entity, BakedGroup> MEMBER_LOOKUP = new WeakHashMap<>();
    /**
     * Cached extracted render states for standalone static block displays.
     * A display that is not part of a ride tree never enters a baked group, but
     * its block-model render state is still identical every frame, so the whole
     * per-frame extraction can be skipped and vanilla submit can reuse it.
     */
    private static final Map<Entity, SingleState> SINGLE_STATES = new WeakHashMap<>();
    /** Resolved block-display models shared by every member using a state. */
    private static final Map<BlockState, ResolvedModel> RESOLVED_MODELS = new WeakHashMap<>();
    private static final IdentityHashMap<Entity, DisplayEntityRenderState> STATES =
            new IdentityHashMap<>();
    private static final IdentityHashMap<DisplayEntityRenderState, BakedGroup> MEMBERS =
            new IdentityHashMap<>();
    private static final IdentityHashMap<DisplayEntityRenderState, BakedGroup> ROOTS =
            new IdentityHashMap<>();

    private static Field reflectivePartsField;
    private static Field reflectiveMeshField;
    private static boolean loggedMeshField;
    private static boolean loggedReflectiveField;
    private static boolean loggedResolveSuccess;
    private static boolean loggedFieldDump;
    private static boolean loggedReasonSummary;
    private static boolean loggedBakeSummary;
    private static boolean loggedResolveFailure;
    private static boolean loggedNoEligibleDetail;
    private static boolean loggedSkippedDetail;
    private static final int VALIDATE_INTERVAL = 4;

    private static long frame;
    private static boolean runtimeFailed;
    private static Object lastLevel;
    private static boolean loggedBake;
    private static boolean loggedReuse;
    private static boolean loggedScan;

    private ClientDisplayGroupBake() {
    }

    /** Drops cached groups when the client switches level/dimension. */
    public static void checkLevel(Object level) {
        if (lastLevel != level) {
            lastLevel = level;
            clear();
        }
    }

    public static void clearFrame() {
        frame++;
        STATES.clear();
        MEMBERS.clear();
        ROOTS.clear();
    }

    public static void clear() {
        for (BakedGroup group : CACHE.values()) {
            group.close();
        }
        CACHE.clear();
        MEMBER_LOOKUP.clear();
        SINGLE_STATES.clear();
        RESOLVED_MODELS.clear();
        clearFrame();
        ClientHeadModelCache.clear();
        ClientHeadAtlas.reset();
        ClientDisplayGroupGpuRenderer.clear();
    }

    public static void record(Entity entity, Object state) {
        if (!(entity instanceof Display) || !(state instanceof DisplayEntityRenderState displayState)) {
            return;
        }
        if (!entity.isVehicle() && !entity.isPassenger()) {
            rememberSingle(entity, displayState);
            return;
        }
        if (entity.isPassenger()) {
            BakedGroup group = MEMBER_LOOKUP.get(entity);
            if (group != null && group.valid) {
                return;
            }
        }
        STATES.put(entity, displayState);
    }

    /**
     * Keeps the extracted state of a standalone static block display so later
     * frames can reuse it instead of re-running the display extractor. The
     * state is only stored for FIXED, fully-interpolated block displays; any
     * data update, movement or interpolation invalidates it via {@link #isStatic}.
     */
    private static boolean isItemSkinReady(Entity entity) {
        if (!(entity instanceof Display.ItemDisplay itemDisplay)) {
            return true;
        }
        var itemRenderState = itemDisplay.itemRenderState();
        if (itemRenderState == null) {
            return false;
        }
        ItemStack stack = itemRenderState.itemStack();
        ResolvableProfile profile = stack.get(DataComponents.PROFILE);
        if (profile == null) {
            return true;
        }
        try {
            return Minecraft.getInstance().playerSkinRenderCache().lookup(profile).isDone();
        } catch (Throwable t) {
            return true;
        }
    }

    private static void rememberSingle(Entity entity, DisplayEntityRenderState state) {
        if (!BoostConfig.get().clientDisplayGroupBake
                || !(entity instanceof Display.BlockDisplay
                        || entity instanceof Display.ItemDisplay)
                || !isFixed(state) || !isStatic(entity, state)) {
            SINGLE_STATES.remove(entity);
            return;
        }
        BlockState blockState = null;
        ItemStack itemStack = null;
        ItemDisplayContext itemTransform = null;
        if (entity instanceof Display.BlockDisplay blockDisplay) {
            var blockRenderState = blockDisplay.blockRenderState();
            blockState = blockRenderState != null ? blockRenderState.blockState() : null;
            if (blockState == null) {
                SINGLE_STATES.remove(entity);
                return;
            }
        } else {
            Display.ItemDisplay itemDisplay = (Display.ItemDisplay) entity;
            var itemRenderState = itemDisplay.itemRenderState();
            if (itemRenderState == null
                    || !isItemSkinReady(entity)
                    || !(state instanceof ItemDisplayEntityRenderState itemState)
                    || itemState.item.isAnimated()) {
                SINGLE_STATES.remove(entity);
                return;
            }
            itemStack = itemRenderState.itemStack().copy();
            itemTransform = itemRenderState.itemTransform();
        }
        SINGLE_STATES.put(entity, new SingleState(state, state.renderState, blockState,
                itemStack, itemTransform, entity.getYRot(), entity.getXRot()));
    }

    private static DisplayEntityRenderState cachedSingle(Entity entity) {
        if (!BoostConfig.get().clientDisplayGroupBake
                || !(entity instanceof Display.BlockDisplay
                        || entity instanceof Display.ItemDisplay)) {
            return null;
        }
        SingleState cached = SINGLE_STATES.get(entity);
        if (cached == null) {
            return null;
        }
        boolean sameData;
        if (entity instanceof Display.BlockDisplay blockDisplay) {
            var blockRenderState = blockDisplay.blockRenderState();
            BlockState blockState = blockRenderState != null ? blockRenderState.blockState() : null;
            sameData = cached.blockState() == blockState;
        } else {
            Display.ItemDisplay itemDisplay = (Display.ItemDisplay) entity;
            var itemRenderState = itemDisplay.itemRenderState();
            sameData = itemRenderState != null
                    && cached.itemTransform() == itemRenderState.itemTransform()
                    && cached.itemStack() != null
                    && ItemStack.matches(cached.itemStack(), itemRenderState.itemStack());
        }
        Display display = (Display) entity;
        if (!sameData
                || cached.renderState() != display.renderState()
                || cached.yaw() != display.getYRot()
                || cached.pitch() != display.getXRot()
                || !isStatic(display, cached.state())) {
            SINGLE_STATES.remove(entity);
            return null;
        }
        return cached.state();
    }

    public static BakedGroup member(DisplayEntityRenderState state) {
        return MEMBERS.get(state);
    }

    public static BakedGroup root(DisplayEntityRenderState state) {
        return ROOTS.get(state);
    }

    /**
     * Returns the cached render state for a baked member, skipping the whole
     * per-frame extraction. Returns null when the group must be re-extracted.
     */
    public static DisplayEntityRenderState cachedMemberState(Entity entity) {
        if (!entity.isVehicle() && !entity.isPassenger()) {
            return cachedSingle(entity);
        }
        BakedGroup group = MEMBER_LOOKUP.get(entity);
        if (group == null) {
            return null;
        }
        refresh(group);
        return group.valid ? group.memberStates.get(entity) : null;
    }

    /**
     * Whether this entity is already merged into a valid baked group. Such a
     * member does not need its own visibility check, extraction or submit.
     * Standalone displays are never merged; they stay visible and submit
     * normally with a cached extraction state.
     */
    public static boolean isBakedMember(Entity entity) {
        if (!(entity instanceof Display) || (!entity.isVehicle() && !entity.isPassenger())) {
            return false;
        }
        BakedGroup group = MEMBER_LOOKUP.get(entity);
        if (group == null) {
            return false;
        }
        refresh(group);
        return group.valid;
    }

    private static void refresh(BakedGroup group) {
        if (group.validatedFrame == frame) {
            return;
        }
        long version = rootVersion(group.root);
        if (group.valid && frame - group.lastFullValidationFrame < VALIDATE_INTERVAL
                && version == group.rootVersion) {
            group.validatedFrame = frame;
            return;
        }
        group.valid = validate(group);
        group.validatedFrame = frame;
        group.lastFullValidationFrame = frame;
        group.rootVersion = version;
    }

    private static long rootVersion(Entity root) {
        long hash = System.identityHashCode(root);
        hash = hash * 31L + root.getPassengers().size();
        return hash;
    }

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

    private static List<Entity> collectTree(Entity root) {
        List<Entity> out = new ArrayList<>();
        ArrayDeque<Entity> stack = new ArrayDeque<>();
        stack.push(root);
        while (!stack.isEmpty()) {
            Entity entity = stack.pop();
            out.add(entity);
            for (Entity passenger : entity.getPassengers()) {
                stack.push(passenger);
            }
        }
        return out;
    }

    private static int[] treeCounts(List<Entity> tree) {
        int displays = 0;
        int blocks = 0;
        for (Entity entity : tree) {
            if (entity instanceof Display) {
                displays++;
            }
            if (entity instanceof Display.BlockDisplay) {
                blocks++;
            }
        }
        return new int[]{displays, blocks};
    }

    private static void reject(Map<String, Integer> reasons, String reason) {
        reasons.merge(reason, 1, Integer::sum);
    }

    private static void buildUnchecked(BoostConfig config) {
        IdentityHashMap<Entity, List<Map.Entry<Entity, DisplayEntityRenderState>>> groups =
                new IdentityHashMap<>();
        int bakedGroups = 0;
        int bakedEntities = 0;
        int leftVanilla = 0;
        Map<String, Integer> reasons = new HashMap<>();
        IdentityHashMap<Entity, Boolean> validRoots = new IdentityHashMap<>();

        // Reuse already-valid bakes first; this also lets us skip their whole
        // subtree while bucketing the remaining entities.
        for (BakedGroup group : CACHE.values()) {
            Entity root = group.root;
            if (root == null || root.isRemoved() || !STATES.containsKey(root)) {
                continue;
            }
            refresh(group);
            if (!group.valid) {
                continue;
            }
            DisplayEntityRenderState rootState = STATES.get(root);
            ROOTS.put(rootState, group);
            validRoots.put(root, Boolean.TRUE);
            for (Entity member : group.memberList) {
                DisplayEntityRenderState memberState = group.memberStates.get(member);
                if (memberState != null) {
                    MEMBERS.put(memberState, group);
                }
            }
            if (!loggedReuse) {
                loggedReuse = true;
                CrythstBoost.LOGGER.debug(
                        "Reusing baked display group: {} members, {} render types",
                        group.memberList.size(), group.meshes.size());
            }
            bakedGroups++;
            bakedEntities += group.memberList.size();
            leftVanilla += group.totalDisplays - group.memberList.size();
        }

        for (Map.Entry<Entity, DisplayEntityRenderState> entry : STATES.entrySet()) {
            Entity entity = entry.getKey();
            // Single-entity groups can never be baked; skip them before the
            // root lookup.
            if (!entity.isVehicle() && !entity.isPassenger()) {
                continue;
            }
            Entity root = entity.getRootVehicle();
            if (validRoots.containsKey(root)) {
                continue;
            }
            groups.computeIfAbsent(root, ignored -> new ArrayList<>()).add(entry);
        }

        if (!loggedScan && !groups.isEmpty()) {
            loggedScan = true;
            logScan(groups);
        }

        for (Map.Entry<Entity, List<Map.Entry<Entity, DisplayEntityRenderState>>> group
                : groups.entrySet()) {
            Entity rootEntity = group.getKey();
            DisplayEntityRenderState rootState = STATES.get(rootEntity);
            if (rootState == null || !(rootEntity instanceof Display) || rootEntity.isRemoved()) {
                reject(reasons, group.getValue().size() >= 2
                        ? "root-missing-or-not-display" : "too-small");
                continue;
            }

            List<Map.Entry<Entity, DisplayEntityRenderState>> entries = group.getValue();
            if (entries.size() < config.clientDisplayGroupBakeMinMembers) {
                reject(reasons, "too-small");
                continue;
            }
            int expectedBlocks = treeCounts(collectTree(rootEntity))[1];
            int collectedBlocks = 0;
            for (Map.Entry<Entity, DisplayEntityRenderState> entry : entries) {
                if (entry.getKey() instanceof Display.BlockDisplay) {
                    collectedBlocks++;
                }
            }
            if (collectedBlocks != expectedBlocks) {
                reject(reasons, "missing-members");
                continue;
            }

            long stamp = stamp(rootState, entries);
            BakedGroup bake = CACHE.get(rootEntity);
            if (bake == null || bake.stamp != stamp || !bake.valid) {
                bake = bake(rootEntity, rootState, entries, stamp);
                if (bake.meshes.isEmpty() || bake.memberList.isEmpty()) {
                    BakedGroup removed = CACHE.remove(rootEntity);
                    if (removed != null) {
                        removed.close();
                        for (Entity member : removed.memberList) {
                            MEMBER_LOOKUP.remove(member);
                        }
                    }
                    reject(reasons, "no-eligible-members");
                    continue;
                }
                BakedGroup old = CACHE.put(rootEntity, bake);
                if (old != null) {
                    old.close();
                    for (Entity member : old.memberList) {
                        MEMBER_LOOKUP.remove(member);
                    }
                }
                for (Entity member : bake.memberList) {
                    MEMBER_LOOKUP.put(member, bake);
                }
                if (!loggedBake) {
                    loggedBake = true;
                    CrythstBoost.LOGGER.debug(
                            "Baked display group: {} members, {} render types",
                            bake.memberList.size(), bake.meshes.size());
                }
                bake.valid = true;
                bake.validatedFrame = frame;
                bake.lastFullValidationFrame = frame;
                bake.rootVersion = rootVersion(rootEntity);
            }
            bakedGroups++;
            bakedEntities += bake.memberList.size();
            leftVanilla += bake.totalDisplays - bake.memberList.size();
            ROOTS.put(rootState, bake);
            for (Map.Entry<Entity, DisplayEntityRenderState> entry : entries) {
                if (bake.bakedMembers.contains(entry.getKey())) {
                    MEMBERS.put(entry.getValue(), bake);
                }
            }
        }

        if (!loggedReasonSummary && !groups.isEmpty()) {
            loggedReasonSummary = true;
            CrythstBoost.LOGGER.debug(
                    "Display bake rejections: groups={} reasons={}", groups.size(), reasons);
        }
        if (!loggedBakeSummary && (bakedGroups > 0 || !groups.isEmpty())) {
            loggedBakeSummary = true;
            CrythstBoost.LOGGER.info(
                    "Display bake summary: states={} groups={} bakedGroups={} "
                            + "bakedEntities={} leftVanilla={} reasons={}",
                    STATES.size(), groups.size(), bakedGroups, bakedEntities,
                    leftVanilla, reasons);
        }
    }

    private static void logScan(
            IdentityHashMap<Entity, List<Map.Entry<Entity, DisplayEntityRenderState>>> groups) {
        try {
            StringBuilder out = new StringBuilder("Display group scan: states=")
                    .append(STATES.size()).append(" groups=").append(groups.size());
            int count = 0;
            for (Map.Entry<Entity, List<Map.Entry<Entity, DisplayEntityRenderState>>> group
                    : groups.entrySet()) {
                if (count++ >= 3) {
                    break;
                }
                Entity root = group.getKey();
                DisplayEntityRenderState rootState = STATES.get(root);
                out.append("\n  root=").append(root.getType())
                        .append(" entries=").append(group.getValue().size());
                if (rootState != null) {
                    out.append(" billboard=")
                            .append(rootState.renderState != null
                                    ? rootState.renderState.billboardConstraints() : null)
                            .append(" progress=").append(rootState.interpolationProgress)
                            .append(" static=").append(isStatic(root, rootState));
                }
                int expected = treeCounts(collectTree(root))[1];
                int collected = 0;
                for (Map.Entry<Entity, DisplayEntityRenderState> entry : group.getValue()) {
                    if (entry.getKey() instanceof Display.BlockDisplay) {
                        collected++;
                    }
                }
                out.append(" blocks=").append(collected).append('/').append(expected);
                int shown = 0;
                for (Map.Entry<Entity, DisplayEntityRenderState> entry : group.getValue()) {
                    if (shown++ >= 5) {
                        break;
                    }
                    Entity member = entry.getKey();
                    DisplayEntityRenderState state = entry.getValue();
                    out.append("\n    member=").append(member.getType());
                    if (member instanceof Display.BlockDisplay
                            && state instanceof BlockDisplayEntityRenderState blockState) {
                        out.append(" billboard=")
                                .append(state.renderState != null
                                        ? state.renderState.billboardConstraints() : null)
                                .append(" progress=").append(state.interpolationProgress)
                                .append(" static=").append(isStatic(member, state))
                                .append(" dpos=")
                                .append(rootState != null ? state.x - rootState.x : 0)
                                .append(',')
                                .append(rootState != null ? state.y - rootState.y : 0)
                                .append(',')
                                .append(rootState != null ? state.z - rootState.z : 0);
                        if (blockState.blockModel instanceof CrythstBlockModelSnapshot snapshot) {
                            RenderType renderType = snapshot.crythstboost$renderType();
                            out.append(" rt=").append(renderType)
                                    .append(" blend=").append(renderType != null
                                            && renderType.hasBlending())
                                    .append(" fmt=").append(renderType != null
                                            ? renderType.format() : null)
                                    .append(" special=").append(
                                            snapshot.crythstboost$specialRenderer() != null)
                                    .append(" parts=").append(
                                            snapshot.crythstboost$modelParts() != null
                                                    ? snapshot.crythstboost$modelParts().size()
                                                    : -1);
                        }
                    }
                }
            }
            int blockMembers = 0;
            int itemMembers = 0;
            int textMembers = 0;
            int otherMembers = 0;
            int blockWithParts = 0;
            int blockSpecial = 0;
            int blockBlend = 0;
            int blockNotEntity = 0;
            for (List<Map.Entry<Entity, DisplayEntityRenderState>> group : groups.values()) {
                for (Map.Entry<Entity, DisplayEntityRenderState> entry : group) {
                    Entity member = entry.getKey();
                    if (member instanceof Display.BlockDisplay blockDisplay) {
                        blockMembers++;
                        var blockRenderState = blockDisplay.blockRenderState();
                        ResolvedModel resolved = resolve(blockRenderState != null
                                ? blockRenderState.blockState() : null);
                        if (resolved != null) {
                            if ((resolved.mesh != null && resolved.mesh.size() > 0)
                                    || (resolved.parts != null && !resolved.parts.isEmpty())) {
                                blockWithParts++;
                            }
                            if (resolved.specialRenderer != null) {
                                blockSpecial++;
                            }
                            if (resolved.renderType != null && resolved.renderType.hasBlending()) {
                                blockBlend++;
                            }
                            if (resolved.renderType == null
                                    || !resolved.renderType.format().equals(DefaultVertexFormat.ENTITY)) {
                                blockNotEntity++;
                            }
                        }
                    } else if (member instanceof Display.ItemDisplay) {
                        itemMembers++;
                    } else if (member instanceof Display.TextDisplay) {
                        textMembers++;
                    } else {
                        otherMembers++;
                    }
                }
            }
            int withMembers = 0;
            int maxEntries = 0;
            int totalEntries = 0;
            int fixedRoots = 0;
            int staticRoots = 0;
            int bakeable = 0;
            int eligibleMembers = 0;
            for (Map.Entry<Entity, List<Map.Entry<Entity, DisplayEntityRenderState>>> group
                    : groups.entrySet()) {
                Entity root = group.getKey();
                DisplayEntityRenderState rootState = STATES.get(root);
                int size = group.getValue().size();
                totalEntries += size;
                maxEntries = Math.max(maxEntries, size);
                if (size > 1) {
                    withMembers++;
                }
                boolean fixed = rootState != null && isFixed(rootState);
                boolean rootStatic = rootState != null && isStatic(root, rootState);
                if (fixed) {
                    fixedRoots++;
                }
                if (rootStatic) {
                    staticRoots++;
                }
                boolean ok = fixed && rootStatic && size >= 2;
                int groupEligible = 0;
                for (Map.Entry<Entity, DisplayEntityRenderState> entry : group.getValue()) {
                    Entity member = entry.getKey();
                    if (!(member instanceof Display.BlockDisplay)) {
                        continue;
                    }
                    DisplayEntityRenderState state = entry.getValue();
                    if (!isFixed(state) || !isStatic(member, state)) {
                        ok = false;
                        continue;
                    }
                    if (rootState != null
                            && (Math.abs(state.x - rootState.x) > 1.0E-4
                            || Math.abs(state.y - rootState.y) > 1.0E-4
                            || Math.abs(state.z - rootState.z) > 1.0E-4)) {
                        ok = false;
                        continue;
                    }
                    if (member instanceof Display.BlockDisplay blockDisplay) {
                        var blockRenderState = blockDisplay.blockRenderState();
                        ResolvedModel resolved = resolve(blockRenderState != null
                                ? blockRenderState.blockState() : null);
                        if (resolved == null || resolved.renderType == null
                                || resolved.renderType.hasBlending()
                                || !resolved.renderType.format().equals(DefaultVertexFormat.ENTITY)
                                || resolved.specialRenderer != null
                                || ((resolved.mesh == null || resolved.mesh.size() == 0)
                                && (resolved.parts == null || resolved.parts.isEmpty()))) {
                            continue;
                        }
                        groupEligible++;
                    }
                }
                eligibleMembers += groupEligible;
                if (ok && groupEligible > 0) {
                    bakeable++;
                }
            }
            Map.Entry<Entity, List<Map.Entry<Entity, DisplayEntityRenderState>>> largest = null;
            for (Map.Entry<Entity, List<Map.Entry<Entity, DisplayEntityRenderState>>> group
                    : groups.entrySet()) {
                if (largest == null || group.getValue().size() > largest.getValue().size()) {
                    largest = group;
                }
            }
            if (largest != null && largest.getValue().size() > 1) {
                DisplayEntityRenderState largestRoot = STATES.get(largest.getKey());
                out.append("\n  largest=").append(largest.getKey().getType())
                        .append(" entries=").append(largest.getValue().size());
                if (largestRoot != null) {
                    out.append(" billboard=")
                            .append(largestRoot.renderState != null
                                    ? largestRoot.renderState.billboardConstraints() : null)
                            .append(" progress=").append(largestRoot.interpolationProgress)
                            .append(" static=").append(isStatic(largest.getKey(), largestRoot));
                }
                int shown = 0;
                for (Map.Entry<Entity, DisplayEntityRenderState> entry : largest.getValue()) {
                    if (shown++ >= 10) {
                        break;
                    }
                    Entity member = entry.getKey();
                    DisplayEntityRenderState state = entry.getValue();
                    out.append("\n    big=").append(member.getType());
                    if (member instanceof Display.BlockDisplay blockDisplay) {
                        var blockRenderState = blockDisplay.blockRenderState();
                        out.append(" blockState=")
                                .append(blockRenderState != null ? blockRenderState.blockState() : null);
                    }
                    if (state instanceof BlockDisplayEntityRenderState blockState) {
                        out.append(" empty=").append(blockState.blockModel.isEmpty())
                                .append(" parts=")
                                .append(blockState.blockModel != null
                                        ? (modelParts(blockState.blockModel) != null
                                                ? modelParts(blockState.blockModel).size() : -1)
                                        : -2)
                                .append(" special=")
                                .append(blockState.blockModel instanceof CrythstBlockModelSnapshot snapshot
                                        && snapshot.crythstboost$specialRenderer() != null)
                                .append(" rt=")
                                .append(blockState.blockModel instanceof CrythstBlockModelSnapshot snapshot
                                        ? snapshot.crythstboost$renderType() : null)
                                .append(" progress=").append(state.interpolationProgress)
                                .append(" static=").append(isStatic(member, state));
                    }
                }
            }
            out.append("\n  types: block=").append(blockMembers)
                    .append(" item=").append(itemMembers)
                    .append(" text=").append(textMembers)
                    .append(" other=").append(otherMembers)
                    .append(" blocksWithParts=").append(blockWithParts)
                    .append(" blocksSpecial=").append(blockSpecial)
                    .append(" blocksBlend=").append(blockBlend)
                    .append(" blocksNotEntity=").append(blockNotEntity);
            out.append("\n  summary: entries>1=").append(withMembers)
                    .append(" maxEntries=").append(maxEntries)
                    .append(" totalEntries=").append(totalEntries)
                    .append(" fixedRoots=").append(fixedRoots)
                    .append(" staticRoots=").append(staticRoots)
                    .append(" bakeable=").append(bakeable)
                    .append(" eligibleMembers=").append(eligibleMembers);
            CrythstBoost.LOGGER.debug(out.toString());
        } catch (Throwable t) {
            CrythstBoost.LOGGER.warn("Display group scan failed", t);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<BlockStateModelPart> modelParts(BlockModelRenderState model) {
        if (model instanceof CrythstBlockModelSnapshot snapshot) {
            List<BlockStateModelPart> parts = snapshot.crythstboost$modelParts();
            if (parts != null) {
                return parts;
            }
        }
        if (reflectivePartsField == null) {
            for (Field field : BlockModelRenderState.class.getDeclaredFields()) {
                if (List.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    reflectivePartsField = field;
                    break;
                }
            }
            if (!loggedReflectiveField) {
                loggedReflectiveField = true;
                CrythstBoost.LOGGER.debug("Display modelParts fallback field: {}",
                        reflectivePartsField != null ? reflectivePartsField.getName() : "none");
            }
        }
        if (reflectivePartsField == null) {
            return null;
        }
        try {
            return (List<BlockStateModelPart>) reflectivePartsField.get(model);
        } catch (Throwable t) {
            return null;
        }
    }

    private static MeshView mesh(BlockModelRenderState model) {
        if (reflectiveMeshField == null) {
            for (Field field : BlockModelRenderState.class.getDeclaredFields()) {
                if (MeshView.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    reflectiveMeshField = field;
                    break;
                }
            }
            if (!loggedMeshField) {
                loggedMeshField = true;
                CrythstBoost.LOGGER.debug("Display mesh fallback field: {}",
                        reflectiveMeshField != null ? reflectiveMeshField.getName() : "none");
            }
        }
        if (reflectiveMeshField == null) {
            return null;
        }
        try {
            return (MeshView) reflectiveMeshField.get(model);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void dumpFields(Object object, String label) {
        try {
            Class<?> type = object.getClass();
            StringBuilder out = new StringBuilder("Display field dump [")
                    .append(label).append("] class=").append(type.getName());
            for (Class<?> current = type; current != null && current != Object.class;
                    current = current.getSuperclass()) {
                for (Field field : current.getDeclaredFields()) {
                    if (field.isSynthetic()) {
                        continue;
                    }
                    field.setAccessible(true);
                    Object value;
                    try {
                        value = field.get(object);
                    } catch (Throwable t) {
                        value = "<error>";
                    }
                    out.append("\n  ").append(current.getSimpleName()).append('.')
                            .append(field.getName()).append(" : ")
                            .append(field.getType().getName()).append(" = ")
                            .append(describe(value));
                }
            }
            CrythstBoost.LOGGER.debug(out.toString());
        } catch (Throwable t) {
            CrythstBoost.LOGGER.warn("Display field dump failed: {}", label, t);
        }
    }

    private static String describe(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof MeshView mesh) {
            return "MeshView(" + mesh.getClass().getSimpleName() + ", size=" + mesh.size() + ")";
        }
        if (value instanceof java.util.Collection<?> collection) {
            return collection.getClass().getSimpleName() + "(size=" + collection.size() + ")";
        }
        if (value instanceof IntList list) {
            return "IntList(size=" + list.size() + ")";
        }
        if (value instanceof Matrix4fc) {
            return "Matrix4fc";
        }
        if (value instanceof String string) {
            return '"' + string + '"';
        }
        return String.valueOf(value);
    }

    private record ResolvedModel(List<BlockStateModelPart> parts, MeshView mesh,
                                 RenderType renderType,
                                 Matrix4fc transformation, IntList tintLayers,
                                 SpecialModelRenderer<?> specialRenderer,
                                 Matrix4fc specialRendererTransformation,
                                 int blockLightCoords) {
    }

    private static ResolvedModel resolve(BlockState blockState) {
        if (blockState == null || blockState.isAir()) {
            return null;
        }
        ResolvedModel cached = RESOLVED_MODELS.get(blockState);
        if (cached != null) {
            return cached;
        }
        try {
            BlockModelRenderState resolved = new BlockModelRenderState();
            BlockModel model = Minecraft.getInstance().getModelManager()
                    .getBlockModelSet().get(blockState);
            model.update(resolved, blockState, DisplayRenderer.BLOCK_DISPLAY_CONTEXT, 42L);
            if (!(resolved instanceof CrythstBlockModelSnapshot snapshot)) {
                if (!loggedResolveFailure) {
                    loggedResolveFailure = true;
                    CrythstBoost.LOGGER.warn(
                            "Display model resolve: BlockModelRenderState is not a Crythst snapshot");
                }
                return null;
            }
            if (!loggedFieldDump) {
                loggedFieldDump = true;
                dumpFields(resolved, "BlockModelRenderState");
                dumpFields(model, "BlockModel");
            }
            List<BlockStateModelPart> parts = modelParts(resolved);
            MeshView mesh = mesh(resolved);
            if (!loggedResolveSuccess) {
                loggedResolveSuccess = true;
                CrythstBoost.LOGGER.debug(
                        "Display model resolve OK: state={} empty={} parts={} mesh={} rt={} special={}",
                        blockState, resolved.isEmpty(),
                        parts != null ? parts.size() : -1,
                        mesh != null ? mesh.size() : -1,
                        snapshot.crythstboost$renderType(),
                        snapshot.crythstboost$specialRenderer() != null);
            }
            ResolvedModel result = new ResolvedModel(parts, mesh,
                    snapshot.crythstboost$renderType(),
                    snapshot.crythstboost$transformation(), snapshot.crythstboost$tintLayers(),
                    snapshot.crythstboost$specialRenderer(),
                    snapshot.crythstboost$specialRendererTransformation(),
                    snapshot.crythstboost$blockLightCoords());
            RESOLVED_MODELS.put(blockState, result);
            return result;
        } catch (Throwable t) {
            if (!loggedResolveFailure) {
                loggedResolveFailure = true;
                CrythstBoost.LOGGER.error("Display model resolve failed", t);
            }
            return null;
        }
    }

    private static BakedGroup bake(Entity rootEntity, DisplayEntityRenderState rootState,
                                   List<Map.Entry<Entity, DisplayEntityRenderState>> entries,
                                   long stamp) {
        Quaternionf rootOrientation = orientation(rootState);
        Matrix4f inverseRoot = new Matrix4f().rotation(rootOrientation).invert();
        LinkedHashMap<RenderType, MeshBuilder> meshes = new LinkedHashMap<>();
        List<Entity> memberList = new ArrayList<>();
        Set<Entity> bakedMembers = Collections.newSetFromMap(new IdentityHashMap<>());
        IdentityHashMap<Entity, DisplayEntityRenderState> memberStates = new IdentityHashMap<>();
        QuadInstance instance = new QuadInstance();
        instance.setOverlayCoords(OverlayTexture.NO_OVERLAY);
        PoseStack.Pose pose = new PoseStack.Pose();
        Map<String, Integer> skips = new HashMap<>();
        ClientHeadAtlas.beginBatch();
        boolean usedAtlas = false;
        boolean pendingSkin = false;
        List<ResolvableProfile> pendingProfiles = new ArrayList<>();
        int[] totals = treeCounts(collectTree(rootEntity));
        int totalDisplays = totals[0];
        int totalBlocks = totals[1];

        for (Map.Entry<Entity, DisplayEntityRenderState> entry : entries) {
            Entity entity = entry.getKey();
            if (entity == rootEntity || !(entity instanceof Display.BlockDisplay
                    || entity instanceof Display.ItemDisplay
                    || entity instanceof Display.TextDisplay)) {
                skips.merge("not-bakable-display", 1, Integer::sum);
                continue;
            }
            DisplayEntityRenderState state = entry.getValue();
            if (!isFixed(state) || !isStatic(entity, state)) {
                skips.merge("not-fixed-or-not-static", 1, Integer::sum);
                continue;
            }
            if (state.renderState == null) {
                skips.merge("missing-state", 1, Integer::sum);
                continue;
            }
            if (entity instanceof Display.TextDisplay) {
                if (!(state instanceof TextDisplayEntityRenderState textState)) {
                    skips.merge("text-missing-state", 1, Integer::sum);
                    continue;
                }
                Matrix4f textLocal = new Matrix4f(inverseRoot);
                textLocal.translate((float) (state.x - rootState.x),
                        (float) (state.y - rootState.y),
                        (float) (state.z - rootState.z));
                textLocal.rotate(orientation(state));
                textLocal.mul(state.renderState.transformation()
                        .get(state.interpolationProgress).getMatrix());
                TextBakeResult textResult = bakeTextDisplay(textState, textLocal,
                        meshes, skips);
                if (!textResult.ok()) {
                    skips.merge(textResult.reason(), 1, Integer::sum);
                    continue;
                }
                usedAtlas |= textResult.usedAtlas();
                pendingSkin |= textResult.pendingSkins();
                pendingProfiles.addAll(textResult.profiles());
                bakedMembers.add(entity);
                memberList.add(entity);
                memberStates.put(entity, state);
                continue;
            }

            ResolvedModel resolved = null;
            boolean special = false;
            boolean itemDisplay = false;
            ClientHeadModelCache.Template headTemplate = null;
            RenderType renderType;
            Matrix4fc modelTransformation = null;
            int baseLightCoords = state.lightCoords;
            if (entity instanceof Display.BlockDisplay blockDisplay) {
                var blockRenderState = blockDisplay.blockRenderState();
                resolved = resolve(blockRenderState != null
                        ? blockRenderState.blockState() : null);
                if (resolved == null) {
                    skips.merge("resolve-null", 1, Integer::sum);
                    continue;
                }
                special = resolved.specialRenderer != null;
                baseLightCoords = LightCoordsUtil.max(state.lightCoords,
                        resolved.blockLightCoords);
                if (special) {
                    if (!ClientHeadModelCache.isSupported(resolved.specialRenderer)) {
                        skips.merge("special-renderer", 1, Integer::sum);
                        continue;
                    }
                    headTemplate = ClientHeadModelCache.get(resolved.specialRenderer);
                    if (headTemplate == null || !headTemplate.isBakeable()) {
                        skips.merge("special-renderer-unsupported", 1, Integer::sum);
                        continue;
                    }
                    renderType = headTemplate.renderType();
                    modelTransformation = resolved.specialRendererTransformation;
                } else {
                    if (resolved.renderType == null || resolved.renderType.hasBlending()) {
                        skips.merge("render-type-null-or-blended", 1, Integer::sum);
                        continue;
                    }
                    if (!resolved.renderType.format().equals(DefaultVertexFormat.ENTITY)) {
                        skips.merge("render-type-not-entity", 1, Integer::sum);
                        continue;
                    }
                    renderType = resolved.renderType;
                    modelTransformation = resolved.transformation;
                }
            } else if (state instanceof ItemDisplayEntityRenderState itemState
                    && itemState.item != null && !itemState.item.isEmpty()
                    && !itemState.item.isAnimated()) {
                itemDisplay = true;
                if (!isItemSkinReady(entity)) {
                    pendingSkin = true;
                }
                headTemplate = ClientHeadModelCache.captureItem(itemState.item);
                if (headTemplate == null || !headTemplate.isBakeable()) {
                    skips.merge("item-display-not-bakeable", 1, Integer::sum);
                    continue;
                }
                renderType = headTemplate.renderType();
            } else {
                skips.merge("missing-state", 1, Integer::sum);
                continue;
            }
            ClientHeadAtlas.Tile atlasTile = null;
            if ((special || itemDisplay) && headTemplate != null) {
                Identifier sourceTexture = headTemplate.sourceTexture();
                if (sourceTexture != null && ClientHeadAtlas.isUsable()) {
                    try {
                        TextureHandle sourceHandle = Minecraft.getInstance()
                                .getTextureManager().getTexture(sourceTexture);
                        GpuTextureView sourceView = sourceHandle.textureView();
                        atlasTile = ClientHeadAtlas.tileFor(sourceView,
                                sourceHandle.sampler(), sourceTexture);
                        if (atlasTile != null) {
                            usedAtlas = true;
                            renderType = ClientHeadAtlas.renderType();
                        }
                    } catch (Throwable t) {
                        atlasTile = null;
                    }
                }
            }
            boolean hasMesh = resolved != null && resolved.mesh != null
                    && resolved.mesh.size() > 0;
            boolean hasParts = resolved != null && resolved.parts != null
                    && !resolved.parts.isEmpty();
            if (!special && !itemDisplay && !hasMesh && !hasParts) {
                skips.merge("empty-geometry", 1, Integer::sum);
                continue;
            }

            Matrix4f local = new Matrix4f(inverseRoot);
            // Axiom usually snaps members to the root, but some groups keep
            // per-member offsets. Fold the offset into the local transform so
            // those groups can bake too.
            local.translate((float) (state.x - rootState.x),
                    (float) (state.y - rootState.y), (float) (state.z - rootState.z));
            local.rotate(orientation(state));
            var transformation = state.renderState.transformation()
                    .get(state.interpolationProgress);
            local.mul(transformation.getMatrix());
            if (itemDisplay) {
                // ItemDisplayRenderer.submitInner rotates the item by PI around Y.
                local.rotateY((float) Math.PI);
            }
            if (modelTransformation != null) {
                local.mul(modelTransformation);
            }

            int light = baseLightCoords;
            instance.setLightCoords(light);
            IntList tints = resolved != null ? resolved.tintLayers : null;

            RenderType meshType = renderType;
            MeshBuilder meshBuilder = meshes.computeIfAbsent(meshType,
                    ignored -> new MeshBuilder(meshType));
            pose.setIdentity();
            pose.mulPose(local);
            if (special || itemDisplay) {
                if (atlasTile != null) {
                    headTemplate.render(ClientHeadAtlas.wrap(meshBuilder, atlasTile), pose, light);
                } else {
                    headTemplate.render(meshBuilder, pose, light);
                }
            } else if (hasMesh) {
                int submitLight = light;
                resolved.mesh.forEach(quad ->
                        addMeshQuad(meshBuilder, pose, quad, tints, submitLight));
            } else {
                List<BlockStateModelPart> parts = resolved.parts;
                for (BlockStateModelPart part : parts) {
                    for (Direction direction : DIRECTIONS) {
                        for (BakedQuad quad : part.getQuads(direction)) {
                            addQuad(meshBuilder, pose, quad, tints, instance);
                        }
                    }
                    for (BakedQuad quad : part.getQuads(null)) {
                        addQuad(meshBuilder, pose, quad, tints, instance);
                    }
                }
            }
            bakedMembers.add(entity);
            memberList.add(entity);
            memberStates.put(entity, state);
        }

        if (usedAtlas && !ClientHeadAtlas.finishBatch()) {
            meshes.clear();
            memberList.clear();
            bakedMembers.clear();
            memberStates.clear();
        }
        long dataVersion = dataVersion(rootEntity, memberList);
        if (meshes.isEmpty() && !loggedNoEligibleDetail && entries.size() >= 8) {
            loggedNoEligibleDetail = true;
            CrythstBoost.LOGGER.info(
                    "Display bake no-eligible detail: members={} skips={}",
                    entries.size(), skips);
        } else if (!loggedSkippedDetail && entries.size() >= 8
                && memberList.size() < entries.size()) {
            loggedSkippedDetail = true;
            CrythstBoost.LOGGER.info(
                    "Display bake partial detail: members={} baked={} skips={}",
                    entries.size(), memberList.size(), skips);
        }
        return new BakedGroup(rootEntity, new Quaternionf(rootOrientation), meshes, memberList,
                bakedMembers, memberStates, totalDisplays, totalBlocks,
                rootEntity.getPassengers().size(), dataVersion, stamp, pendingSkin,
                List.copyOf(pendingProfiles));
    }

    private record TextBakeResult(boolean ok, String reason, boolean usedAtlas,
                                  boolean pendingSkins, List<ResolvableProfile> profiles) {
        private static TextBakeResult skip(String reason) {
            return new TextBakeResult(false, reason, false, false, List.of());
        }
    }

    private static Field playerGlyphSkinField;

    private static boolean isProfileSkinReady(ResolvableProfile profile) {
        try {
            return Minecraft.getInstance().playerSkinRenderCache().lookup(profile).isDone();
        } catch (Throwable t) {
            return true;
        }
    }

    private static Identifier playerGlyphTexture(TextRenderable renderable) {
        try {
            if (playerGlyphSkinField == null) {
                playerGlyphSkinField = renderable.getClass().getDeclaredField("skin");
                playerGlyphSkinField.setAccessible(true);
            }
            Object value = playerGlyphSkinField.get(renderable);
            if (!(value instanceof Supplier<?> supplier)) {
                return null;
            }
            Object info = supplier.get();
            if (!(info instanceof PlayerSkinRenderCache.RenderInfo renderInfo)) {
                return null;
            }
            return renderInfo.playerSkin().body().texturePath();
        } catch (Throwable t) {
            return null;
        }
    }

    private static TextBakeResult bakeTextDisplay(TextDisplayEntityRenderState state,
                                                  Matrix4f baseLocal,
                                                  Map<RenderType, MeshBuilder> meshes,
                                                  Map<String, Integer> skips) {
        var textState = state.textRenderState;
        var info = state.cachedInfo;
        if (textState == null || info == null) {
            return TextBakeResult.skip("text-missing-state");
        }
        byte flags = textState.flags();
        boolean obfuscated = false;
        List<ResolvableProfile> profiles = new ArrayList<>();
        for (var line : info.lines()) {
            boolean result = line.contents().accept((position, style, codepoint) -> {
                if (style.isObfuscated()) {
                    return false;
                }
                if (style.getFont() instanceof FontDescription.PlayerSprite sprite) {
                    profiles.add(sprite.profile());
                }
                return true;
            });
            if (!result) {
                // The sink only aborts on obfuscated glyphs.
                obfuscated = true;
                break;
            }
        }
        if (obfuscated) {
            return TextBakeResult.skip("text-obfuscated");
        }
        var align = Display.TextDisplay.getAlign(flags);
        Font.DisplayMode mode = (flags & 2) != 0
                ? Font.DisplayMode.SEE_THROUGH : Font.DisplayMode.POLYGON_OFFSET;
        boolean dropShadow = (flags & 1) != 0;
        float progress = state.interpolationProgress;
        int textOpacity = (byte) textState.textOpacity().get(progress);
        int color = (textOpacity << 24) | 0xFFFFFF;
        int backgroundColor;
        if ((flags & 4) != 0) {
            float opacity = Minecraft.getInstance().gameRenderer.gameRenderState()
                    .optionsRenderState.getBackgroundOpacity(0.25f);
            backgroundColor = ((int) (opacity * 255.0f)) << 24;
        } else {
            backgroundColor = textState.backgroundColor().get(progress);
        }
        int width = info.width();
        int lineHeight = 10;
        int height = info.lines().size() * lineHeight - 1;
        if (info.lines().isEmpty() && backgroundColor == 0) {
            return TextBakeResult.skip("text-empty");
        }

        Matrix4f local = new Matrix4f(baseLocal);
        local.rotateY((float) Math.PI);
        local.scale(-0.025f, -0.025f, -0.025f);
        local.translate(1.0f - width / 2.0f, -height, 0.0f);

        Font font = Minecraft.getInstance().font;
        int light = state.lightCoords;
        boolean usedAtlas = false;
        if (backgroundColor != 0) {
            TextRenderable background = font.prepareBackground(-1.0f, -1.0f,
                    (float) width, (float) height, backgroundColor);
            usedAtlas |= emitTextRenderable(background, mode, local, light, meshes);
        }
        float y = 0.0f;
        for (var line : info.lines()) {
            float x = switch (align) {
                case LEFT -> 0.0f;
                case RIGHT -> width - line.width();
                case CENTER -> width / 2.0f - line.width() / 2.0f;
            };
            Font.PreparedText prepared = font.prepareText(line.contents(), x, y, color,
                    dropShadow, false, 0);
            List<TextRenderable> renderables = new ArrayList<>();
            prepared.visit(new Font.GlyphVisitor() {
                @Override
                public void acceptRenderable(TextRenderable renderable) {
                    renderables.add(renderable);
                }
            });
            for (TextRenderable renderable : renderables) {
                usedAtlas |= emitTextRenderable(renderable, mode, local, light, meshes);
            }
            y += lineHeight;
        }
        boolean pending = false;
        for (ResolvableProfile profile : profiles) {
            if (!isProfileSkinReady(profile)) {
                pending = true;
                break;
            }
        }
        return new TextBakeResult(true, null, usedAtlas, pending,
                pending ? List.copyOf(new java.util.LinkedHashSet<>(profiles)) : List.of());
    }

    private static boolean emitTextRenderable(TextRenderable renderable,
                                              Font.DisplayMode mode, Matrix4f local,
                                              int light, Map<RenderType, MeshBuilder> meshes) {
        if (renderable == null) {
            return false;
        }
        boolean playerGlyph = renderable.getClass().getName()
                .equals("net.minecraft.client.gui.font.PlayerGlyphProvider$Instance");
        if (playerGlyph && ClientHeadAtlas.isUsable()) {
            Identifier sourceTexture = playerGlyphTexture(renderable);
            if (sourceTexture != null) {
                try {
                    TextureHandle sourceHandle = Minecraft.getInstance()
                            .getTextureManager().getTexture(sourceTexture);
                    ClientHeadAtlas.Tile tile = ClientHeadAtlas.tileFor(
                            sourceHandle.textureView(), sourceHandle.sampler(), sourceTexture);
                    if (tile != null) {
                        RenderType atlasType = ClientHeadAtlas.textRenderType(mode);
                        MeshBuilder builder = meshes.computeIfAbsent(atlasType,
                                ignored -> new MeshBuilder(atlasType));
                        renderable.render(local, ClientHeadAtlas.wrap(builder, tile), light, false);
                        return true;
                    }
                } catch (Throwable ignored) {
                    // Fall back to the per-skin text render type below.
                }
            }
        }
        RenderType renderType = renderable.renderType(mode);
        if (renderType == null) {
            return false;
        }
        MeshBuilder builder = meshes.computeIfAbsent(renderType,
                ignored -> new MeshBuilder(renderType));
        renderable.render(local, builder, light, false);
        return false;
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

    private static void addMeshQuad(MeshBuilder mesh, PoseStack.Pose pose, QuadView quad,
                                    IntList tints, int submitLight) {
        int tintIndex = quad.tintIndex();
        int tint = tints != null && tintIndex >= 0 && tintIndex < tints.size()
                ? tints.getInt(tintIndex)
                : -1;
        boolean emissive = quad.emissive();
        Vector3fc faceNormal = quad.faceNormal();
        Vector3f position = new Vector3f();
        Vector3f normal = new Vector3f();
        for (int vertex = 0; vertex < 4; vertex++) {
            pose.pose().transformPosition(quad.x(vertex), quad.y(vertex), quad.z(vertex),
                    position);
            if (quad.hasNormal(vertex)) {
                pose.transformNormal(quad.normalX(vertex), quad.normalY(vertex),
                        quad.normalZ(vertex), normal);
            } else {
                pose.transformNormal(faceNormal.x(), faceNormal.y(), faceNormal.z(), normal);
            }
            int color = ARGB.multiply(quad.color(vertex), tint);
            int light = emissive ? 15728880
                    : LightCoordsUtil.max(quad.lightmap(vertex), submitLight);
            mesh.addVertex(position.x, position.y, position.z, color,
                    quad.u(vertex), quad.v(vertex), OverlayTexture.NO_OVERLAY, light,
                    normal.x, normal.y, normal.z);
        }
    }

    private static boolean validate(BakedGroup group) {
        Entity root = group.root;
        if (root == null || root.isRemoved()) {
            return false;
        }
        if (root.getPassengers().size() != group.directPassengers) {
            return false;
        }
        for (Entity member : group.memberList) {
            if (member.isRemoved() || member.getRootVehicle() != root) {
                return false;
            }
        }
        if (dataVersion(root, group.memberList) != group.dataVersion) {
            return false;
        }
        if (group.pendingSkins) {
            for (Entity member : group.memberList) {
                if (member instanceof Display.ItemDisplay && !isItemSkinReady(member)) {
                    return true;
                }
            }
            for (ResolvableProfile profile : group.pendingProfiles) {
                if (!isProfileSkinReady(profile)) {
                    return true;
                }
            }
            return false;
        }
        return true;
    }

    private static long dataVersion(Entity root, List<Entity> members) {
        long hash = 0x9E3779B97F4A7C15L;
        // The root is only the group anchor; its own render state, rotation
        // and transformation are rendered by vanilla and do not affect the
        // baked member mesh. Do not invalidate the group when they animate.
        hash = hash * 31L + System.identityHashCode(root);
        for (Entity member : members) {
            hash = hash * 31L + entityHash(member);
        }
        return hash;
    }

    private static long entityHash(Entity entity) {
        long hash = System.identityHashCode(entity);
        if (entity instanceof Display display) {
            hash = hash * 31L + System.identityHashCode(display.renderState());
            hash = hash * 31L + Float.floatToIntBits(display.getYRot());
            hash = hash * 31L + Float.floatToIntBits(display.getXRot());
            if (display instanceof Display.BlockDisplay blockDisplay
                    && blockDisplay.blockRenderState() != null) {
                hash = hash * 31L
                        + System.identityHashCode(blockDisplay.blockRenderState().blockState());
            } else if (display instanceof Display.ItemDisplay itemDisplay) {
                var itemState = itemDisplay.itemRenderState();
                if (itemState != null) {
                    hash = hash * 31L + itemState.hashCode();
                    hash = hash * 31L + itemState.itemStack().getCount();
                    hash = hash * 31L + itemState.itemTransform().ordinal();
                }
            } else if (display instanceof Display.TextDisplay textDisplay) {
                var textState = textDisplay.textRenderState();
                hash = hash * 31L + System.identityHashCode(textState);
                if (textState != null) {
                    hash = hash * 31L + System.identityHashCode(textState.text());
                    hash = hash * 31L + textState.lineWidth();
                    hash = hash * 31L + textState.flags();
                }
            }
        }
        return hash;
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
            hash = hash * 31L + Float.floatToIntBits(state.entityYRot);
            hash = hash * 31L + Float.floatToIntBits(state.entityXRot);
            hash = hash * 31L + Float.floatToIntBits(state.interpolationProgress);
            hash = hash * 31L + state.lightCoords;
            hash = hash * 31L + state.outlineColor;
            if (state instanceof TextDisplayEntityRenderState textState) {
                hash = hash * 31L + System.identityHashCode(textState.textRenderState);
                hash = hash * 31L + System.identityHashCode(textState.cachedInfo);
                if (textState.textRenderState != null) {
                    hash = hash * 31L + System.identityHashCode(textState.textRenderState.text());
                    hash = hash * 31L + textState.textRenderState.lineWidth();
                    hash = hash * 31L + textState.textRenderState.flags();
                    hash = hash * 31L + textState.textRenderState.textOpacity()
                            .get(state.interpolationProgress);
                    hash = hash * 31L + textState.textRenderState.backgroundColor()
                            .get(state.interpolationProgress);
                }
            }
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
                matrix = snapshot.crythstboost$specialRendererTransformation();
                if (matrix != null) {
                    for (int i = 0; i < 16; i++) {
                        hash = hash * 31L + Float.floatToIntBits(matrix.get(i % 4, i / 4));
                    }
                }
                if (snapshot.crythstboost$specialRenderer() != null) {
                    hash = hash * 31L + System.identityHashCode(
                            snapshot.crythstboost$specialRenderer());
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

    /** A standalone static block/item display's reusable extraction result. */
    private record SingleState(DisplayEntityRenderState state, Object renderState,
                               BlockState blockState, ItemStack itemStack,
                               ItemDisplayContext itemTransform,
                               float yaw, float pitch) {
    }

    public static final class BakedGroup {
        private final Entity root;
        private final Quaternionf rootOrientation;
        private final Map<RenderType, MeshBuilder> meshes;
        private final List<Entity> memberList;
        private final Set<Entity> bakedMembers;
        private final IdentityHashMap<Entity, DisplayEntityRenderState> memberStates;
        private final int totalDisplays;
        private final int totalBlocks;
        private final int directPassengers;
        private final long dataVersion;
        private final long stamp;
        private final boolean pendingSkins;
        private final List<ResolvableProfile> pendingProfiles;
        private long validatedFrame = -1;
        private long lastFullValidationFrame = -1000;
        private long rootVersion;
        private boolean valid;

        private BakedGroup(Entity root, Quaternionf rootOrientation,
                           Map<RenderType, MeshBuilder> meshes, List<Entity> memberList,
                           Set<Entity> bakedMembers,
                           IdentityHashMap<Entity, DisplayEntityRenderState> memberStates,
                           int totalDisplays, int totalBlocks, int directPassengers,
                           long dataVersion, long stamp, boolean pendingSkins,
                           List<ResolvableProfile> pendingProfiles) {
            this.root = root;
            this.rootOrientation = rootOrientation;
            this.meshes = meshes;
            this.memberList = memberList;
            this.bakedMembers = bakedMembers;
            this.memberStates = memberStates;
            this.totalDisplays = totalDisplays;
            this.totalBlocks = totalBlocks;
            this.directPassengers = directPassengers;
            this.dataVersion = dataVersion;
            this.stamp = stamp;
            this.pendingSkins = pendingSkins;
            this.pendingProfiles = pendingProfiles;
        }

        public Quaternionf rootOrientation() {
            return rootOrientation;
        }

        public void submit(SubmitNodeCollector collector, PoseStack poseStack) {
            for (Map.Entry<RenderType, MeshBuilder> entry : meshes.entrySet()) {
                collector.submitCustomGeometry(poseStack, entry.getKey(), entry.getValue());
            }
        }

        public void close() {
            for (MeshBuilder mesh : meshes.values()) {
                mesh.closeGpu();
            }
        }
    }

    public interface BakedGeometryRenderer extends SubmitNodeCollector.CustomGeometryRenderer {
        boolean crythstboost$preparePersistent(PoseStack.Pose pose);
    }

    static final class MeshBuilder implements VertexConsumer, BakedGeometryRenderer {
        private static final java.util.function.Supplier<String> GPU_VERTEX_LABEL =
                () -> "crythst display group vertices";
        private static final java.util.function.Supplier<String> GPU_INDEX_LABEL =
                () -> "crythst display group indices";
        private final VertexFormat format;
        private final boolean hasColor;
        private final boolean hasUv0;
        private final boolean hasUv1;
        private final boolean hasUv2;
        private final boolean hasNormal;
        private GpuBuffer gpuVertexBuffer;
        private GpuBuffer gpuIndexBuffer;
        private IndexType gpuIndexType;
        private int gpuIndexCount;
        private GpuDevice gpuDevice;
        private GpuDevice gpuFailedDevice;
        private boolean loggedGpuFailure;
        private float[] positions = new float[3 * 256];
        private float[] uvs = new float[2 * 256];
        private float[] normals = new float[3 * 256];
        private int[] colors = new int[256];
        private int[] overlays = new int[256];
        private int[] lights = new int[256];
        private int count;

        // The root pose changes when the camera/root moves, but its rotation
        // usually stays fixed for a static group. Cache the rotated local
        // positions and normals so replay only adds the translation per frame.
        private float[] rotatedPositions = new float[3 * 256];
        private float[] rotatedNormals = new float[3 * 256];
        private final float[] cachedRotation = new float[9];
        private final float[] cachedNormal = new float[9];
        private boolean cachedTransform;

        MeshBuilder(RenderType renderType) {
            this.format = renderType.format();
            this.hasColor = format.contains("Color");
            this.hasUv0 = format.contains("UV0");
            this.hasUv1 = format.contains("UV1");
            this.hasUv2 = format.contains("UV2");
            this.hasNormal = format.contains("Normal");
        }

        private void ensure() {
            if (count == colors.length) {
                int size = colors.length * 2;
                positions = java.util.Arrays.copyOf(positions, size * 3);
                uvs = java.util.Arrays.copyOf(uvs, size * 2);
                normals = java.util.Arrays.copyOf(normals, size * 3);
                rotatedPositions = java.util.Arrays.copyOf(rotatedPositions, size * 3);
                rotatedNormals = java.util.Arrays.copyOf(rotatedNormals, size * 3);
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

        int vertexCount() {
            return count;
        }

        @Override
        public boolean crythstboost$preparePersistent(PoseStack.Pose pose) {
            return ClientDisplayGroupGpuRenderer.tryRecord(this, pose);
        }

        @Override
        public void render(PoseStack.Pose pose, VertexConsumer buffer) {
            replay(pose, buffer);
        }

        boolean hasGpuMesh() {
            return gpuVertexBuffer != null && !gpuVertexBuffer.isClosed()
                    && gpuIndexBuffer != null && !gpuIndexBuffer.isClosed();
        }

        GpuBuffer gpuVertexBuffer() {
            return gpuVertexBuffer;
        }

        GpuBuffer gpuIndexBuffer() {
            return gpuIndexBuffer;
        }

        IndexType gpuIndexType() {
            return gpuIndexType;
        }

        int gpuIndexCount() {
            return gpuIndexCount;
        }

        boolean ensureGpuMesh(GpuDevice device) {
            if (hasGpuMesh() && gpuDevice == device) {
                return true;
            }
            if (gpuFailedDevice == device) {
                return false;
            }
            closeGpuBuffers();
            gpuDevice = null;
            if (count == 0 || (count & 3) != 0) {
                gpuFailedDevice = device;
                return false;
            }
            try {
                int vertexBytes = count * format.getVertexSize();
                ByteBuffer vertexCopy;
                try (ByteBufferBuilder rawBuffer = new ByteBufferBuilder(vertexBytes)) {
                    BufferBuilder builder = new BufferBuilder(rawBuffer,
                            PrimitiveTopology.QUADS, format);
                    for (int i = 0; i < count; i++) {
                        if (format == DefaultVertexFormat.ENTITY) {
                            builder.addVertex(positions[i * 3], positions[i * 3 + 1],
                                    positions[i * 3 + 2], colors[i], uvs[i * 2],
                                    uvs[i * 2 + 1], overlays[i], lights[i],
                                    normals[i * 3], normals[i * 3 + 1],
                                    normals[i * 3 + 2]);
                        } else {
                            VertexConsumer consumer = builder.addVertex(positions[i * 3],
                                    positions[i * 3 + 1], positions[i * 3 + 2]);
                            if (hasColor) {
                                consumer.setColor(colors[i]);
                            }
                            if (hasUv0) {
                                consumer.setUv(uvs[i * 2], uvs[i * 2 + 1]);
                            }
                            if (hasUv1) {
                                consumer.setUv1(overlays[i] & 0xFFFF,
                                        (overlays[i] >>> 16) & 0xFFFF);
                            }
                            if (hasUv2) {
                                consumer.setUv2(lights[i] & 0xFFFF,
                                        (lights[i] >>> 16) & 0xFFFF);
                            }
                            if (hasNormal) {
                                consumer.setNormal(normals[i * 3], normals[i * 3 + 1],
                                        normals[i * 3 + 2]);
                            }
                        }
                    }
                    try (MeshData data = builder.buildOrThrow()) {
                        ByteBuffer source = data.vertexBuffer();
                        int size = source.remaining();
                        if (size != vertexBytes) {
                            throw new IllegalStateException(
                                    "Unexpected display group vertex size " + size + " != "
                                            + vertexBytes);
                        }
                        vertexCopy = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN);
                        vertexCopy.put(source);
                        vertexCopy.flip();
                    }
                }

                int quadCount = count / 4;
                int indexCount = quadCount * 6;
                IndexType indexType = IndexType.least(count);
                ByteBuffer indexCopy = ByteBuffer.allocateDirect(indexCount * indexType.bytes)
                        .order(ByteOrder.LITTLE_ENDIAN);
                for (int quad = 0; quad < quadCount; quad++) {
                    int base = quad * 4;
                    int[] pattern = {0, 1, 2, 2, 3, 0};
                    for (int offset : pattern) {
                        if (indexType == IndexType.SHORT) {
                            indexCopy.putShort((short) (base + offset));
                        } else {
                            indexCopy.putInt(base + offset);
                        }
                    }
                }
                indexCopy.flip();

                GpuBuffer newVertex = device.createBuffer(GPU_VERTEX_LABEL,
                        GpuBuffer.USAGE_VERTEX, vertexCopy);
                GpuBuffer newIndex;
                try {
                    newIndex = device.createBuffer(GPU_INDEX_LABEL,
                            GpuBuffer.USAGE_INDEX, indexCopy);
                } catch (Throwable t) {
                    newVertex.close();
                    throw t;
                }
                gpuVertexBuffer = newVertex;
                gpuIndexBuffer = newIndex;
                gpuIndexType = indexType;
                gpuIndexCount = indexCount;
                gpuDevice = device;
                return true;
            } catch (Throwable t) {
                closeGpuBuffers();
                gpuDevice = null;
                gpuFailedDevice = device;
                if (!loggedGpuFailure) {
                    loggedGpuFailure = true;
                    CrythstBoost.LOGGER.warn(
                            "Could not upload persistent display group mesh; "
                                    + "using the staged path", t);
                }
                return false;
            }
        }

        void closeGpu() {
            closeGpuBuffers();
            gpuDevice = null;
            gpuFailedDevice = null;
        }

        private void closeGpuBuffers() {
            if (gpuVertexBuffer != null) {
                try {
                    gpuVertexBuffer.close();
                } catch (Throwable ignored) {
                }
                gpuVertexBuffer = null;
            }
            if (gpuIndexBuffer != null) {
                try {
                    gpuIndexBuffer.close();
                } catch (Throwable ignored) {
                }
                gpuIndexBuffer = null;
            }
        }

        public void replay(PoseStack.Pose pose, VertexConsumer buffer) {
            Matrix4f matrix = pose.pose();
            Matrix3f normalMatrix = pose.normal();
            // Rotation/normal matrices are constant while the group stays put;
            // only the translation follows the camera. Recompute the rotated
            // copies when the rotation actually changes.
            boolean changed = !cachedTransform
                    || cachedRotation[0] != matrix.m00() || cachedRotation[1] != matrix.m01()
                    || cachedRotation[2] != matrix.m02() || cachedRotation[3] != matrix.m10()
                    || cachedRotation[4] != matrix.m11() || cachedRotation[5] != matrix.m12()
                    || cachedRotation[6] != matrix.m20() || cachedRotation[7] != matrix.m21()
                    || cachedRotation[8] != matrix.m22()
                    || cachedNormal[0] != normalMatrix.m00() || cachedNormal[1] != normalMatrix.m01()
                    || cachedNormal[2] != normalMatrix.m02() || cachedNormal[3] != normalMatrix.m10()
                    || cachedNormal[4] != normalMatrix.m11() || cachedNormal[5] != normalMatrix.m12()
                    || cachedNormal[6] != normalMatrix.m20() || cachedNormal[7] != normalMatrix.m21()
                    || cachedNormal[8] != normalMatrix.m22();
            if (changed) {
                for (int i = 0; i < count; i++) {
                    float x = positions[i * 3];
                    float y = positions[i * 3 + 1];
                    float z = positions[i * 3 + 2];
                    rotatedPositions[i * 3] = matrix.m00() * x + matrix.m10() * y + matrix.m20() * z;
                    rotatedPositions[i * 3 + 1] = matrix.m01() * x + matrix.m11() * y + matrix.m21() * z;
                    rotatedPositions[i * 3 + 2] = matrix.m02() * x + matrix.m12() * y + matrix.m22() * z;
                    float nx = normals[i * 3];
                    float ny = normals[i * 3 + 1];
                    float nz = normals[i * 3 + 2];
                    rotatedNormals[i * 3] = normalMatrix.m00() * nx
                            + normalMatrix.m10() * ny + normalMatrix.m20() * nz;
                    rotatedNormals[i * 3 + 1] = normalMatrix.m01() * nx
                            + normalMatrix.m11() * ny + normalMatrix.m21() * nz;
                    rotatedNormals[i * 3 + 2] = normalMatrix.m02() * nx
                            + normalMatrix.m12() * ny + normalMatrix.m22() * nz;
                }
                cachedRotation[0] = matrix.m00();
                cachedRotation[1] = matrix.m01();
                cachedRotation[2] = matrix.m02();
                cachedRotation[3] = matrix.m10();
                cachedRotation[4] = matrix.m11();
                cachedRotation[5] = matrix.m12();
                cachedRotation[6] = matrix.m20();
                cachedRotation[7] = matrix.m21();
                cachedRotation[8] = matrix.m22();
                cachedNormal[0] = normalMatrix.m00();
                cachedNormal[1] = normalMatrix.m01();
                cachedNormal[2] = normalMatrix.m02();
                cachedNormal[3] = normalMatrix.m10();
                cachedNormal[4] = normalMatrix.m11();
                cachedNormal[5] = normalMatrix.m12();
                cachedNormal[6] = normalMatrix.m20();
                cachedNormal[7] = normalMatrix.m21();
                cachedNormal[8] = normalMatrix.m22();
                cachedTransform = true;
            }
            float tx = matrix.m30();
            float ty = matrix.m31();
            float tz = matrix.m32();
            for (int i = 0; i < count; i++) {
                if (format == DefaultVertexFormat.ENTITY) {
                    buffer.addVertex(rotatedPositions[i * 3] + tx,
                            rotatedPositions[i * 3 + 1] + ty,
                            rotatedPositions[i * 3 + 2] + tz, colors[i],
                            uvs[i * 2], uvs[i * 2 + 1], overlays[i], lights[i],
                            rotatedNormals[i * 3], rotatedNormals[i * 3 + 1],
                            rotatedNormals[i * 3 + 2]);
                } else {
                    VertexConsumer consumer = buffer.addVertex(rotatedPositions[i * 3] + tx,
                            rotatedPositions[i * 3 + 1] + ty,
                            rotatedPositions[i * 3 + 2] + tz);
                    if (hasColor) {
                        consumer.setColor(colors[i]);
                    }
                    if (hasUv0) {
                        consumer.setUv(uvs[i * 2], uvs[i * 2 + 1]);
                    }
                    if (hasUv1) {
                        consumer.setUv1(overlays[i] & 0xFFFF,
                                (overlays[i] >>> 16) & 0xFFFF);
                    }
                    if (hasUv2) {
                        consumer.setUv2(lights[i] & 0xFFFF,
                                (lights[i] >>> 16) & 0xFFFF);
                    }
                    if (hasNormal) {
                        consumer.setNormal(rotatedNormals[i * 3], rotatedNormals[i * 3 + 1],
                                rotatedNormals[i * 3 + 2]);
                    }
                }
            }
        }
    }
}
