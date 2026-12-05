package io.mikaple.crythst.boost.client;

import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.SignText;

import java.util.List;

/**
 * Implemented by {@code SignBlockEntity} through a mixin so the blank-sign test
 * can be cached on the block entity instead of re-walking its components every
 * frame.
 */
public interface CrythstSignTextCache {
    boolean crythstboost$isBlank(SignText front, SignText back);

    static boolean hasVisibleText(SignText text) {
        if (text == null) {
            return false;
        }
        List<Component> messages = text.getMessages(false);
        for (int i = 0; i < messages.size(); i++) {
            if (!messages.get(i).getString().isEmpty()) {
                return true;
            }
        }
        return false;
    }
}
