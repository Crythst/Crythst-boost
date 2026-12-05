package io.mikaple.crythst.boost.mixin.client;

import io.mikaple.crythst.boost.client.CrythstSignTextCache;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Caches whether a sign is blank. {@code SignBlockEntity} replaces its
 * {@code SignText} instance on edits, so reference equality invalidates the
 * cache without walking components every frame.
 */
@Mixin(SignBlockEntity.class)
public abstract class SignBlockEntityTextCacheMixin implements CrythstSignTextCache {
    @Unique
    private SignText crythstboost$cachedFront;
    @Unique
    private SignText crythstboost$cachedBack;
    @Unique
    private boolean crythstboost$blank;
    @Unique
    private boolean crythstboost$initialized;

    @Override
    public boolean crythstboost$isBlank(SignText front, SignText back) {
        if (this.crythstboost$initialized
                && front == this.crythstboost$cachedFront
                && back == this.crythstboost$cachedBack) {
            return this.crythstboost$blank;
        }
        boolean blank = !CrythstSignTextCache.hasVisibleText(front)
                && !CrythstSignTextCache.hasVisibleText(back);
        this.crythstboost$cachedFront = front;
        this.crythstboost$cachedBack = back;
        this.crythstboost$blank = blank;
        this.crythstboost$initialized = true;
        return blank;
    }
}
