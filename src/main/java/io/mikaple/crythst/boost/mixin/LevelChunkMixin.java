package io.mikaple.crythst.boost.mixin;

import io.mikaple.crythst.boost.BoostServer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps the native air mirror in sync with accepted block writes. The hook is
 * a no-op unless the section has already been mirrored.
 */
@Mixin(LevelChunk.class)
public abstract class LevelChunkMixin {
    @Inject(method = "setBlockState", at = @At("RETURN"))
    private void crythstboost$afterSetBlockState(BlockPos pos, BlockState state, int flags,
                                                 CallbackInfoReturnable<BlockState> cir) {
        BlockState previous = cir.getReturnValue();
        if (previous == null) {
            return;
        }
        Level level = ((LevelChunk) (Object) this).getLevel();
        if (level instanceof ServerLevel serverLevel) {
            // `onPlace` and block-entity creation can re-enter setBlockState on
            // the same position. Read the final state instead of trusting the
            // argument captured before those callbacks ran.
            BlockState current = ((LevelChunk) (Object) this).getBlockState(pos);
            BoostServer.onBlockChanged(serverLevel, pos, current.isAir());
        }
    }
}
