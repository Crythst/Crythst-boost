package io.mikaple.crythst.boost.mixin.client;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes the GPU buffer created by the engine upload. */
@Mixin(StagedVertexBuffer.class)
public interface StagedVertexBufferAccessor {
    @Accessor("currentVertexBuffer")
    GpuBuffer crythstboost$currentVertexBuffer();
}
