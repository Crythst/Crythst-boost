package io.mikaple.crythst.boost.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.api.vertex.VertexFormatElement;
import com.mojang.renderpearl.backend.api.GpuDeviceBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import io.mikaple.crythst.boost.CrythstBoost;
import io.mikaple.crythst.boost.mixin.client.FrontendGpuDeviceAccessor;
import io.mikaple.crythst.boost.mixin.client.StagedVertexBufferAccessor;
import io.mikaple.crythst.boost.mixin.client.StagedVertexBufferDrawAccessor;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.joml.Matrix4f;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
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
import org.lwjgl.vulkan.VkMemoryBarrier;
import org.lwjgl.vulkan.VkPipelineLayoutCreateInfo;
import org.lwjgl.vulkan.VkPipelineShaderStageCreateInfo;
import org.lwjgl.vulkan.VkPushConstantRange;
import org.lwjgl.vulkan.VkQueue;
import org.lwjgl.vulkan.VK12;
import org.lwjgl.vulkan.VkSemaphoreCreateInfo;
import org.lwjgl.vulkan.VkSemaphoreTypeCreateInfo;
import org.lwjgl.vulkan.VkTimelineSemaphoreSubmitInfo;
import org.lwjgl.vulkan.VkShaderModuleCreateInfo;
import org.lwjgl.vulkan.VkSubmitInfo;
import org.lwjgl.vulkan.VkWriteDescriptorSet;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.LongBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Shared raw-Vulkan range transform over the engine's staged vertex buffer.
 *
 * <p>This is the common low-level helper for experimental GPU transform paths.
 * It deliberately knows nothing about GUI text or entity models: callers record
 * vertex ranges plus the pose matrix that should be applied, and this class
 * creates the compute pipeline, binds the engine's {@link VulkanGpuBuffer} as an
 * SSBO and dispatches one range at a time.</p>
 *
 * <p>Only the Vulkan RenderPearl backend is supported. The current frame path is
 * blocking: the engine upload is submitted, the compute queue waits on a fence,
 * and a short graphics command buffer establishes the cross-queue visibility
 * dependency before feature draws are recorded. The compute pipeline chain is
 * cached per frontend device; descriptor/command pools, fences and semaphores
 * are still created and destroyed per apply call.</p>
 */
public final class ClientGpuRangeTransform {
    private static final int GROUP_SIZE = 64;
    /** totalVertices + runCount, padded to 16 bytes. */
    private static final int PUSH_CONSTANT_SIZE = 4 * Integer.BYTES;
    /** std430 Run: mat4 + five uints + three padding uints. */
    private static final int RUN_BYTES = 96;

    private ClientGpuRangeTransform() {
    }

    /** A captured range in the staged vertex buffer, in draw-local vertex units. */
    public record Run(StagedVertexBuffer.Draw draw, int startVertex, int vertexCount,
                      Matrix4f transform) {
    }

    /** Position layout for a vertex format, in 4-byte units. */
    public record Layout(int strideFloats, int positionOffsetFloats) {
    }

    /**
     * Validates a vertex format for the raw float shader. The shader reads the
     * first three position floats, so the position must be RGB32_FLOAT and both
     * the position offset and the vertex stride must be 4-byte aligned.
     */
    public static Layout layout(VertexFormat format) {
        if (format == null) {
            return null;
        }
        VertexFormatElement position =
                format.getElement(DefaultVertexFormat.POSITION_SEMANTIC_NAME);
        int vertexSize = format.getVertexSize();
        if (position == null
                || position.format() != GpuFormat.RGB32_FLOAT
                || position.offset() < 0
                || position.offset() % Float.BYTES != 0
                || vertexSize <= 0
                || vertexSize % Float.BYTES != 0) {
            return null;
        }
        return new Layout(vertexSize / Float.BYTES,
                position.offset() / Float.BYTES);
    }

    /**
     * Applies the captured ranges to the currently uploaded staged vertex
     * buffer. Must be called on the render thread after
     * {@link StagedVertexBuffer#upload()}.
     */
    public static void apply(StagedVertexBuffer stagedVertexBuffer, List<Run> runs,
                             String spirvResource) {
        if (runs.isEmpty()) {
            return;
        }

        GpuDevice gpuDevice;
        VulkanDevice vulkanDevice;
        GpuBuffer currentBuffer;
        try {
            gpuDevice = RenderSystem.getDevice();
            if (!(gpuDevice instanceof FrontendGpuDevice)) {
                return;
            }
            GpuDeviceBackend backend =
                    ((FrontendGpuDeviceAccessor) gpuDevice).crythstboost$backend();
            if (!(backend instanceof VulkanDevice found)) {
                return;
            }
            vulkanDevice = found;
            currentBuffer = ((StagedVertexBufferAccessor) stagedVertexBuffer)
                    .crythstboost$currentVertexBuffer();
        } catch (Throwable t) {
            logFailure("could not query Vulkan device", t);
            return;
        }

        if (!(currentBuffer instanceof VulkanGpuBuffer vulkanBuffer)) {
            return;
        }

        List<PreparedRun> prepared;
        try {
            prepared = prepareRuns(vulkanBuffer, runs);
        } catch (Throwable t) {
            logFailure("could not prepare GPU ranges", t);
            throw new IllegalStateException("could not prepare GPU ranges", t);
        }
        if (prepared.isEmpty()) {
            return;
        }

        VkDevice device = vulkanDevice.vkDevice();
        VkQueue graphicsQueue = vulkanDevice.graphicsQueue().vkQueue();
        int graphicsQueueFamily = vulkanDevice.graphicsQueue().queueFamilyIndex();
        boolean sameFamily =
                vulkanDevice.computeQueue().queueFamilyIndex() == graphicsQueueFamily;
        VkQueue computeQueue = sameFamily
                ? vulkanDevice.computeQueue().vkQueue()
                : graphicsQueue;
        int computeQueueFamily = sameFamily
                ? vulkanDevice.computeQueue().queueFamilyIndex()
                : graphicsQueueFamily;

        boolean runBufferDeferred = false;
        GpuBuffer runGpuBuffer;
        VulkanGpuBuffer runVulkanBuffer;
        try {
            runGpuBuffer = gpuDevice.createBuffer(
                    () -> "crythstboost transform runs",
                    GpuBuffer.USAGE_VERTEX, buildRunBuffer(prepared));
        } catch (Throwable t) {
            logFailure("could not create GPU run buffer", t);
            throw new IllegalStateException("could not create GPU run buffer", t);
        }
        if (!(runGpuBuffer instanceof VulkanGpuBuffer foundRunBuffer)) {
            runGpuBuffer.close();
            return;
        }
        runVulkanBuffer = foundRunBuffer;

        long descriptorPool = VK_NULL_HANDLE;
        long commandPool = VK_NULL_HANDLE;
        long uploadReady = VK_NULL_HANDLE;

        try {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                LongBuffer handle = stack.mallocLong(1);
                long timeline = timelineSemaphore(device);
                drainPending(device, timeline);
                long timelineValue = nextTimelineValue(device);
                PipelineCache pipelineCache;
                try {
                    pipelineCache = pipelineCache(gpuDevice, device, spirvResource,
                            stack, handle);
                } catch (Throwable t) {
                    throw new IllegalStateException(
                            "could not create Vulkan transform pipeline", t);
                }
                long descriptorSetLayout = pipelineCache.descriptorSetLayout;
                long pipelineLayout = pipelineCache.pipelineLayout;
                long pipeline = pipelineCache.pipeline;

                VkDescriptorPoolSize.Buffer poolSize = VkDescriptorPoolSize.calloc(1, stack);
                poolSize.get(0)
                        .type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .descriptorCount(2);
                VkDescriptorPoolCreateInfo poolInfo = VkDescriptorPoolCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO)
                        .maxSets(1)
                        .pPoolSizes(poolSize);
                check(vkCreateDescriptorPool(device, poolInfo, null, handle),
                        "vkCreateDescriptorPool");
                descriptorPool = handle.get(0);

                VkDescriptorSetAllocateInfo setInfo = VkDescriptorSetAllocateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO)
                        .descriptorPool(descriptorPool)
                        .pSetLayouts(stack.longs(descriptorSetLayout));
                check(vkAllocateDescriptorSets(device, setInfo, handle),
                        "vkAllocateDescriptorSets");
                long descriptorSet = handle.get(0);

                VkDescriptorBufferInfo.Buffer vertexInfo =
                        VkDescriptorBufferInfo.calloc(1, stack);
                vertexInfo.get(0)
                        .buffer(vulkanBuffer.vkBuffer())
                        .offset(0)
                        .range(VK_WHOLE_SIZE);
                VkDescriptorBufferInfo.Buffer runInfo =
                        VkDescriptorBufferInfo.calloc(1, stack);
                runInfo.get(0)
                        .buffer(runVulkanBuffer.vkBuffer())
                        .offset(0)
                        .range(VK_WHOLE_SIZE);
                VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(2, stack);
                write.get(0)
                        .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                        .dstSet(descriptorSet)
                        .dstBinding(0)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .pBufferInfo(vertexInfo);
                write.get(1)
                        .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                        .dstSet(descriptorSet)
                        .dstBinding(1)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .pBufferInfo(runInfo);
                vkUpdateDescriptorSets(device, write, null);

                VkCommandPoolCreateInfo commandPoolInfo = VkCommandPoolCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO)
                        .queueFamilyIndex(computeQueueFamily)
                        .flags(VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT);
                check(vkCreateCommandPool(device, commandPoolInfo, null, handle),
                        "vkCreateCommandPool");
                commandPool = handle.get(0);

                VkCommandBufferAllocateInfo commandAlloc =
                        VkCommandBufferAllocateInfo.calloc(stack)
                                .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO)
                                .commandPool(commandPool)
                                .level(VK_COMMAND_BUFFER_LEVEL_PRIMARY)
                                .commandBufferCount(1);
                PointerBuffer commandBuffers = stack.mallocPointer(1);
                check(vkAllocateCommandBuffers(device, commandAlloc, commandBuffers),
                        "vkAllocateCommandBuffers");
                VkCommandBuffer computeCommands =
                        new VkCommandBuffer(commandBuffers.get(0), device);

                VkCommandBufferBeginInfo beginInfo = VkCommandBufferBeginInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO);
                check(vkBeginCommandBuffer(computeCommands, beginInfo),
                        "vkBeginCommandBuffer");

                VkMemoryBarrier.Buffer beforeDispatch = VkMemoryBarrier.calloc(1, stack);
                beforeDispatch.get(0)
                        .sType(VK_STRUCTURE_TYPE_MEMORY_BARRIER)
                        .srcAccessMask(VK_ACCESS_TRANSFER_WRITE_BIT
                                | VK_ACCESS_MEMORY_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_SHADER_READ_BIT
                                | VK_ACCESS_SHADER_WRITE_BIT);
                vkCmdPipelineBarrier(computeCommands,
                        VK_PIPELINE_STAGE_TRANSFER_BIT
                                | VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                        beforeDispatch, null, null);

                vkCmdBindPipeline(computeCommands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
                vkCmdBindDescriptorSets(computeCommands, VK_PIPELINE_BIND_POINT_COMPUTE,
                        pipelineLayout, 0, stack.longs(descriptorSet), null);

                long totalVertices = 0L;
                for (PreparedRun run : prepared) {
                    totalVertices += run.vertexCount;
                }
                if (totalVertices > Integer.MAX_VALUE) {
                    throw new IllegalStateException("too many vertices: " + totalVertices);
                }
                ByteBuffer push = stack.malloc(PUSH_CONSTANT_SIZE)
                        .order(ByteOrder.nativeOrder());
                push.putInt(0, (int) totalVertices);
                push.putInt(Integer.BYTES, prepared.size());
                push.putInt(2 * Integer.BYTES, 0);
                push.putInt(3 * Integer.BYTES, 0);
                vkCmdPushConstants(computeCommands, pipelineLayout,
                        VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
                int groups = ((int) totalVertices + GROUP_SIZE - 1) / GROUP_SIZE;
                vkCmdDispatch(computeCommands, groups, 1, 1);

                VkMemoryBarrier.Buffer afterDispatch = VkMemoryBarrier.calloc(1, stack);
                afterDispatch.get(0)
                        .sType(VK_STRUCTURE_TYPE_MEMORY_BARRIER)
                        .srcAccessMask(VK_ACCESS_SHADER_WRITE_BIT)
                        .dstAccessMask(VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT
                                | VK_ACCESS_MEMORY_READ_BIT);
                vkCmdPipelineBarrier(computeCommands,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,
                        VK_PIPELINE_STAGE_VERTEX_INPUT_BIT, 0,
                        afterDispatch, null, null);

                check(vkEndCommandBuffer(computeCommands), "vkEndCommandBuffer");

                VkSemaphoreCreateInfo semaphoreInfo = VkSemaphoreCreateInfo.calloc(stack)
                        .sType(VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO);
                check(vkCreateSemaphore(device, semaphoreInfo, null, handle),
                        "vkCreateSemaphore (upload)");
                uploadReady = handle.get(0);

                // The engine records the upload into its persistent encoder but
                // only submits at the end of the frame. Flush it now so the
                // compute dispatch cannot race the upload copy.
                RenderSystem.getDevice().createCommandEncoder().submit();

                VkSubmitInfo.Buffer signalUpload = VkSubmitInfo.calloc(1, stack)
                        .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                        .pSignalSemaphores(stack.longs(uploadReady));
                VkSubmitInfo.nsignalSemaphoreCount(signalUpload.address(), 1);
                check(vkQueueSubmit(graphicsQueue, signalUpload, VK_NULL_HANDLE),
                        "vkQueueSubmit (upload signal)");

                VkTimelineSemaphoreSubmitInfo timelineInfo =
                        VkTimelineSemaphoreSubmitInfo.calloc(stack)
                                .sType(VK12.VK_STRUCTURE_TYPE_TIMELINE_SEMAPHORE_SUBMIT_INFO)
                                .waitSemaphoreValueCount(1)
                                .pWaitSemaphoreValues(stack.longs(0L))
                                .signalSemaphoreValueCount(1)
                                .pSignalSemaphoreValues(stack.longs(timelineValue));
                VkSubmitInfo.Buffer computeSubmit = VkSubmitInfo.calloc(1, stack)
                        .sType(VK_STRUCTURE_TYPE_SUBMIT_INFO)
                        .waitSemaphoreCount(1)
                        .pWaitSemaphores(stack.longs(uploadReady))
                        .pWaitDstStageMask(stack.ints(VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT))
                        .pCommandBuffers(stack.pointers(computeCommands))
                        .pSignalSemaphores(stack.longs(timeline));
                VkSubmitInfo.nsignalSemaphoreCount(computeSubmit.address(), 1);
                computeSubmit.pNext(timelineInfo.address());
                check(vkQueueSubmit(computeQueue, computeSubmit, VK_NULL_HANDLE),
                        "vkQueueSubmit (compute)");

                // Make the engine's next graphics submission wait for this
                // compute signal instead of blocking the render thread on a fence.
                vulkanDevice.createCommandEncoder().waitSemaphore(timeline, timelineValue,
                        VK_PIPELINE_STAGE_VERTEX_INPUT_BIT);

                PENDING_WORK.addLast(new PendingGpuWork(timelineValue, commandPool,
                        descriptorPool, uploadReady, runGpuBuffer));
                commandPool = VK_NULL_HANDLE;
                descriptorPool = VK_NULL_HANDLE;
                uploadReady = VK_NULL_HANDLE;
                runBufferDeferred = true;
            }
        } catch (Throwable t) {
            try {
                vulkanDevice.computeQueue().waitIdle();
                vulkanDevice.graphicsQueue().waitIdle();
            } catch (Throwable ignored) {
            }
            throw t instanceof RuntimeException runtime
                    ? runtime
                    : new IllegalStateException("GPU range transform failed", t);
        } finally {
            if (uploadReady != VK_NULL_HANDLE) {
                vkDestroySemaphore(device, uploadReady, null);
            }
            if (commandPool != VK_NULL_HANDLE) {
                vkDestroyCommandPool(device, commandPool, null);
            }
            if (descriptorPool != VK_NULL_HANDLE) {
                vkDestroyDescriptorPool(device, descriptorPool, null);
            }
            if (!runBufferDeferred) {
                runGpuBuffer.close();
            }
        }
    }

    /**
     * Cached pipeline chain. {@code vkDevice} pins the native device the handles
     * belong to; the shader module is kept alive for the pipeline lifetime even
     * though Vulkan allows destroying it after pipeline creation.
     */
    private record PipelineCache(long vkDevice, long descriptorSetLayout,
                                 long pipelineLayout, long shaderModule, long pipeline) {
    }

    /**
     * Keyed by the frontend device object identity, not just the raw
     * {@code VkDevice} address: a closed and recreated device can reuse the same
     * native address, and returning old handles would be use-after-free.
     */
    private static final Map<GpuDevice, Map<String, PipelineCache>> PIPELINE_CACHES =
            new IdentityHashMap<>();

    /** Timeline semaphore + next value per native device. */
    private static final Map<Long, Long> TIMELINE_SEMAPHORES = new HashMap<>();
    private static final Map<Long, Long> TIMELINE_VALUES = new HashMap<>();

    private record PendingGpuWork(long value, long commandPool, long descriptorPool,
                                  long uploadReady, GpuBuffer runBuffer) {
    }

    private static final Deque<PendingGpuWork> PENDING_WORK = new ArrayDeque<>();

    private static PipelineCache pipelineCache(GpuDevice gpuDevice, VkDevice device,
                                               String resource, MemoryStack stack,
                                               LongBuffer handle) {
        long deviceHandle = device.address();
        Map<String, PipelineCache> perDevice = PIPELINE_CACHES.get(gpuDevice);
        if (perDevice != null) {
            PipelineCache cached = perDevice.get(resource);
            if (cached != null && cached.vkDevice() == deviceHandle) {
                return cached;
            }
        } else {
            perDevice = new HashMap<>();
            PIPELINE_CACHES.put(gpuDevice, perDevice);
        }

        long descriptorSetLayout = VK_NULL_HANDLE;
        long pipelineLayout = VK_NULL_HANDLE;
        long shaderModule = VK_NULL_HANDLE;
        long pipeline = VK_NULL_HANDLE;
        try {
            VkDescriptorSetLayoutBinding.Buffer binding =
                    VkDescriptorSetLayoutBinding.calloc(2, stack);
            for (int i = 0; i < 2; i++) {
                binding.get(i)
                        .binding(i)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .descriptorCount(1)
                        .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
            }
            VkDescriptorSetLayoutCreateInfo layoutInfo =
                    VkDescriptorSetLayoutCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                            .pBindings(binding);
            check(vkCreateDescriptorSetLayout(device, layoutInfo, null, handle),
                    "vkCreateDescriptorSetLayout");
            descriptorSetLayout = handle.get(0);

            VkPushConstantRange.Buffer pushRange = VkPushConstantRange.calloc(1, stack);
            pushRange.get(0)
                    .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT)
                    .offset(0)
                    .size(PUSH_CONSTANT_SIZE);
            VkPipelineLayoutCreateInfo pipelineLayoutInfo =
                    VkPipelineLayoutCreateInfo.calloc(stack)
                            .sType(VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO)
                            .pSetLayouts(stack.longs(descriptorSetLayout))
                            .pPushConstantRanges(pushRange);
            check(vkCreatePipelineLayout(device, pipelineLayoutInfo, null, handle),
                    "vkCreatePipelineLayout");
            pipelineLayout = handle.get(0);

            byte[] spirv = readSpirv(resource);
            VkShaderModuleCreateInfo moduleInfo = VkShaderModuleCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO)
                    .pCode(stack.bytes(spirv));
            check(vkCreateShaderModule(device, moduleInfo, null, handle),
                    "vkCreateShaderModule");
            shaderModule = handle.get(0);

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
            check(vkCreateComputePipelines(device, VK_NULL_HANDLE, pipelineInfo, null,
                    handle), "vkCreateComputePipelines");
            pipeline = handle.get(0);

            PipelineCache cache = new PipelineCache(deviceHandle, descriptorSetLayout,
                    pipelineLayout, shaderModule, pipeline);
            perDevice.put(resource, cache);
            return cache;
        } catch (Throwable t) {
            if (pipeline != VK_NULL_HANDLE) {
                vkDestroyPipeline(device, pipeline, null);
            }
            if (shaderModule != VK_NULL_HANDLE) {
                vkDestroyShaderModule(device, shaderModule, null);
            }
            if (pipelineLayout != VK_NULL_HANDLE) {
                vkDestroyPipelineLayout(device, pipelineLayout, null);
            }
            if (descriptorSetLayout != VK_NULL_HANDLE) {
                vkDestroyDescriptorSetLayout(device, descriptorSetLayout, null);
            }
            throw t;
        }
    }

    private static long timelineSemaphore(VkDevice device) {
        long deviceHandle = device.address();
        Long existing = TIMELINE_SEMAPHORES.get(deviceHandle);
        if (existing != null) {
            return existing;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            VkSemaphoreTypeCreateInfo typeInfo = VkSemaphoreTypeCreateInfo.calloc(stack)
                    .sType(VK12.VK_STRUCTURE_TYPE_SEMAPHORE_TYPE_CREATE_INFO)
                    .semaphoreType(VK12.VK_SEMAPHORE_TYPE_TIMELINE)
                    .initialValue(0L);
            VkSemaphoreCreateInfo info = VkSemaphoreCreateInfo.calloc(stack)
                    .sType(VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO)
                    .pNext(typeInfo.address());
            LongBuffer handle = stack.mallocLong(1);
            check(vkCreateSemaphore(device, info, null, handle), "vkCreateSemaphore (timeline)");
            long semaphore = handle.get(0);
            TIMELINE_SEMAPHORES.put(deviceHandle, semaphore);
            TIMELINE_VALUES.put(deviceHandle, 0L);
            return semaphore;
        }
    }

    private static long nextTimelineValue(VkDevice device) {
        long deviceHandle = device.address();
        long value = TIMELINE_VALUES.getOrDefault(deviceHandle, 0L) + 1L;
        TIMELINE_VALUES.put(deviceHandle, value);
        return value;
    }

    private static void drainPending(VkDevice device, long timeline) {
        if (PENDING_WORK.isEmpty()) {
            return;
        }
        try (MemoryStack stack = MemoryStack.stackPush()) {
            LongBuffer value = stack.mallocLong(1);
            check(VK12.vkGetSemaphoreCounterValue(device, timeline, value),
                    "vkGetSemaphoreCounterValue");
            long completed = value.get(0);
            while (!PENDING_WORK.isEmpty() && PENDING_WORK.peekFirst().value <= completed) {
                PendingGpuWork work = PENDING_WORK.pollFirst();
                if (work.commandPool != VK_NULL_HANDLE) {
                    vkDestroyCommandPool(device, work.commandPool, null);
                }
                if (work.descriptorPool != VK_NULL_HANDLE) {
                    vkDestroyDescriptorPool(device, work.descriptorPool, null);
                }
                if (work.uploadReady != VK_NULL_HANDLE) {
                    vkDestroySemaphore(device, work.uploadReady, null);
                }
                if (work.runBuffer != null) {
                    work.runBuffer.close();
                }
            }
        }
    }

    private static List<PreparedRun> prepareRuns(VulkanGpuBuffer vertexBuffer, List<Run> runs) {
        List<PreparedRun> prepared = new ArrayList<>();
        long bufferFloats = vertexBuffer.size() / Float.BYTES;
        for (Run run : runs) {
            if (run.vertexCount() <= 0) {
                continue;
            }
            StagedVertexBufferDrawAccessor draw =
                    (StagedVertexBufferDrawAccessor) (Object) run.draw();
            Layout layout = layout(draw.crythstboost$format());
            if (layout == null) {
                throw new IllegalStateException(
                        "GPU transform requires a float RGB32 position layout");
            }
            int vertexOffset = draw.crythstboost$vertexOffset();
            if (vertexOffset < 0 || vertexOffset % Float.BYTES != 0) {
                throw new IllegalStateException(
                        "unaligned vertex offset " + vertexOffset);
            }
            long firstFloat = (long) vertexOffset / Float.BYTES
                    + (long) run.startVertex() * layout.strideFloats();
            long endFloat = firstFloat + (long) run.vertexCount() * layout.strideFloats();
            if (firstFloat < 0 || endFloat > bufferFloats) {
                throw new IllegalStateException(
                        "GPU transform range [" + firstFloat + ", " + endFloat
                                + ") outside " + bufferFloats + " floats");
            }
            if (run.vertexCount() > Integer.MAX_VALUE - GROUP_SIZE) {
                throw new IllegalStateException(
                        "GPU transform range too large: " + run.vertexCount());
            }
            PreparedRun last = prepared.isEmpty() ? null : prepared.get(prepared.size() - 1);
            if (last != null
                    && last.draw == run.draw()
                    && last.firstFloat + (long) last.vertexCount * last.strideFloats
                            == firstFloat
                    && last.positionOffsetFloats == layout.positionOffsetFloats()
                    && last.transform.equals(run.transform())) {
                last.vertexCount += run.vertexCount();
            } else {
                prepared.add(new PreparedRun(run.draw(), firstFloat, run.vertexCount(),
                        layout.strideFloats(), layout.positionOffsetFloats(),
                        new Matrix4f(run.transform())));
            }
        }
        return prepared;
    }

    private static ByteBuffer buildRunBuffer(List<PreparedRun> runs) {
        ByteBuffer data = ByteBuffer.allocateDirect(runs.size() * RUN_BYTES)
                .order(ByteOrder.nativeOrder());
        int vertexStart = 0;
        for (PreparedRun run : runs) {
            run.vertexStart = vertexStart;
            // JOML's ByteBuffer getter writes at the current position but does
            // not advance it, so move past the 16 matrix floats explicitly.
            int matrixStart = data.position();
            run.transform.get(data);
            data.position(matrixStart + 16 * Float.BYTES);
            data.putInt((int) run.firstFloat);
            data.putInt(run.vertexCount);
            data.putInt(run.strideFloats);
            data.putInt(run.positionOffsetFloats);
            data.putInt(run.vertexStart);
            data.putInt(0);
            data.putInt(0);
            data.putInt(0);
            vertexStart += run.vertexCount;
        }
        data.flip();
        return data;
    }

    private static byte[] readSpirv(String resource) {
        try (InputStream input = ClientGpuRangeTransform.class.getResourceAsStream(resource)) {
            if (input == null) {
                throw new IllegalStateException(resource + " is missing");
            }
            return input.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException("could not read " + resource, e);
        }
    }

    private static void logFailure(String message, Throwable t) {
        CrythstBoost.LOGGER.error(message, t);
    }

    private static void check(int result, String operation) {
        if (result != VK_SUCCESS) {
            throw new IllegalStateException(operation + " returned " + result);
        }
    }

    private static final class PreparedRun {
        private final StagedVertexBuffer.Draw draw;
        private final long firstFloat;
        private int vertexCount;
        private int vertexStart;
        private final int strideFloats;
        private final int positionOffsetFloats;
        private final Matrix4f transform;

        private PreparedRun(StagedVertexBuffer.Draw draw, long firstFloat, int vertexCount,
                            int strideFloats, int positionOffsetFloats, Matrix4f transform) {
            this.draw = draw;
            this.firstFloat = firstFloat;
            this.vertexCount = vertexCount;
            this.strideFloats = strideFloats;
            this.positionOffsetFloats = positionOffsetFloats;
            this.transform = transform;
        }
    }
}
