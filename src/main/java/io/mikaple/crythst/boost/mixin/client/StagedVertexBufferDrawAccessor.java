package io.mikaple.crythst.boost.mixin.client;

import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Reads the final format and byte offset assigned to a draw during upload. */
@Mixin(StagedVertexBuffer.Draw.class)
public interface StagedVertexBufferDrawAccessor {
    @Accessor("format")
    VertexFormat crythstboost$format();

    @Accessor("vertexOffset")
    int crythstboost$vertexOffset();

    @Accessor("quadSorting")
    VertexSorting crythstboost$quadSorting();
}
