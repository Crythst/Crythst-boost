package io.mikaple.crythst.boost.mixin;

import io.mikaple.crythst.boost.BoostServer;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Installs the native updater after every {@link ServerLevel} is fully
 * constructed. Client levels are never touched.
 */
@Mixin(ServerLevel.class)
public abstract class ServerLevelMixin {
    @Inject(method = "<init>", at = @At("TAIL"))
    private void crythstboost$install(CallbackInfo ci) {
        BoostServer.install((ServerLevel) (Object) this);
    }
}
