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

import java.util.ArrayList;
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

    /**
     * When the previous scan found no more signs than the limit, no sign is
     * ever dropped, so repeated full scans over every visible section are pure
     * overhead. Skip them for a short while or until the visible section set
     * changes noticeably.
     */
    private static boolean budgetInactive;
    private static long lastScanNanos;
    private static int lastSectionCount = -1;
    private static final long INACTIVE_RECHECK_NANOS = 250_000_000L;
    private static final int INACTIVE_SECTION_SLACK = 8;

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
            budgetInactive = false;
            lastSectionCount = -1;
            return;
        }
        final int sectionCount = levelRenderer.visibleSections().size();
        final long now = System.nanoTime();
        if (budgetInactive
                && Math.abs(sectionCount - lastSectionCount) <= INACTIVE_SECTION_SLACK
                && now - lastScanNanos < INACTIVE_RECHECK_NANOS) {
            return;
        }
        lastScanNanos = now;
        lastSectionCount = sectionCount;

        Vec3 cameraPos = camera.position();
        PriorityQueue<Candidate> nearest =
                new PriorityQueue<>(Math.max(1, limit + 1), FARTHEST_FIRST);
        int signCount = 0;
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
                signCount++;
                double distanceSqr = blockEntity.getBlockPos().distToCenterSqr(cameraPos);
                if (nearest.size() < limit) {
                    nearest.add(new Candidate(blockEntity, mesh, distanceSqr));
                } else if (distanceSqr < nearest.peek().distanceSqr()) {
                    nearest.poll();
                    nearest.add(new Candidate(blockEntity, mesh, distanceSqr));
                }
            }
        }

        if (signCount <= limit) {
            // Nothing would be dropped; leave the redirect a no-op and stop
            // rescanning until the section set or the recheck timer changes.
            budgetInactive = true;
            return;
        }
        budgetInactive = false;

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
     * Sections without a selected sign drop their signs, but must still return
     * chests, moving pistons and every other block entity. Sections with no
     * signs at all are returned untouched without allocation.
     */
    public static List<BlockEntity> visibleBlockEntities(SectionMesh mesh) {
        if (allowedMeshes == null || allowedMeshes.contains(mesh)) {
            return mesh.getRenderableBlockEntities();
        }
        List<BlockEntity> all = mesh.getRenderableBlockEntities();
        if (all.isEmpty()) {
            return all;
        }
        boolean hasSign = false;
        boolean hasNonSign = false;
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i) instanceof SignBlockEntity) {
                hasSign = true;
            } else {
                hasNonSign = true;
            }
        }
        if (!hasSign) {
            return all;
        }
        if (!hasNonSign) {
            return List.of();
        }
        List<BlockEntity> filtered = new ArrayList<>(all.size());
        for (int i = 0; i < all.size(); i++) {
            BlockEntity blockEntity = all.get(i);
            if (!(blockEntity instanceof SignBlockEntity)) {
                filtered.add(blockEntity);
            }
        }
        return filtered;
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
