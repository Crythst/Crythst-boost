package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.ClientEntityCulling;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Adds distance caps to vanilla's entity frustum/render-distance test. */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private void crythstboost$cullEntity(Entity entity, Frustum culler, double camX, double camY,
                                         double camZ, float partialTicks,
                                         CallbackInfoReturnable<Boolean> cir) {
        if (ClientEntityCulling.shouldCull(entity, camX, camY, camZ)) {
            cir.setReturnValue(false);
        }
    }
}
