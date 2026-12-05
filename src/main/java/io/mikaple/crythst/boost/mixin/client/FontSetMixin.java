package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.ClientTextCache;
import net.minecraft.client.gui.font.FontOption;
import net.minecraft.client.gui.font.FontSet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Set;

/**
 * Clears prepared-text caches when the client swaps font glyph providers.
 *
 * <p>{@code FontSet.reload(Set)} is used for Force Unicode / Japanese glyph
 * option changes; resource-pack reloads are also covered by the client
 * resource reload listener.</p>
 */
@Mixin(FontSet.class)
public abstract class FontSetMixin {
    @Inject(method = "reload(Ljava/util/Set;)V", at = @At("TAIL"))
    private void crythstboost$clearTextCache(Set<FontOption> options, CallbackInfo ci) {
        ClientTextCache.clear();
    }
}
