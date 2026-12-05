package io.mikaple.crythst.boost.client;

import net.minecraft.client.Camera;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.phys.Vec3;

import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Pre-extraction budget for sign block entities.
 *
 * <p>Vanilla's {@code LevelExtractor.extractVisibleBlockEntities} runs the full
 * renderer {@code extractRenderState} for every block entity in every visible
 * section. Sign text splitting, glyph preparation and state allocation are
 * expensive, so trimming the state list <em>after</em> extraction does not save
 * the CPU cost. This helper selects the nearest N sign block entities before
 * extraction and lets the dispatcher skip the rest.</p>
 *
 * <p>Only sign block entities are affected. The sign board itself is terrain
 * chunk geometry and is still rendered normally; the budget only limits sign
 * text submissions.</p>
 */
public final class ClientSignVisibilityBudget {
    private record Candidate(BlockEntity blockEntity, SectionMesh mesh,
                             double distanceSqr) {
    }

    private static final Comparator<Candidate> FARTHEST_FIRST =
            Comparator.comparingDouble(Candidate::distanceSqr).reversed();

    /** {@code null} means no budget is active and every sign is allowed. */
    private static Set<BlockEntity> allowed;
    /** Section meshes that contain at least one selected sign. */
    private static Set<SectionMesh> allowedMeshes;

    private ClientSignVisibilityBudget() {
    }

    /**
     * Selects the nearest {@code limit} sign block entities in the currently
     * visible sections. {@code limit <= 0} disables the budget.
     */
    public static void begin(Camera camera, LevelRenderer levelRenderer, int limit) {
        allowed = null;
        allowedMeshes = null;
        if (limit <= 0) {
            return;
        }
        Vec3 cameraPos = camera.position();
        PriorityQueue<Candidate> nearest =
                new PriorityQueue<>(Math.max(1, limit + 1), FARTHEST_FIRST);
        for (SectionRenderDispatcher.RenderSection section : levelRenderer.visibleSections()) {
            SectionMesh mesh = section.getSectionMesh();
            List<BlockEntity> blockEntities = mesh.getRenderableBlockEntities();
            if (blockEntities.isEmpty()) {
                continue;
            }
            for (BlockEntity blockEntity : blockEntities) {
                if (!(blockEntity instanceof SignBlockEntity) || hasNoText(blockEntity)) {
                    continue;
                }
                double distanceSqr = blockEntity.getBlockPos().distToCenterSqr(cameraPos);
                if (nearest.size() < limit) {
                    nearest.add(new Candidate(blockEntity, mesh, distanceSqr));
                } else if (distanceSqr < nearest.peek().distanceSqr()) {
                    nearest.poll();
                    nearest.add(new Candidate(blockEntity, mesh, distanceSqr));
                }
            }
        }

        Set<BlockEntity> selected =
                Collections.newSetFromMap(new IdentityHashMap<>());
        Set<SectionMesh> selectedMeshes =
                Collections.newSetFromMap(new IdentityHashMap<>());
        for (Candidate candidate : nearest) {
            selected.add(candidate.blockEntity());
            selectedMeshes.add(candidate.mesh());
        }
        allowed = selected;
        allowedMeshes = selectedMeshes;
    }

    public static void end() {
        allowed = null;
        allowedMeshes = null;
    }

    /**
     * Redirect target for {@code SectionMesh.getRenderableBlockEntities()}.
     * Sections without a selected sign return an empty list so vanilla skips
     * the per-block-entity extraction loop for them entirely.
     */
    public static List<BlockEntity> visibleBlockEntities(SectionMesh mesh) {
        if (allowedMeshes == null || allowedMeshes.contains(mesh)) {
            return mesh.getRenderableBlockEntities();
        }
        return List.of();
    }

    /**
     * Whether both sign faces have no visible message. Such a sign only renders
     * its terrain board, so extracting a block entity render state (and
     * submitting four empty text lines per face) is wasted work.
     */
    public static boolean hasNoText(BlockEntity blockEntity) {
        if (!(blockEntity instanceof SignBlockEntity sign)) {
            return false;
        }
        SignText front = sign.getText(SignTextSlot.FRONT);
        SignText back = sign.getText(SignTextSlot.BACK);
        if (sign instanceof CrythstSignTextCache cache) {
            return cache.crythstboost$isBlank(front, back);
        }
        return !CrythstSignTextCache.hasVisibleText(front)
                && !CrythstSignTextCache.hasVisibleText(back);
    }

    /** Whether a nearest-N budget is active for this frame. */
    public static boolean isBudgetActive() {
        return allowed != null;
    }

    /** Whether the sign block entity may be extracted this frame. */
    public static boolean allows(BlockEntity blockEntity) {
        return allowed == null || allowed.contains(blockEntity);
    }
}
