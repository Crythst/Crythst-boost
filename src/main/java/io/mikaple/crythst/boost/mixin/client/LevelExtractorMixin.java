package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.BoostConfig;
import io.mikaple.crythst.boost.client.ClientAutoGpuTransform;
import io.mikaple.crythst.boost.client.ClientDisplayGroupBake;
import io.mikaple.crythst.boost.client.ClientSignVisibilityBudget;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Groups block entity states by type before submission.
 *
 * <p>26.4.1 already groups the actual draw data by RenderType in
 * {@code SubmitNodeStorage}/{@code RenderTypeFeatureRenderer}; this extra
 * grouping only keeps renderer/type lookups local and leaves the stable order
 * inside one block entity type intact.</p>
 */
@Mixin(LevelExtractor.class)
public abstract class LevelExtractorMixin {
    @Shadow
    private LevelRenderer levelRenderer;
    @Shadow
    private ClientLevel level;

    @Inject(method = "extractVisibleEntities", at = @At("HEAD"))
    private void crythstboost$clearDisplayGroups(Camera camera, Frustum frustum,
                                                 DeltaTracker deltaTracker,
                                                 LevelRenderState levelRenderState,
                                                 CallbackInfo ci) {
        ClientAutoGpuTransform.beginFrame();
        ClientDisplayGroupBake.checkLevel(this.level);
        ClientDisplayGroupBake.clearFrame();
    }

    /**
     * Baked group members are emitted once at the group root, so their own
     * visibility test, extraction and submit are redundant. Skipping the test
     * here avoids the per-entity frustum/renderer check for every baked piece.
     */
    @Inject(method = "isEntityVisible", at = @At("HEAD"), cancellable = true)
    private void crythstboost$skipBakedMemberVisibility(Entity entity, Frustum frustum,
                                                        double camX, double camY, double camZ,
                                                        float partialTick, long someLong,
                                                        CallbackInfoReturnable<Boolean> cir) {
        if (ClientDisplayGroupBake.isBakedRoot(entity)) {
            cir.setReturnValue(true);
            return;
        }
        if (ClientDisplayGroupBake.isBakedMember(entity)) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "extractVisibleEntities", at = @At("RETURN"))
    private void crythstboost$buildDisplayGroups(Camera camera, Frustum frustum,
                                                 DeltaTracker deltaTracker,
                                                 LevelRenderState levelRenderState,
                                                 CallbackInfo ci) {
        ClientDisplayGroupBake.build();
    }

    @Redirect(method = "extractVisibleBlockEntities",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/chunk/SectionMesh;"
                            + "getRenderableBlockEntities()Ljava/util/List;"))
    private static List<BlockEntity> crythstboost$filterSectionMesh(SectionMesh mesh) {
        return ClientSignVisibilityBudget.visibleBlockEntities(mesh);
    }

    @Inject(method = "extractVisibleBlockEntities", at = @At("HEAD"))
    private void crythstboost$beginSignBudget(Camera camera, float partialTick,
                                              LevelRenderState levelRenderState,
                                              CallbackInfo ci) {
        ClientSignVisibilityBudget.begin(camera, this.levelRenderer,
                BoostConfig.get().clientSignMaxCount);
    }

    @Inject(method = "extractVisibleBlockEntities", at = @At("RETURN"))
    private void crythstboost$batchBlockEntityStates(Camera camera, float partialTick,
                                                     LevelRenderState levelRenderState,
                                                     CallbackInfo ci) {
        BoostConfig config = BoostConfig.get();
        if (config.clientBlockEntityTypeBatching) {
            levelRenderState.blockEntityRenderStates.sort(
                    Comparator.comparingInt(state -> System.identityHashCode(state.blockEntityType)));
        }
        if (config.clientSignMaxCount > 0) {
            trimSigns(camera, levelRenderState, config.clientSignMaxCount);
        }
        ClientSignVisibilityBudget.end();
    }

    private static void trimSigns(Camera camera, LevelRenderState levelRenderState, int limit) {
        List<BlockEntityRenderState> signs = new ArrayList<>();
        for (BlockEntityRenderState state : levelRenderState.blockEntityRenderStates) {
            if (state.blockEntityType == BlockEntityTypes.SIGN
                    || state.blockEntityType == BlockEntityTypes.HANGING_SIGN) {
                signs.add(state);
            }
        }
        if (signs.size() <= limit) {
            return;
        }
        Vec3 cameraPos = camera.position();
        signs.sort(Comparator.comparingDouble(state -> state.blockPos.distToCenterSqr(cameraPos)));
        Set<BlockEntityRenderState> remove =
                java.util.Collections.newSetFromMap(new IdentityHashMap<>());
        for (int i = limit; i < signs.size(); i++) {
            remove.add(signs.get(i));
        }
        levelRenderState.blockEntityRenderStates.removeIf(remove::contains);
    }
}
