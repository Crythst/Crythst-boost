package io.mikaple.crythst.boost.mixin;

import io.mikaple.crythst.boost.BoostConfig;
import io.mikaple.crythst.boost.nativebridge.NativeBridge;
import io.mikaple.crythst.boost.optimization.CachedDefaultRedstoneWireEvaluator;
import io.mikaple.crythst.boost.optimization.NativeWireGraphEvaluator;
import io.mikaple.crythst.boost.optimization.NativeWireNetworkEvaluator;
import io.mikaple.crythst.boost.optimization.NativeWireTargetEvaluator;
import io.mikaple.crythst.boost.optimization.OptimizedDefaultRedstoneWireEvaluator;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.redstone.DefaultRedstoneWireEvaluator;
import net.minecraft.world.level.redstone.RedstoneWireEvaluator;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Installs the native-order default wire evaluator. The experimental
 * evaluator is intentionally left untouched because it owns a different
 * update queue and consumes random numbers.
 */
@Mixin(RedstoneWireBlock.class)
public abstract class RedstoneWireBlockMixin {
    @Shadow
    @Final
    @Mutable
    private RedstoneWireEvaluator evaluator;

    @Inject(method = "<init>", at = @At("TAIL"))
    private void crythstboost$installWireEvaluator(CallbackInfo ci) {
        if (!NativeBridge.AVAILABLE || !(this.evaluator instanceof DefaultRedstoneWireEvaluator)) {
            return;
        }
        if (BoostConfig.get().nativeWireGraph) {
            this.evaluator = new NativeWireGraphEvaluator(
                    (RedstoneWireBlock) (Object) this);
        } else if (BoostConfig.get().nativeWireNetwork) {
            this.evaluator = new NativeWireNetworkEvaluator(
                    (RedstoneWireBlock) (Object) this);
        } else if (BoostConfig.get().nativeWireTarget) {
            this.evaluator = new NativeWireTargetEvaluator(
                    (RedstoneWireBlock) (Object) this);
        } else if (BoostConfig.get().cacheWireUpdates) {
            this.evaluator = new CachedDefaultRedstoneWireEvaluator(
                    (RedstoneWireBlock) (Object) this);
        } else if (BoostConfig.get().nativeWireSourceOrder) {
            this.evaluator = new OptimizedDefaultRedstoneWireEvaluator(
                    (RedstoneWireBlock) (Object) this);
        }
    }
}
