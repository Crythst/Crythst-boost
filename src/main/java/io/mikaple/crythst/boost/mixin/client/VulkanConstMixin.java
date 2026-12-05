package io.mikaple.crythst.boost.mixin.client;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.backend.vulkan.VulkanConst;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import static org.lwjgl.vulkan.VK10.VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;

/**
 * The engine's vertex buffers are created with VERTEX | COPY_DST only, which
 * makes them illegal storage-buffer descriptors. Add STORAGE_BUFFER while
 * leaving the RenderPearl usage flags and memory allocation untouched.
 *
 * <p>This is applied unconditionally for vertex buffers so buffers already in
 * the pool remain usable when the experimental flag is toggled at runtime.
 * Normal rendering is unaffected; it only widens the Vulkan usage mask.</p>
 */
@Mixin(VulkanConst.class)
public abstract class VulkanConstMixin {
    @Inject(method = "bufferUsageToVk", at = @At("RETURN"), cancellable = true)
    private static void crythstboost$addStorageForVertexBuffers(
            int usage, CallbackInfoReturnable<Integer> cir) {
        if ((usage & GpuBuffer.USAGE_VERTEX) != 0) {
            cir.setReturnValue(cir.getReturnValue() | VK_BUFFER_USAGE_STORAGE_BUFFER_BIT);
        }
    }
}
