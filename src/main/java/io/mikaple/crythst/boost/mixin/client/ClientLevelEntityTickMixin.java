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
    private void crythstboost$skipFarEntityTick(Entity entity, CallbackInfo ci) {
        if (ClientEntityCulling.shouldSkipTick(entity)) {
            ci.cancel();
        }
    }
}
