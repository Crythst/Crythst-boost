package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.ClientTextCache;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Routes HUD/chat/screen text through the prepared-text cache.
 *
 * <p>{@code GuiTextRenderState.ensurePrepared()} is the lazy layout entry point
 * for GUI text; it calls {@code Font.prepareText} directly rather than going
 * through {@code TextFeatureRenderer}. Redirecting only that call preserves the
 * class's own {@code preparedText} field and its bounds computation.</p>
 */
@Mixin(GuiTextRenderState.class)
public abstract class GuiTextRenderStateMixin {
    @Redirect(method = "ensurePrepared",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/Font;prepareText("
                            + "Lnet/minecraft/util/FormattedCharSequence;FFIZZI)"
                            + "Lnet/minecraft/client/gui/Font$PreparedText;"))
    private static Font.PreparedText crythstboost$prepareText(Font font,
                                                              FormattedCharSequence text,
                                                              float x, float y, int color,
                                                              boolean dropShadow,
                                                              boolean includeEmpty,
                                                              int backgroundColor) {
        return ClientTextCache.prepare(font, text, x, y, color, dropShadow,
                includeEmpty, backgroundColor);
    }
}
