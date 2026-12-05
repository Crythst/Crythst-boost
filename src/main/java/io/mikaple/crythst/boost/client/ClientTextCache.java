package io.mikaple.crythst.boost.client;

import io.mikaple.crythst.boost.BoostConfig;
import net.minecraft.client.gui.Font;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.FormattedCharSink;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bounded cache for the expensive layout half of text rendering.
 *
 * <p>Minecraft 26.3 re-runs {@code Font.prepareText} for every text submit
 * every frame: style traversal, glyph lookup, glyph renderable creation and
 * bounds measurement. Static HUD lines, chat, signs and name tags often submit
 * the same text and local position across many frames.</p>
 *
 * <p>The key is an immutable content snapshot rather than the
 * {@code FormattedCharSequence} identity. Vanilla's
 * {@code Language.getVisualOrder} returns a lambda over a mutable component;
 * mutating that component changes the text without replacing the sequence
 * object, so identity keys can return stale glyph layouts. The snapshot records
 * every {@code (position, codepoint, Style)} triple plus the obfuscation state.
 * A cacheable miss is rendered from that snapshot, so the entry and the glyphs
 * it was built from always describe the same content.</p>
 *
 * <p>Snapshotting costs one extra style/glyph traversal per call, and cache
 * lookups compare the full glyph list (a hash-only key would risk returning the
 * wrong text on collision). This is deliberately paid on top of
 * {@code prepareText}: a hit still avoids glyph lookup, renderable creation and
 * bounds work, while a miss does the traversal once more. Entries longer than
 * {@link #MAX_GLYPHS_PER_ENTRY} are never cached. Obfuscated text is never
 * cached because vanilla deliberately randomizes its glyphs.</p>
 */
public final class ClientTextCache {
    /** Effective lower bound for {@code clientTextCacheSize}. */
    public static final int MIN_CACHE_SIZE = 1;
    /** Effective upper bound for {@code clientTextCacheSize}. */
    public static final int MAX_CACHE_SIZE = 8192;
    /** Longest text (in glyphs) allowed in one cache entry. */
    public static final int MAX_GLYPHS_PER_ENTRY = 1024;

    private record Glyph(int position, int codepoint, Style style) {
    }

    private record TextSnapshot(List<Glyph> glyphs, boolean obfuscated)
            implements FormattedCharSequence {
        private TextSnapshot {
            glyphs = List.copyOf(glyphs);
        }

        @Override
        public boolean accept(FormattedCharSink sink) {
            for (Glyph glyph : glyphs) {
                if (!sink.accept(glyph.position(), glyph.style(), glyph.codepoint())) {
                    return false;
                }
            }
            return true;
        }
    }

    private record TextKey(Font font, TextSnapshot text, float x, float y,
                           int color, boolean dropShadow, boolean includeEmpty,
                           int backgroundColor) {
    }

    private record OutlineKey(Font font, TextSnapshot text, float x, float y,
                              int outlineColor) {
    }

    private static final Map<TextKey, Font.PreparedText> TEXT_CACHE =
            new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<TextKey, Font.PreparedText> eldest) {
                    return size() > textLimit();
                }
            };
    private static final Map<OutlineKey, Font.PreparedText> OUTLINE_CACHE =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<OutlineKey, Font.PreparedText> eldest) {
                    return size() > outlineLimit();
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
        trimToLimit(TEXT_CACHE, textLimit());

        // Capture (and reject obfuscated/oversized text) before touching the
        // cache. A sequence that became obfuscated cannot hit a previously
        // cached non-randomized layout.
        TextSnapshot snapshot = capture(text);
        if (snapshot == null || snapshot.obfuscated()) {
            return font.prepareText(text, x, y, color, dropShadow, includeEmpty, backgroundColor);
        }
        TextKey key = new TextKey(font, snapshot, x, y, color, dropShadow, includeEmpty,
                backgroundColor);
        Font.PreparedText cached = TEXT_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        Font.PreparedText prepared = font.prepareText(snapshot, x, y, color, dropShadow,
                includeEmpty, backgroundColor);
        TEXT_CACHE.put(key, prepared);
        return prepared;
    }

    public static Font.PreparedText prepareOutline(Font font, FormattedCharSequence text,
                                                   float x, float y, int outlineColor) {
        if (!enabled()) {
            return font.prepare8xTextOutline(text, x, y, outlineColor);
        }
        trimToLimit(OUTLINE_CACHE, outlineLimit());

        TextSnapshot snapshot = capture(text);
        if (snapshot == null || snapshot.obfuscated()) {
            return font.prepare8xTextOutline(text, x, y, outlineColor);
        }
        OutlineKey key = new OutlineKey(font, snapshot, x, y, outlineColor);
        Font.PreparedText cached = OUTLINE_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        Font.PreparedText prepared = font.prepare8xTextOutline(snapshot, x, y, outlineColor);
        OUTLINE_CACHE.put(key, prepared);
        return prepared;
    }

    public static void clear() {
        TEXT_CACHE.clear();
        OUTLINE_CACHE.clear();
    }

    private static boolean enabled() {
        return BoostConfig.get().clientTextCache;
    }

    private static int textLimit() {
        return clampLimit(BoostConfig.get().clientTextCacheSize);
    }

    private static int outlineLimit() {
        return Math.max(MIN_CACHE_SIZE, textLimit() / 4);
    }

    private static int clampLimit(int configured) {
        return Math.max(MIN_CACHE_SIZE, Math.min(MAX_CACHE_SIZE, configured));
    }

    private static <K, V> void trimToLimit(Map<K, V> cache, int limit) {
        if (cache.size() <= limit) {
            return;
        }
        Iterator<K> iterator = cache.keySet().iterator();
        while (cache.size() > limit && iterator.hasNext()) {
            iterator.next();
            iterator.remove();
        }
    }

    private static final class SnapshotSink implements FormattedCharSink {
        private final List<Glyph> glyphs = new ArrayList<>();
        private boolean obfuscated;
        private boolean overflow;

        @Override
        public boolean accept(int position, Style style, int codepoint) {
            if (style.isObfuscated()) {
                obfuscated = true;
                return false;
            }
            if (glyphs.size() >= MAX_GLYPHS_PER_ENTRY) {
                overflow = true;
                return false;
            }
            glyphs.add(new Glyph(position, codepoint, style));
            return true;
        }
    }

    private static TextSnapshot capture(FormattedCharSequence text) {
        SnapshotSink sink = new SnapshotSink();
        text.accept(sink);
        if (sink.overflow) {
            return null;
        }
        return new TextSnapshot(sink.glyphs, sink.obfuscated);
    }
}
