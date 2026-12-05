package io.mikaple.crythst.boost.nativebridge;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.ScheduledTickAccess;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RedstoneWireBlock;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.redstone.Orientation;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * Per-block-state flags used by Rust for no-op skipping and native redstone
 * wire target calculation.
 *
 * <p>Conductor status is only marked "known" when the block uses the default
 * shape/support/conductor methods; blocks with custom position-dependent
 * shapes stay unknown so Rust returns -1 and Java falls back.</p>
 */
public final class BlockStateFlags {
    public static final byte AIR = 1;
    public static final byte NEIGHBOR_NOOP = 2;
    public static final byte SHAPE_NOOP = 4;
    public static final byte REDSTONE_WIRE = 8;
    public static final byte CONDUCTOR_KNOWN = 16;
    public static final byte CONDUCTOR = 32;
    public static final byte SIGNAL_SOURCE = 64;
    public static final byte SIGNAL_15 = (byte) 128;

    private static final Class<?>[] NEIGHBOR_PARAMS = {
            BlockState.class, Level.class, BlockPos.class, Block.class,
            Orientation.class, boolean.class
    };
    private static final Class<?>[] SHAPE_PARAMS = {
            BlockState.class, LevelReader.class, ScheduledTickAccess.class,
            BlockPos.class, Direction.class, BlockPos.class, BlockState.class,
            RandomSource.class
    };
    private static final Class<?>[] CONDUCTOR_PARAMS = {
            BlockState.class, BlockGetter.class, BlockPos.class
    };
    private static final Class<?>[] GET_SHAPE_PARAMS = {
            BlockState.class, BlockGetter.class, BlockPos.class, CollisionContext.class
    };
    private static final Class<?>[] SIGNAL_PARAMS = {
            BlockState.class, BlockGetter.class, BlockPos.class, Direction.class
    };
    private static final Class<?>[] OWN_SIGNAL_PARAMS = {
            BlockState.class, BlockGetter.class, BlockPos.class
    };

    private BlockStateFlags() {
    }

    public static byte[] build() {
        int size = Block.BLOCK_STATE_REGISTRY.size();
        byte[] flags = new byte[size];
        Map<Class<?>, Byte> classFlags = new HashMap<>();
        for (int stateId = 0; stateId < size; stateId++) {
            BlockState state = Block.stateById(stateId);
            int value = classFlags.computeIfAbsent(state.getBlock().getClass(),
                    BlockStateFlags::classFlags);
            if (state.isAir()) {
                value |= AIR | CONDUCTOR_KNOWN;
                value &= ~CONDUCTOR;
            } else if ((value & CONDUCTOR_KNOWN) != 0) {
                value |= CONDUCTOR;
            }
            if (state.is(Blocks.REDSTONE_WIRE)) {
                value |= REDSTONE_WIRE | CONDUCTOR_KNOWN;
                value &= ~CONDUCTOR;
            }
            if (state.isSignalSource()) {
                value |= SIGNAL_SOURCE;
            }
            if (state.is(Blocks.REDSTONE_BLOCK)) {
                value |= SIGNAL_15;
            }
            flags[stateId] = (byte) value;
        }
        return flags;
    }

    public static byte[] buildPowers() {
        int size = Block.BLOCK_STATE_REGISTRY.size();
        byte[] powers = new byte[size];
        for (int stateId = 0; stateId < size; stateId++) {
            BlockState state = Block.stateById(stateId);
            if (state.is(Blocks.REDSTONE_WIRE)) {
                powers[stateId] = (byte) (int) state.getValue(RedstoneWireBlock.POWER);
            }
        }
        return powers;
    }

    private static byte classFlags(Class<?> type) {
        int flags = 0;
        if (!overrides(type, "neighborChanged", NEIGHBOR_PARAMS)) {
            flags |= NEIGHBOR_NOOP;
        }
        if (!overrides(type, "updateShape", SHAPE_PARAMS)) {
            flags |= SHAPE_NOOP;
        }
        if (!overrides(type, "isRedstoneConductor", CONDUCTOR_PARAMS)
                && !overrides(type, "getBlockSupportShape", CONDUCTOR_PARAMS)
                && !overrides(type, "getShape", GET_SHAPE_PARAMS)) {
            flags |= CONDUCTOR_KNOWN;
        }
        if (overrides(type, "getSignal", SIGNAL_PARAMS)
                || overrides(type, "getDirectSignal", SIGNAL_PARAMS)
                || overrides(type, "ownSignal", OWN_SIGNAL_PARAMS)) {
            flags |= SIGNAL_SOURCE;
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
