package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.ClientBlockEntityCulling;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Optional client-only distance culling for block entity tickers. */
@Mixin(Level.class)
public abstract class LevelBlockEntityTickMixin {
    @Redirect(method = "tickBlockEntities",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/block/entity/TickingBlockEntity;tick()V"))
    private void crythstboost$tickBlockEntity(TickingBlockEntity ticker) {
        Level level = (Level) (Object) this;
        if (ClientBlockEntityCulling.shouldTick(level, ticker.getPos(), ticker.getType())) {
            ticker.tick();
        }
    }
}
