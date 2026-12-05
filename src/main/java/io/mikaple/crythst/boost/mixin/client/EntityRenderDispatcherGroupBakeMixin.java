package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.ClientDisplayGroupBake;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.DisplayEntityRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Records extracted display states so static groups can be baked per frame. */
@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherGroupBakeMixin {
    @Inject(method = "extractEntity", at = @At("HEAD"), cancellable = true)
    private void crythstboost$skipBakedMember(Entity entity, float partialTicks,
                                              CallbackInfoReturnable<EntityRenderState> cir) {
        if (entity instanceof net.minecraft.world.entity.Display) {
            DisplayEntityRenderState cached = ClientDisplayGroupBake.cachedMemberState(entity);
            if (cached != null) {
                cir.setReturnValue(cached);
            }
        }
    }

    @Inject(method = "extractEntity", at = @At("RETURN"))
    private void crythstboost$recordDisplayState(Entity entity, float partialTicks,
                                                 CallbackInfoReturnable<EntityRenderState> cir) {
        ClientDisplayGroupBake.record(entity, cir.getReturnValue());
    }
}
