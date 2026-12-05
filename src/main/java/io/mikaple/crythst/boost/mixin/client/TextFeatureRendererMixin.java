package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.ClientTextCache;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.feature.TextFeatureRenderer;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/** Reuses prepared text for identical repeated text submissions. */
@Mixin(TextFeatureRenderer.class)
public abstract class TextFeatureRendererMixin {
    @Redirect(method = "renderText",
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

    @Redirect(method = "renderText",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/gui/Font;prepare8xTextOutline("
                            + "Lnet/minecraft/util/FormattedCharSequence;FFI)"
                            + "Lnet/minecraft/client/gui/Font$PreparedText;"))
    private static Font.PreparedText crythstboost$prepareOutline(Font font,
                                                                 FormattedCharSequence text,
                                                                 float x, float y,
                                                                 int outlineColor) {
        return ClientTextCache.prepareOutline(font, text, x, y, outlineColor);
    }
}
