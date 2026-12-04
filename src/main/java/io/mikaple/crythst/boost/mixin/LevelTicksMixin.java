package io.mikaple.crythst.boost.mixin;

import io.mikaple.crythst.boost.CrythstBoost;
import io.mikaple.crythst.boost.nativebridge.NativeTickIndex;
import io.mikaple.crythst.boost.nativebridge.NativeTickRegistry;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.ticks.LevelChunkTicks;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Queue;
import java.util.function.LongPredicate;

/**
 * Optional native acceleration for the O(chunks) `sortContainersToTick` scan.
 *
 * <p>Only the "which containers have a due next tick" selection moves to Rust.
 * `LevelChunkTicks` remains authoritative for the scheduled ticks, their
 * priority/subTickOrder and persistence, so the actual drain order is
 * unchanged. The mixin is inert unless a {@link NativeTickIndex} is attached
 * (config `nativeScheduledTicks=true`).</p>
 */
@Mixin(LevelTicks.class)
public abstract class LevelTicksMixin {
    @Shadow
    @Final
    private Long2ObjectMap<LevelChunkTicks<?>> allContainers;

    @Shadow
    @Final
    private Long2LongMap nextTickForContainer;

    @Shadow
    @Final
    private Queue<LevelChunkTicks<?>> containersToTick;

    @Shadow
    @Final
    private LongPredicate tickCheck;

    @Inject(method = "addContainer", at = @At("RETURN"))
    private void crythstboost$addContainer(ChunkPos pos, LevelChunkTicks<?> container,
                                           CallbackInfo ci) {
        NativeTickIndex index = NativeTickRegistry.get((LevelTicks<?>) (Object) this);
        if (index == null) {
            return;
        }
        ScheduledTick<?> next = container.peek();
        if (next == null) {
            index.remove(pos.pack());
        } else {
            index.put(pos.pack(), next.triggerTick());
        }
    }

    @Inject(method = "removeContainer", at = @At("RETURN"))
    private void crythstboost$removeContainer(ChunkPos pos, CallbackInfo ci) {
        NativeTickIndex index = NativeTickRegistry.get((LevelTicks<?>) (Object) this);
        if (index != null) {
            index.remove(pos.pack());
        }
    }

    @Inject(method = "updateContainerScheduling", at = @At("RETURN"))
    private void crythstboost$updateContainerScheduling(ScheduledTick<?> nextTick,
                                                        CallbackInfo ci) {
        NativeTickIndex index = NativeTickRegistry.get((LevelTicks<?>) (Object) this);
        if (index != null) {
            index.put(ChunkPos.pack(nextTick.pos()), nextTick.triggerTick());
        }
    }

    @Inject(method = "clearArea", at = @At("RETURN"))
    private void crythstboost$clearArea(BoundingBox area, CallbackInfo ci) {
        NativeTickIndex index = NativeTickRegistry.get((LevelTicks<?>) (Object) this);
        if (index != null) {
            index.rebuild(nextTickForContainer);
        }
    }

    @Inject(method = "sortContainersToTick", at = @At("HEAD"), cancellable = true)
    private void crythstboost$sortContainersToTick(long currentTick, CallbackInfo ci) {
        NativeTickIndex index = NativeTickRegistry.get((LevelTicks<?>) (Object) this);
        if (index == null) {
            return;
        }
        if (!index.beginDue(currentTick)) {
            CrythstBoost.LOGGER.error("Native tick index beginDue failed; "
                    + "falling back to the vanilla LevelTicks scan for this tick");
            return;
        }

        while (true) {
            int count = index.pollPending();
            if (count < 0) {
                // The native pending batch may be partially unconsumed. Rebuild
                // from the authoritative Java map and let the vanilla scan run
                // so no due container can be lost.
                index.rebuild(nextTickForContainer);
                CrythstBoost.LOGGER.error("Native tick index pollPending failed; "
                        + "rebuilt from LevelTicks and falling back to the vanilla scan");
                return;
            }
            if (count == 0) {
                break;
            }
            for (int i = 0; i < count; i++) {
                long chunkKey = index.keyAt(i);
                long storedTick = index.tickAt(i);
                LevelChunkTicks<?> candidate = allContainers.get(chunkKey);
                if (candidate == null) {
                    nextTickForContainer.remove(chunkKey);
                    continue;
                }
                ScheduledTick<?> scheduled = candidate.peek();
                if (scheduled == null) {
                    nextTickForContainer.remove(chunkKey);
                } else if (scheduled.triggerTick() > currentTick) {
                    nextTickForContainer.put(chunkKey, scheduled.triggerTick());
                    index.put(chunkKey, scheduled.triggerTick());
                } else if (tickCheck.test(chunkKey)) {
                    nextTickForContainer.remove(chunkKey);
                    containersToTick.add(candidate);
                } else {
                    // Vanilla leaves non-tickable chunks in
                    // nextTickForContainer; reinsert the authoritative value.
                    long authoritative = nextTickForContainer.containsKey(chunkKey)
                            ? nextTickForContainer.get(chunkKey)
                            : storedTick;
                    index.put(chunkKey, authoritative);
                }
            }
        }
        ci.cancel();
    }
}
