package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.ClientBlockEntityStateCache;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Invalidates cached block entity render states when their data changes. */
@Mixin(BlockEntity.class)
public abstract class BlockEntityStateCacheMixin {
    private void crythstboost$invalidate() {
        ClientBlockEntityStateCache.invalidate((BlockEntity) (Object) this);
    }

    @Inject(method = "setChanged", at = @At("HEAD"))
    private void crythstboost$setChanged(CallbackInfo ci) {
        crythstboost$invalidate();
    }

    @Inject(method = "setBlockState", at = @At("HEAD"))
    private void crythstboost$setBlockState(BlockState state, CallbackInfo ci) {
        crythstboost$invalidate();
    }

    @Inject(method = "setRemoved", at = @At("HEAD"))
    private void crythstboost$setRemoved(CallbackInfo ci) {
        crythstboost$invalidate();
    }

    @Inject(method = "clearRemoved", at = @At("HEAD"))
    private void crythstboost$clearRemoved(CallbackInfo ci) {
        crythstboost$invalidate();
    }

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void crythstboost$setLevel(Level level, CallbackInfo ci) {
        crythstboost$invalidate();
    }

    @Inject(method = "loadWithComponents", at = @At("HEAD"))
    private void crythstboost$loadWithComponents(ValueInput input, CallbackInfo ci) {
        crythstboost$invalidate();
    }

    @Inject(method = "loadCustomOnly", at = @At("HEAD"))
    private void crythstboost$loadCustomOnly(ValueInput input, CallbackInfo ci) {
        crythstboost$invalidate();
    }
}
