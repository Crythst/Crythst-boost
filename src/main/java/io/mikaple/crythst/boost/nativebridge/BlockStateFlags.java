package io.mikaple.crythst.boost.nativebridge;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.Orientation;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * Per-block-state flags used by Rust to skip updates whose vanilla method is a
 * provable no-op.
 *
 * <p>The flags are derived from the actual class hierarchy: a block is
 * "neighbour no-op" only when neither it nor any intermediate superclass
 * declares {@code neighborChanged}; the same applies to {@code updateShape}.
 * Blocks that override either method always execute. Air is always a no-op for
 * both.</p>
 *
 * <p>This detects Java overrides, not bytecode injected into
 * {@code BlockBehaviour} by another mod's mixin. Servers with such global
 * mixins should set {@code skipNoopBlockUpdates=false}.</p>
 */
public final class BlockStateFlags {
    public static final byte AIR = 1;
    public static final byte NEIGHBOR_NOOP = 2;
    public static final byte SHAPE_NOOP = 4;

    private static final Class<?>[] NEIGHBOR_PARAMS = {
            BlockState.class, Level.class, BlockPos.class, Block.class,
            Orientation.class, boolean.class
    };
    private static final Class<?>[] SHAPE_PARAMS = {
            BlockState.class, LevelReader.class, ScheduledTickAccess.class,
            BlockPos.class, Direction.class, BlockPos.class, BlockState.class,
            RandomSource.class
    };

    private BlockStateFlags() {
    }

    public static byte[] build() {
        int size = Block.BLOCK_STATE_REGISTRY.size();
        byte[] flags = new byte[size];
        Map<Class<?>, Byte> classFlags = new HashMap<>();
        for (int stateId = 0; stateId < size; stateId++) {
            BlockState state = Block.stateById(stateId);
            Block block = state.getBlock();
            int value = classFlags.computeIfAbsent(block.getClass(), BlockStateFlags::classFlags);
            if (state.isAir()) {
                value |= AIR;
            }
            flags[stateId] = (byte) value;
        }
        return flags;
    }

    private static byte classFlags(Class<?> type) {
        int flags = 0;
        if (!overrides(type, "neighborChanged", NEIGHBOR_PARAMS)) {
            flags |= NEIGHBOR_NOOP;
        }
        if (!overrides(type, "updateShape", SHAPE_PARAMS)) {
            flags |= SHAPE_NOOP;
        }
        return (byte) flags;
    }

    private static boolean overrides(Class<?> type, String name, Class<?>[] parameters) {
        for (Class<?> current = type;
             current != null && current != BlockBehaviour.class;
             current = current.getSuperclass()) {
            try {
                Method method = current.getDeclaredMethod(name, parameters);
                if (!method.isSynthetic()) {
                    return true;
                }
            } catch (NoSuchMethodException ignored) {
                // Keep walking up.
            }
        }
        return false;
    }
}
