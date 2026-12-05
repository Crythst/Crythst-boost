package io.mikaple.crythst.boost.client;

import io.mikaple.crythst.boost.BoostConfig;
import net.minecraft.client.gui.Font;
import net.minecraft.util.FormattedCharSequence;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Bounded cache for the expensive layout half of text rendering.
 *
 * <p>Minecraft 26.3 re-runs {@code Font.prepareText} for every text submit
 * every frame: style traversal, glyph lookup, glyph renderable creation and
 * bounds measurement. Static HUD lines, chat, signs and name tags often submit
 * the same text and local position across many frames.</p>
 *
 * <p>The cache is keyed by the actual font, the {@code FormattedCharSequence}
 * identity and every parameter that affects the prepared glyphs. Obfuscated
 * text is never cached because vanilla deliberately randomizes its glyphs.
 * Entries are bounded and cleared on resource reload.</p>
 */
public final class ClientTextCache {
    private record TextKey(Font font, FormattedCharSequence text, float x, float y,
                           int color, boolean dropShadow, boolean includeEmpty,
                           int backgroundColor) {
    }

    private record OutlineKey(Font font, FormattedCharSequence text, float x, float y,
                              int outlineColor) {
    }

    private static final Map<TextKey, Font.PreparedText> TEXT_CACHE =
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<TextKey, Font.PreparedText> eldest) {
                    return size() > Math.max(1, BoostConfig.get().clientTextCacheSize);
                }
            };
    private static final Map<OutlineKey, Font.PreparedText> OUTLINE_CACHE =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<OutlineKey, Font.PreparedText> eldest) {
                    return size() > Math.max(1, BoostConfig.get().clientTextCacheSize / 4);
                }
            };

    private ClientTextCache() {
    }

    public static Font.PreparedText prepare(Font font, FormattedCharSequence text,
                                            float x, float y, int color,
                                            boolean dropShadow, boolean includeEmpty,
                                            int backgroundColor) {
        if (!enabled()) {
            return font.prepareText(text, x, y, color, dropShadow, includeEmpty, backgroundColor);
        }
        TextKey key = new TextKey(font, text, x, y, color, dropShadow, includeEmpty,
                backgroundColor);
        Font.PreparedText cached = TEXT_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        if (!isCacheable(text)) {
            return font.prepareText(text, x, y, color, dropShadow, includeEmpty, backgroundColor);
        }
        Font.PreparedText prepared = font.prepareText(text, x, y, color, dropShadow,
                includeEmpty, backgroundColor);
        TEXT_CACHE.put(key, prepared);
        return prepared;
    }

    public static Font.PreparedText prepareOutline(Font font, FormattedCharSequence text,
                                                   float x, float y, int outlineColor) {
        if (!enabled()) {
            return font.prepare8xTextOutline(text, x, y, outlineColor);
        }
        OutlineKey key = new OutlineKey(font, text, x, y, outlineColor);
        Font.PreparedText cached = OUTLINE_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        if (!isCacheable(text)) {
            return font.prepare8xTextOutline(text, x, y, outlineColor);
        }
        Font.PreparedText prepared = font.prepare8xTextOutline(text, x, y, outlineColor);
        OUTLINE_CACHE.put(key, prepared);
        return prepared;
    }

    public static void clear() {
        TEXT_CACHE.clear();
        OUTLINE_CACHE.clear();
    }

    private static boolean enabled() {
        BoostConfig config = BoostConfig.get();
        return config.clientTextCache && config.clientTextCacheSize > 0;
    }

    private static boolean isCacheable(FormattedCharSequence text) {
        boolean[] obfuscated = {false};
        text.accept((position, style, codepoint) -> {
            if (style.isObfuscated()) {
                obfuscated[0] = true;
                return false;
            }
            return true;
        });
        return !obfuscated[0];
    }
}
