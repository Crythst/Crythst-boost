package io.mikaple.crythst.boost.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.backend.api.GpuDeviceBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import io.mikaple.crythst.boost.mixin.client.FrontendGpuDeviceAccessor;
import io.mikaple.crythst.boost.CrythstBoost;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;
import org.lwjgl.vulkan.VkBufferCreateInfo;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.lwjgl.vulkan.VkCommandBufferAllocateInfo;
import org.lwjgl.vulkan.VkCommandBufferBeginInfo;
import org.lwjgl.vulkan.VkCommandPoolCreateInfo;
import org.lwjgl.vulkan.VkComputePipelineCreateInfo;
import org.lwjgl.vulkan.VkDescriptorBufferInfo;
import org.lwjgl.vulkan.VkDescriptorPoolCreateInfo;
import org.lwjgl.vulkan.VkDescriptorPoolSize;
import org.lwjgl.vulkan.VkDescriptorSetAllocateInfo;
import org.lwjgl.vulkan.VkDescriptorSetLayoutBinding;
import org.lwjgl.vulkan.VkDescriptorSetLayoutCreateInfo;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkFenceCreateInfo;
import org.lwjgl.vulkan.VkMemoryAllocateInfo;
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkMemoryRequirements;
import org.lwjgl.vulkan.VkPhysicalDevice;
import org.lwjgl.vulkan.VkPhysicalDeviceMemoryProperties;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.lwjgl.vulkan.VK10.*;

/**
 * In-game raw-Vulkan integration probe.
 *
 * <p>RenderPearl 26.4.1 has no compute API, but the Vulkan backend exposes the
 * native device and compute queue. This probe uses those handles with its own
 * command pool and a small SPIR-V compute pipeline. It does not touch
 * Minecraft's command encoder or vertex buffers; it only proves that the
 * engine's Vulkan device can run the transform and that raw dispatch is viable
 * before wiring it into a render pass.</p>
 *
 * <p>The probe is a blocking debug command: it calls
 * {@code vkQueueWaitIdle}, waits for its own fence and reads the output back to
 * the CPU. It must run on the render thread and only with the Vulkan backend.</p>
 */
public final class ClientVulkanTransformProbe {
    public record Result(boolean passed, String message) {
    }

    private record BufferMemory(long buffer, long memory, long size) {
    }

    private static final int GROUP_SIZE = 128;
    private static final long MAX_OUTPUT_BYTES = 64L * 1024L * 1024L;
    private static final long MAX_INPUT_BYTES = 16L * 1024L * 1024L;
    private static final int MAX_FRAMES = 100;

    private ClientVulkanTransformProbe() {
    }

    public static Result run(int vertices, int instances, int frames) {
        RenderSystem.assertOnRenderThread();

        GpuDevice gpuDevice;
        try {
            gpuDevice = RenderSystem.tryGetDevice();
        } catch (Throwable t) {
            return new Result(false, "Vulkan probe: could not query render device: " + t);
        }
        if (!(gpuDevice instanceof FrontendGpuDevice)) {
            return new Result(false, "Vulkan probe: unexpected render device wrapper '"
                    + (gpuDevice == null ? "null" : gpuDevice.getClass().getName()) + "'");
        }
        GpuDeviceBackend backend = ((FrontendGpuDeviceAccessor) gpuDevice).crythstboost$backend();
        if (!(backend instanceof VulkanDevice vulkanDevice)) {
            return new Result(false, "Vulkan probe requires the Vulkan backend, found '"
                    + (gpuDevice.getDeviceInfo().backendName())
                    + "' (backend class " + backend.getClass().getName() + ")");
        }
        if (vertices <= 0 || instances <= 0 || frames <= 0) {
            return new Result(false, "vertices, instances and frames must be positive");
        }
        if (frames > MAX_FRAMES) {
            return new Result(false, "frames must be <= " + MAX_FRAMES);
        }

        long transformCount;
        long vertexBytes;
        long matrixBytes;
        long outputBytes;
        try {
            transformCount = Math.multiplyExact((long) vertices, (long) instances);
            vertexBytes = Math.multiplyExact((long) vertices, 16L);
            matrixBytes = Math.multiplyExact((long) instances, 64L);
            outputBytes = Math.multiplyExact(transformCount, 16L);
        } catch (ArithmeticException e) {
            return new Result(false, "probe size calculation overflowed");
        }
        if (outputBytes > MAX_OUTPUT_BYTES) {
            return new Result(false, "workload too large: output=" + outputBytes
                    + " bytes, limit=" + MAX_OUTPUT_BYTES);
        }
        if (vertexBytes + matrixBytes > MAX_INPUT_BYTES) {
            return new Result(false, "workload too large: input="
                    + (vertexBytes + matrixBytes) + " bytes, limit=" + MAX_INPUT_BYTES);
        }
        if (transformCount > Integer.MAX_VALUE / Float.BYTES) {
            return new Result(false, "workload too large for a single readback");
        }

        VkDevice device = vulkanDevice.vkDevice();
        VkPhysicalDevice physicalDevice = device.getPhysicalDevice();
        VkQueue queue = vulkanDevice.computeQueue().vkQueue();
        int queueFamily = vulkanDevice.computeQueue().queueFamilyIndex();

        long descriptorLayout = VK_NULL_HANDLE;
        long pipelineLayout = VK_NULL_HANDLE;
        long shaderModule = VK_NULL_HANDLE;
        long pipeline = VK_NULL_HANDLE;
        long descriptorPool = VK_NULL_HANDLE;
        long commandPool = VK_NULL_HANDLE;
        long fence = VK_NULL_HANDLE;
        VkPhysicalDeviceMemoryProperties memoryProperties = null;
        List<BufferMemory> buffers = new ArrayList<>();

        try {
            vulkanDevice.computeQueue().waitIdle();

            memoryProperties = VkPhysicalDeviceMemoryProperties.calloc();
            vkGetPhysicalDeviceMemoryProperties(physicalDevice, memoryProperties);
            int hostMemoryType = findMemoryType(memoryProperties,
                    VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT);
            if (hostMemoryType < 0) {
                return new Result(false, "no host-visible coherent Vulkan memory type");
            }

            float[] vertexArray = makeVertices(vertices);
            float[] matrixArray = makeMatrices(instances);
            ByteBuffer vertexUpload = floats(vertexArray);
            ByteBuffer matrixUpload = floats(matrixArray);
            BufferMemory vertexBuffer = createBuffer(device, memoryProperties, hostMemoryType,
                    vertexBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, vertexUpload);
            buffers.add(vertexBuffer);
            BufferMemory matrixBuffer = createBuffer(device, memoryProperties, hostMemoryType,
                    matrixBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, matrixUpload);
            buffers.add(matrixBuffer);
            BufferMemory outputBuffer = createBuffer(device, memoryProperties, hostMemoryType,
                    outputBytes, VK_BUFFER_USAGE_STORAGE_BUFFER_BIT, null);
            buffers.add(outputBuffer);
            MemoryUtil.memFree(vertexUpload);
            MemoryUtil.memFree(matrixUpload);
            vertexUpload = null;
            matrixUpload = null;

            try (MemoryStack stack = MemoryStack.stackPush()) {
                VkDescriptorSetLayoutBinding.Buffer bindings =
                        VkDescriptorSetLayoutBinding.calloc(3, stack);
                for (int i = 0; i < 3; i++) {
                    bindings.get(i)
                            .binding(i)
                            .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                            .descriptorCount(1)
                            .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
                }
                VkDescriptorSetLayoutCreateInfo layoutInfo =
                        VkDescriptorSetLayoutCreateInfo.calloc(stack)
                                .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                                .pBindings(bindings);
                LongBuffer layoutPtr = stack.mallocLong(1);
                check(vkCreateDescriptorSetLayout(device, layoutInfo, null, layoutPtr),
                        "vkCreateDescriptorSetLayout");
                descriptorLayout = layoutPtr.get(0);

                VkPushConstantRange.Buffer pushRange = VkPushConstantRange.calloc(1, stack);
                pushRange.get(0).stageFlags(VK_SHADER_STAGE_COMPUTE_BIT).offset(0).size(8);
                VkPipelineLayoutCreateInfo pipelineLayoutInfo =
                        VkPipelineLayoutCreateInfo.calloc(stack)
                                .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                                .pSetLayouts(stack.longs(descriptorLayout))
                                .pPushConstantRanges(pushRange);
                LongBuffer pipelineLayoutPtr = stack.mallocLong(1);
                check(vkCreatePipelineLayout(device, pipelineLayoutInfo, null, pipelineLayoutPtr),
                        "vkCreatePipelineLayout");
                pipelineLayout = pipelineLayoutPtr.get(0);

                byte[] spirv = readSpirv();
                VkShaderModuleCreateInfo moduleInfo = VkShaderModuleCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                        .pCode(stack.bytes(spirv));
                LongBuffer modulePtr = stack.mallocLong(1);
                check(vkCreateShaderModule(device, moduleInfo, null, modulePtr),
                        "vkCreateShaderModule");
                shaderModule = modulePtr.get(0);

                VkPipelineShaderStageCreateInfo stage =
                        VkPipelineShaderStageCreateInfo.calloc(stack)
                                .sType(VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO)
                                .stage(VK_SHADER_STAGE_COMPUTE_BIT)
                                .module(shaderModule)
                                .pName(stack.UTF8("main"));
                VkComputePipelineCreateInfo.Buffer pipelineInfo =
                        VkComputePipelineCreateInfo.calloc(1, stack);
                pipelineInfo.get(0)
                        .sType(VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO)
                        .stage(stage)
                        .layout(pipelineLayout);
                LongBuffer pipelinePtr = stack.mallocLong(1);
                check(vkCreateComputePipelines(device, VK_NULL_HANDLE, pipelineInfo, null,
                        pipelinePtr), "vkCreateComputePipelines");
                pipeline = pipelinePtr.get(0);

                VkDescriptorPoolSize.Buffer poolSize = VkDescriptorPoolSize.calloc(1, stack);
                poolSize.get(0).type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER).descriptorCount(3);
                VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                        .maxSets(1)
                        .pPoolSizes(poolSize);
                LongBuffer poolPtr = stack.mallocLong(1);
                check(vkCreateDescriptorPool(device, poolInfo, null, poolPtr),
                        "vkCreateDescriptorPool");
                descriptorPool = poolPtr.get(0);

                VkDescriptorSetAllocateInfo setInfo =
                        VkDescriptorSetAllocateInfo.calloc(stack)
                                .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                                .descriptorPool(descriptorPool)
                                .pSetLayouts(stack.longs(descriptorLayout));
                LongBuffer setPtr = stack.mallocLong(1);
                check(vkAllocateDescriptorSets(device, setInfo, setPtr),
                        "vkAllocateDescriptorSets");
                long descriptorSet = setPtr.get(0);

                VkDescriptorBufferInfo.Buffer[] bufferInfos =
                        new VkDescriptorBufferInfo.Buffer[3];
                for (int i = 0; i < 3; i++) {
                    bufferInfos[i] = VkDescriptorBufferInfo.calloc(1, stack);
                    bufferInfos[i].get(0)
                            .buffer(i == 0 ? vertexBuffer.buffer()
                                    : i == 1 ? matrixBuffer.buffer() : outputBuffer.buffer())
                            .offset(0)
                            .range(i == 0 ? vertexBytes : i == 1 ? matrixBytes : outputBytes);
                }
                VkWriteDescriptorSet.Buffer writes = VkWriteDescriptorSet.calloc(3, stack);
                for (int i = 0; i < 3; i++) {
                    writes.get(i)
                            .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                            .dstSet(descriptorSet)
                            .dstBinding(i)
                            .descriptorCount(1)
                            .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                            .pBufferInfo(bufferInfos[i]);
                }
                vkUpdateDescriptorSets(device, writes, null);

                VkCommandPoolCreateInfo commandPoolInfo = VkCommandPoolCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                        .queueFamilyIndex(queueFamily)
                        .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
                LongBuffer commandPoolPtr = stack.mallocLong(1);
                check(vkCreateCommandPool(device, commandPoolInfo, null, commandPoolPtr),
                        "vkCreateCommandPool");
                commandPool = commandPoolPtr.get(0);

                VkCommandBufferAllocateInfo commandAlloc =
                        VkCommandBufferAllocateInfo.calloc(stack)
                                .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                                .commandPool(commandPool)
                                .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                                .commandBufferCount(1);
                PointerBuffer commandBuffers = stack.mallocPointer(1);
                check(vkAllocateCommandBuffers(device, commandAlloc, commandBuffers),
                        "vkAllocateCommandBuffers");
                VkCommandBuffer commandBuffer =
                        new VkCommandBuffer(commandBuffers.get(0), device);

                int groups = (int) ((transformCount + GROUP_SIZE - 1) / GROUP_SIZE);
                VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO);
                check(vkBeginCommandBuffer(commandBuffer, beginInfo), "vkBeginCommandBuffer");
                vkCmdBindPipeline(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
                vkCmdBindDescriptorSets(commandBuffer, VK_PIPELINE_BIND_POINT_COMPUTE,
                        pipelineLayout, 0, stack.longs(descriptorSet), null);
                ByteBuffer pushConstants = stack.malloc(8);
                pushConstants.putInt(0, vertices).putInt(4, instances);
                vkCmdPushConstants(commandBuffer, pipelineLayout, VK_SHADER_STAGE_COMPUTE_BIT,
                        0, pushConstants);
                vkCmdDispatch(commandBuffer, groups, 1, 1);
                VkMemoryBarrier.Buffer barrier = VkMemoryBarrier.calloc(1, stack);
                barrier.get(0).sType(VK_STRUCTURE_TYPE_MEMORY_BARRIER)
                        .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_HOST_READ_BIT);
                vkCmdPipelineBarrier(commandBuffer, VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                        VK_PIPELINE_STAGE_HOST_BIT, 0, barrier, null, null);
                check(vkEndCommandBuffer(commandBuffer), "vkEndCommandBuffer");

                VkFenceCreateInfo fenceInfo = VkFenceCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_FENCE_CREATE_INFO);
                LongBuffer fencePtr = stack.mallocLong(1);
                check(vkCreateFence(device, fenceInfo, null, fencePtr), "vkCreateFence");
                fence = fencePtr.get(0);
                VkSubmitInfo submitInfo = VkSubmitInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                        .pCommandBuffers(stack.pointers(commandBuffer));
                LongBuffer fenceBuffer = stack.longs(fence);

                float[] cpuOutput = new float[(int) transformCount * 4];
                long cpuStart = System.nanoTime();
                for (int frame = 0; frame < frames; frame++) {
                    computeCpu(cpuOutput, vertices, instances, vertexArray, matrixArray);
                }
                double cpuMs = (System.nanoTime() - cpuStart) / 1.0e6 / frames;

                long gpuStart = System.nanoTime();
                for (int frame = 0; frame < frames; frame++) {
                    check(vkResetFences(device, fenceBuffer), "vkResetFences");
                    check(vkQueueSubmit(queue, submitInfo, fence), "vkQueueSubmit");
                    check(vkWaitForFences(device, fenceBuffer, true, Long.MAX_VALUE),
                            "vkWaitForFences");
                }
                double gpuMs = (System.nanoTime() - gpuStart) / 1.0e6 / frames;

                PointerBuffer mapped = stack.mallocPointer(1);
                check(vkMapMemory(device, outputBuffer.memory(), 0, outputBytes, 0, mapped),
                        "vkMapMemory");
                FloatBuffer gpuOutput = MemoryUtil.memByteBuffer(mapped.get(0),
                        (int) outputBytes).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer();
                double maxError = compare(cpuOutput, gpuOutput);
                vkUnmapMemory(device, outputBuffer.memory());

                double speedup = gpuMs <= 0.0 ? 0.0 : cpuMs / gpuMs;
                String message = String.format(
                        "transforms=%d cpu=%.3fms/frame gpu=%.3fms/frame speedup=%.2fx maxError=%.9g",
                        transformCount, cpuMs, gpuMs, speedup, maxError);
                return new Result(maxError < 1.0e-3 && gpuMs > 0.0, message);
            }
        } catch (Throwable t) {
            CrythstBoost.LOGGER.error("Vulkan transform probe failed", t);
            return new Result(false, t.toString());
        } finally {
            try {
                vulkanDevice.computeQueue().waitIdle();
            } catch (Throwable ignored) {
            }
            if (fence != VK_NULL_HANDLE) {
                vkDestroyFence(device, fence, null);
            }
            if (commandPool != VK_NULL_HANDLE) {
                vkDestroyCommandPool(device, commandPool, null);
            }
            if (descriptorPool != VK_NULL_HANDLE) {
                vkDestroyDescriptorPool(device, descriptorPool, null);
            }
            if (pipeline != VK_NULL_HANDLE) {
                vkDestroyPipeline(device, pipeline, null);
            }
            if (pipelineLayout != VK_NULL_HANDLE) {
                vkDestroyPipelineLayout(device, pipelineLayout, null);
            }
            if (shaderModule != VK_NULL_HANDLE) {
                vkDestroyShaderModule(device, shaderModule, null);
            }
            if (descriptorLayout != VK_NULL_HANDLE) {
                vkDestroyDescriptorSetLayout(device, descriptorLayout, null);
            }
            for (BufferMemory buffer : buffers) {
                vkDestroyBuffer(device, buffer.buffer(), null);
                vkFreeMemory(device, buffer.memory(), null);
            }
            if (memoryProperties != null) {
                memoryProperties.free();
            }
        }
    }

    private static BufferMemory createBuffer(VkDevice device,
                                             VkPhysicalDeviceMemoryProperties properties,
                                             int hostMemoryType, long size, int usage,
                                             ByteBuffer upload) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkBufferCreateInfo info = VkBufferCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO)
                    .size(size)
                    .usage(usage)
                    .sharingMode(VK_SHARING_MODE_EXCLUSIVE);
            LongBuffer bufferPtr = stack.mallocLong(1);
            check(vkCreateBuffer(device, info, null, bufferPtr), "vkCreateBuffer");
            long buffer = bufferPtr.get(0);
            VkMemoryRequirements requirements = VkMemoryRequirements.calloc(stack);
            vkGetBufferMemoryRequirements(device, buffer, requirements);
            int memoryType = findMemoryType(properties, requirements, hostMemoryType);
            if (memoryType < 0) {
                vkDestroyBuffer(device, buffer, null);
                throw new IllegalStateException("no compatible Vulkan memory type");
            }
            VkMemoryAllocateInfo alloc = VkMemoryAllocateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO)
                    .allocationSize(requirements.size())
                    .memoryTypeIndex(memoryType);
            LongBuffer memoryPtr = stack.mallocLong(1);
            check(vkAllocateMemory(device, alloc, null, memoryPtr), "vkAllocateMemory");
            long memory = memoryPtr.get(0);
            check(vkBindBufferMemory(device, buffer, memory, 0), "vkBindBufferMemory");
            if (upload != null) {
                PointerBuffer mapped = stack.mallocPointer(1);
                check(vkMapMemory(device, memory, 0, size, 0, mapped), "vkMapMemory");
                MemoryUtil.memByteBuffer(mapped.get(0), (int) size).put(0, upload, 0,
                        (int) size);
                vkUnmapMemory(device, memory);
            }
            return new BufferMemory(buffer, memory, size);
        }
    }

    private static int findMemoryType(VkPhysicalDeviceMemoryProperties properties, int required) {
        for (int i = 0; i < properties.memoryTypeCount(); i++) {
            if ((properties.memoryTypes(i).propertyFlags() & required) == required) {
                return i;
            }
        }
        return -1;
    }

    private static int findMemoryType(VkPhysicalDeviceMemoryProperties properties,
                                      VkMemoryRequirements requirements, int required) {
        for (int i = 0; i < properties.memoryTypeCount(); i++) {
            if ((requirements.memoryTypeBits() & (1 << i)) != 0
                    && (properties.memoryTypes(i).propertyFlags() & required) == required) {
                return i;
            }
        }
        return -1;
    }

    private static void computeCpu(float[] output, int vertices, int instances,
                                   float[] vertexData, float[] matrixData) {
        for (int instance = 0; instance < instances; instance++) {
            int matrixOffset = instance * 16;
            for (int vertex = 0; vertex < vertices; vertex++) {
                int inputOffset = vertex * 4;
                int outputOffset = (instance * vertices + vertex) * 4;
                float x = vertexData[inputOffset];
                float y = vertexData[inputOffset + 1];
                float z = vertexData[inputOffset + 2];
                output[outputOffset] = matrixData[matrixOffset] * x
                        + matrixData[matrixOffset + 4] * y
                        + matrixData[matrixOffset + 8] * z
                        + matrixData[matrixOffset + 12];
                output[outputOffset + 1] = matrixData[matrixOffset + 1] * x
                        + matrixData[matrixOffset + 5] * y
                        + matrixData[matrixOffset + 9] * z
                        + matrixData[matrixOffset + 13];
                output[outputOffset + 2] = matrixData[matrixOffset + 2] * x
                        + matrixData[matrixOffset + 6] * y
                        + matrixData[matrixOffset + 10] * z
                        + matrixData[matrixOffset + 14];
                output[outputOffset + 3] = matrixData[matrixOffset + 3] * x
                        + matrixData[matrixOffset + 7] * y
                        + matrixData[matrixOffset + 11] * z
                        + matrixData[matrixOffset + 15];
            }
        }
    }

    private static double compare(float[] cpu, FloatBuffer gpu) {
        double maxError = 0.0;
        for (int i = 0; i < cpu.length; i++) {
            maxError = Math.max(maxError, Math.abs((double) cpu[i] - gpu.get(i)));
        }
        return maxError;
    }

    private static float[] makeVertices(int vertices) {
        float[] result = new float[vertices * 4];
        for (int i = 0; i < vertices; i++) {
            int offset = i * 4;
            result[offset] = (i % 7) * 0.125f;
            result[offset + 1] = ((i / 7) % 5) * 0.25f;
            result[offset + 2] = ((i / 35) % 3) * 0.5f;
            result[offset + 3] = 1.0f;
        }
        return result;
    }

    private static float[] makeMatrices(int instances) {
        float[] result = new float[instances * 16];
        for (int i = 0; i < instances; i++) {
            int offset = i * 16;
            float scale = 0.75f + (i % 17) * 0.015f;
            result[offset] = scale;
            result[offset + 5] = scale;
            result[offset + 10] = scale;
            result[offset + 12] = (i % 257) * 0.25f;
            result[offset + 13] = (i % 113) * 0.5f;
            result[offset + 14] = (i % 61) * 0.75f;
            result[offset + 15] = 1.0f;
        }
        return result;
    }

    private static ByteBuffer floats(float[] values) {
        ByteBuffer buffer = MemoryUtil.memAlloc(values.length * Float.BYTES)
                .order(java.nio.ByteOrder.nativeOrder());
        buffer.asFloatBuffer().put(values);
        return buffer;
    }

    private static byte[] readSpirv() {
        try (InputStream input = ClientVulkanTransformProbe.class.getResourceAsStream(
                "/assets/crythst_boost/shaders/ar_transform.spv")) {
            if (input == null) {
                throw new IllegalStateException("ar_transform.spv is missing");
            }
            return input.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException("could not read ar_transform.spv", e);
        }
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " returned " + result);
        }
    }
}
