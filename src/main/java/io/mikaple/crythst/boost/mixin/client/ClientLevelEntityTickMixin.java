package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.ClientEntityCulling;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Optional distance culling for client-side entity animation/interpolation. */
@Mixin(ClientLevel.class)
public abstract class ClientLevelEntityTickMixin {
    @Inject(method = "tickNonPassenger", at = @At("HEAD"), cancellable = true)
    private void crythstboost$skipEntityTick(Entity entity, CallbackInfo ci) {
        if (ClientEntityCulling.shouldSkipStaticDisplayTick(entity)) {
            // Keep the age/clock used by render-state interpolation moving
            // without running baseTick/passenger logic.
            entity.tickCount++;
            ci.cancel();
            return;
        }
        if (ClientEntityCulling.shouldSkipTick(entity)) {
            ci.cancel();
        }
    }
}
