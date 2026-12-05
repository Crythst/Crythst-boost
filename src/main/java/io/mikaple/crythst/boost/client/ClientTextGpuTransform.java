package io.mikaple.crythst.boost.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import com.mojang.renderpearl.api.vertex.VertexFormatElement;
import com.mojang.renderpearl.backend.api.GpuDeviceBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import com.mojang.renderpearl.frontend.FrontendGpuDevice;
import io.mikaple.crythst.boost.BoostConfig;
import io.mikaple.crythst.boost.CrythstBoost;
import io.mikaple.crythst.boost.mixin.client.FrontendGpuDeviceAccessor;
import io.mikaple.crythst.boost.mixin.client.StagedVertexBufferAccessor;
import io.mikaple.crythst.boost.mixin.client.StagedVertexBufferDrawAccessor;
import net.minecraft.client.gui.font.TextRenderable;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.StagedVertexBuffer;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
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
import java.util.Map;

import static org.lwjgl.vulkan.VK10.*;

/**
 * Experimental GPU transform for GUI/HUD text only.
 *
 * <p>Minecraft 26.3 builds glyph quads on the CPU with the text's pose matrix
 * already applied. This helper records each {@code GlyphRenderState} build,
 * submits the local-space vertices instead, and after the staged GUI vertex
 * buffer has been uploaded, runs a raw Vulkan compute pass that applies the
 * captured matrix in place.</p>
 *
 * <p>This is deliberately narrow and conservative:</p>
 * <ul>
 *   <li>only the two GUI text pipelines, never world text;</li>
 *   <li>only the Vulkan RenderPearl backend, every other backend keeps the
 *       vanilla CPU path;</li>
 *   <li>off unless {@code clientTextGpuTransform} is enabled;</li>
 *   <li>the per-frame path is blocking. {@code GuiRenderer.draw()} flushes the
 *       engine upload, waits for a compute fence, then submits a graphics
 *       synchronization command buffer and waits for its fence. This is slow,
 *       but it is the only way to use the existing upload without touching
 *       RenderPearl's command encoder internals.</li>
 * </ul>
 */
public final class ClientTextGpuTransform {
    private static final int GROUP_SIZE = 64;
    private static final int PUSH_CONSTANT_SIZE = 16 * 4 + 3 * 4;
    private static final int POSITION_FLOATS = 3;

    private static final Matrix4f IDENTITY = new Matrix4f();
    private static final Map<StagedVertexBuffer.Draw, Integer> DRAW_VERTEX_COUNTS =
            new IdentityHashMap<>();
    private static final List<TextRun> RUNS = new ArrayList<>();

    private static StagedVertexBuffer.Draw currentDraw;
    private static GpuDevice checkedDevice;
    private static boolean backendSupported;
    private static boolean runtimeFailed;

    private static final Map<Long, Long> TIMELINE_SEMAPHORES = new HashMap<>();
    private static final Map<Long, Long> TIMELINE_VALUES = new HashMap<>();

    private record PendingTextWork(long value, long commandPool, long descriptorPool,
                                   long uploadReady, long descriptorSetLayout,
                                   long pipelineLayout, long shaderModule, long pipeline) {
    }

    private static final Deque<PendingTextWork> PENDING_WORK = new ArrayDeque<>();

    private ClientTextGpuTransform() {
    }

    /** Called before the element's vertices are built. */
    public static void beginElement(StagedVertexBuffer.Draw draw) {
        currentDraw = draw != null && supported() ? draw : null;
    }

    /** Called after the element's vertices have been built. */
    public static void endElement() {
        currentDraw = null;
    }

    /**
     * Redirect target for {@code GlyphRenderState.buildVertices}. Only GUI text
     * glyphs on a supported backend are replayed with an identity matrix and a
     * counting consumer; everything else keeps the vanilla call untouched.
     */
    public static void capture(TextRenderable renderable, Matrix4fc pose,
                               VertexConsumer buffer, int packedLightCoords,
                               boolean flat) {
        StagedVertexBuffer.Draw draw = currentDraw;
        if (draw == null || !supported()) {
            renderable.render(pose, buffer, packedLightCoords, flat);
            return;
        }
        RenderPipeline pipeline = renderable.guiPipeline();
        if (pipeline != RenderPipelines.GUI_TEXT
                && pipeline != RenderPipelines.GUI_TEXT_GRAYSCALE) {
            renderable.render(pose, buffer, packedLightCoords, flat);
            return;
        }

        int startVertex = DRAW_VERTEX_COUNTS.getOrDefault(draw, 0);
        CountingConsumer counting = new CountingConsumer(buffer);
        renderable.render(IDENTITY, counting, packedLightCoords, flat);
        if (counting.count == 0) {
            return;
        }
        DRAW_VERTEX_COUNTS.put(draw, startVertex + counting.count);
        RUNS.add(new TextRun(draw, startVertex, counting.count, new Matrix4f(pose)));
    }

    /**
     * Applies all recorded runs to the current staged GUI vertex buffer. Must
     * be called on the render thread after {@code StagedVertexBuffer.upload()}.
     */
    public static void apply(StagedVertexBuffer stagedVertexBuffer) {
        if (RUNS.isEmpty()) {
            clearFrame();
            return;
        }
        if (!supported()) {
            clearFrame();
            return;
        }

        GpuDevice gpuDevice;
        VulkanDevice vulkanDevice;
        GpuBuffer currentBuffer;
        try {
            gpuDevice = RenderSystem.getDevice();
            if (!(gpuDevice instanceof FrontendGpuDevice)) {
                clearFrame();
                return;
            }
            GpuDeviceBackend backend =
                    ((FrontendGpuDeviceAccessor) gpuDevice).crythstboost$backend();
            if (!(backend instanceof VulkanDevice found)) {
                clearFrame();
                return;
            }
            vulkanDevice = found;
            currentBuffer = ((StagedVertexBufferAccessor) stagedVertexBuffer)
                    .crythstboost$currentVertexBuffer();
        } catch (Throwable t) {
            logFailure("could not query Vulkan device", t);
            clearFrame();
            return;
        }

        if (!(currentBuffer instanceof VulkanGpuBuffer vulkanBuffer)) {
            clearFrame();
            return;
        }

        List<PreparedRun> prepared;
        try {
            prepared = prepareRuns(vulkanBuffer);
        } catch (Throwable t) {
            logFailure("could not prepare GPU text runs; disabling it for this device", t);
            runtimeFailed = true;
            clearFrame();
            return;
        }
        if (prepared.isEmpty()) {
            clearFrame();
            return;
        }

        VkDevice device = vulkanDevice.vkDevice();
        VkQueue graphicsQueue = vulkanDevice.graphicsQueue().vkQueue();
        int graphicsQueueFamily = vulkanDevice.graphicsQueue().queueFamilyIndex();
        // The engine may pick a dedicated compute family. The GUI vertex buffer
        // was created with exclusive sharing on the graphics family, so using a
        // different family would require an ownership transfer. Prefer the
        // compute queue when it shares the graphics family; otherwise run the
        // compute pipeline on the graphics queue (which always supports compute
        // in RenderPearl's queue selection).
        boolean sameFamily =
                vulkanDevice.computeQueue().queueFamilyIndex() == graphicsQueueFamily;
        VkQueue computeQueue = sameFamily
                ? vulkanDevice.computeQueue().vkQueue()
                : graphicsQueue;
        int computeQueueFamily = sameFamily
                ? vulkanDevice.computeQueue().queueFamilyIndex()
                : graphicsQueueFamily;

        boolean deferred = false;
        long descriptorSetLayout = VK_NULL_HANDLE;
        long pipelineLayout = VK_NULL_HANDLE;
        long shaderModule = VK_NULL_HANDLE;
        long pipeline = VK_NULL_HANDLE;
        long descriptorPool = VK_NULL_HANDLE;
        long commandPool = VK_NULL_HANDLE;
        long uploadReady = VK_NULL_HANDLE;

        try {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                long timeline = timelineSemaphore(device);
                drainPending(device, timeline);
                long timelineValue = nextTimelineValue(device);
                VkDescriptorSetLayoutBinding.Buffer binding =
                        VkDescriptorSetLayoutBinding.calloc(1, stack);
                binding.get(0)
                        .binding(0)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .descriptorCount(1)
                        .stageFlags(VK_SHADER_STAGE_COMPUTE_BIT);
                VkDescriptorSetLayoutCreateInfo layoutInfo =
                        VkDescriptorSetLayoutCreateInfo.calloc(stack)
                                .sType(VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO)
                                .pBindings(binding);
                LongBuffer handle = stack.mallocLong(1);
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

                byte[] spirv = readSpirv();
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

                VkDescriptorPoolSize.Buffer poolSize = VkDescriptorPoolSize.calloc(1, stack);
                poolSize.get(0)
                        .type(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .descriptorCount(1);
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

                VkDescriptorBufferInfo.Buffer bufferInfo =
                        VkDescriptorBufferInfo.calloc(1, stack);
                bufferInfo.get(0)
                        .buffer(vulkanBuffer.vkBuffer())
                        .offset(0)
                        .range(VK_WHOLE_SIZE);
                VkWriteDescriptorSet.Buffer write = VkWriteDescriptorSet.calloc(1, stack);
                write.get(0)
                        .sType(VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET)
                        .dstSet(descriptorSet)
                        .dstBinding(0)
                        .descriptorCount(1)
                        .descriptorType(VK_DESCRIPTOR_TYPE_STORAGE_BUFFER)
                        .pBufferInfo(bufferInfo);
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
                        .dstAccessMask(VK_ACCESS_SHADER_READ_BIT);
                vkCmdPipelineBarrier(computeCommands,
                        VK_PIPELINE_STAGE_TRANSFER_BIT
                                | VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
                        VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT, 0,
                        beforeDispatch, null, null);

                vkCmdBindPipeline(computeCommands, VK_PIPELINE_BIND_POINT_COMPUTE, pipeline);
                vkCmdBindDescriptorSets(computeCommands, VK_PIPELINE_BIND_POINT_COMPUTE,
                        pipelineLayout, 0, stack.longs(descriptorSet), null);

                ByteBuffer push = stack.malloc(PUSH_CONSTANT_SIZE)
                        .order(ByteOrder.nativeOrder());
                for (PreparedRun run : prepared) {
                    writePushConstants(push, run);
                    vkCmdPushConstants(computeCommands, pipelineLayout,
                            VK_SHADER_STAGE_COMPUTE_BIT, 0, push);
                    int groups = (run.vertexCount + GROUP_SIZE - 1) / GROUP_SIZE;
                    vkCmdDispatch(computeCommands, groups, 1, 1);
                }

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
                // only submits at the end of the frame. Flush it now. This is a
                // blocking, experimental path: without this submit a compute
                // queue dispatch would race the upload copy.
                RenderSystem.getDevice().createCommandEncoder().submit();

                // Signal after the upload submission on the graphics queue. The
                // compute submission waits on this semaphore, so it sees the
                // uploaded vertex data even when the compute queue is a
                // different queue in the same family.
                // LWJGL omits a setter for signalSemaphoreCount on this
                // struct, so write the count through the generated unsafe hook.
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

                vulkanDevice.createCommandEncoder().waitSemaphore(timeline, timelineValue,
                        VK_PIPELINE_STAGE_VERTEX_INPUT_BIT);

                PENDING_WORK.addLast(new PendingTextWork(timelineValue, commandPool,
                        descriptorPool, uploadReady, descriptorSetLayout, pipelineLayout,
                        shaderModule, pipeline));
                commandPool = VK_NULL_HANDLE;
                descriptorPool = VK_NULL_HANDLE;
                uploadReady = VK_NULL_HANDLE;
                descriptorSetLayout = VK_NULL_HANDLE;
                pipelineLayout = VK_NULL_HANDLE;
                shaderModule = VK_NULL_HANDLE;
                pipeline = VK_NULL_HANDLE;
                deferred = true;
            }
        } catch (Throwable t) {
            logFailure("GPU text transform failed; disabling it for this device", t);
            runtimeFailed = true;
            try {
                vulkanDevice.computeQueue().waitIdle();
                vulkanDevice.graphicsQueue().waitIdle();
            } catch (Throwable ignored) {
            }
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
            if (pipeline != VK_NULL_HANDLE) {
                vkDestroyPipeline(device, pipeline, null);
            }
            if (pipelineLayout != VK_NULL_HANDLE) {
                vkDestroyPipelineLayout(device, pipelineLayout, null);
            }
            if (shaderModule != VK_NULL_HANDLE) {
                vkDestroyShaderModule(device, shaderModule, null);
            }
            if (descriptorSetLayout != VK_NULL_HANDLE) {
                vkDestroyDescriptorSetLayout(device, descriptorSetLayout, null);
            }
            // `deferred` is intentionally not read here: every non-null handle
            // was cleared before deferral, so the blocks above only fire when the
            // compute submission was never handed off.
            if (deferred) {
                // nothing to do; pending work owns the handles
            }
            clearFrame();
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
                PendingTextWork work = PENDING_WORK.pollFirst();
                if (work.pipeline != VK_NULL_HANDLE) {
                    vkDestroyPipeline(device, work.pipeline, null);
                }
                if (work.pipelineLayout != VK_NULL_HANDLE) {
                    vkDestroyPipelineLayout(device, work.pipelineLayout, null);
                }
                if (work.shaderModule != VK_NULL_HANDLE) {
                    vkDestroyShaderModule(device, work.shaderModule, null);
                }
                if (work.descriptorSetLayout != VK_NULL_HANDLE) {
                    vkDestroyDescriptorSetLayout(device, work.descriptorSetLayout, null);
                }
                if (work.commandPool != VK_NULL_HANDLE) {
                    vkDestroyCommandPool(device, work.commandPool, null);
                }
                if (work.descriptorPool != VK_NULL_HANDLE) {
                    vkDestroyDescriptorPool(device, work.descriptorPool, null);
                }
                if (work.uploadReady != VK_NULL_HANDLE) {
                    vkDestroySemaphore(device, work.uploadReady, null);
                }
            }
        }
    }

    private static List<PreparedRun> prepareRuns(VulkanGpuBuffer vertexBuffer) {
        List<PreparedRun> prepared = new ArrayList<>();
        long bufferFloats = vertexBuffer.size() / Float.BYTES;
        for (TextRun run : RUNS) {
            if (run.vertexCount <= 0) {
                continue;
            }
            StagedVertexBufferDrawAccessor draw =
                    (StagedVertexBufferDrawAccessor) (Object) run.draw;
            VertexFormat format = draw.crythstboost$format();
            if (format != DefaultVertexFormat.POSITION_TEX_COLOR) {
                return List.of();
            }
            VertexFormatElement position = format.getElement("Position");
            int vertexSize = format.getVertexSize();
            if (position == null || position.offset() != 0
                    || vertexSize <= 0 || vertexSize % Float.BYTES != 0) {
                return List.of();
            }
            int strideFloats = vertexSize / Float.BYTES;
            int vertexOffset = draw.crythstboost$vertexOffset();
            if (vertexOffset < 0 || vertexOffset % Float.BYTES != 0) {
                return List.of();
            }
            long firstFloat = (long) vertexOffset / Float.BYTES
                    + (long) run.startVertex * strideFloats;
            long endFloat = firstFloat + (long) run.vertexCount * strideFloats;
            if (firstFloat < 0 || endFloat > bufferFloats) {
                return List.of();
            }
            if (run.vertexCount > Integer.MAX_VALUE - GROUP_SIZE) {
                return List.of();
            }
            PreparedRun last = prepared.isEmpty() ? null : prepared.get(prepared.size() - 1);
            if (last != null
                    && last.draw == run.draw
                    && last.firstFloat + (long) last.vertexCount * last.strideFloats
                            == firstFloat
                    && last.transform.equals(run.transform)) {
                last.vertexCount += run.vertexCount;
            } else {
                prepared.add(new PreparedRun(run.draw, firstFloat, run.vertexCount,
                        strideFloats, new Matrix4f(run.transform)));
            }
        }
        return prepared;
    }

    private static void writePushConstants(ByteBuffer push, PreparedRun run) {
        run.transform.get(push.position(0).asFloatBuffer());
        push.putInt(16 * Float.BYTES, (int) run.firstFloat);
        push.putInt(16 * Float.BYTES + Float.BYTES, run.vertexCount);
        push.putInt(16 * Float.BYTES + 2 * Float.BYTES, run.strideFloats);
    }

    private static boolean supported() {
        if (!BoostConfig.get().clientTextGpuTransform || !ClientAutoGpuTransform.allowed()
                || runtimeFailed) {
            return false;
        }
        GpuDevice device;
        try {
            device = RenderSystem.tryGetDevice();
        } catch (Throwable t) {
            return false;
        }
        if (device == null) {
            return false;
        }
        if (device == checkedDevice) {
            return backendSupported;
        }
        boolean supported = false;
        try {
            if (device instanceof FrontendGpuDevice) {
                GpuDeviceBackend backend =
                        ((FrontendGpuDeviceAccessor) device).crythstboost$backend();
                supported = backend instanceof VulkanDevice;
            }
        } catch (Throwable t) {
            supported = false;
        }
        checkedDevice = device;
        backendSupported = supported;
        return supported;
    }

    private static void clearFrame() {
        currentDraw = null;
        DRAW_VERTEX_COUNTS.clear();
        RUNS.clear();
    }

    private static byte[] readSpirv() {
        try (InputStream input = ClientTextGpuTransform.class.getResourceAsStream(
                "/assets/crythst_boost/shaders/gui_text_transform.spv")) {
            if (input == null) {
                throw new IllegalStateException("gui_text_transform.spv is missing");
            }
            return input.readAllBytes();
        } catch (IOException e) {
            throw new IllegalStateException("could not read gui_text_transform.spv", e);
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

    private record TextRun(StagedVertexBuffer.Draw draw, int startVertex, int vertexCount,
                           Matrix4f transform) {
    }

    private static final class PreparedRun {
        private final StagedVertexBuffer.Draw draw;
        private final long firstFloat;
        private int vertexCount;
        private final int strideFloats;
        private final Matrix4f transform;

        private PreparedRun(StagedVertexBuffer.Draw draw, long firstFloat, int vertexCount,
                            int strideFloats, Matrix4f transform) {
            this.draw = draw;
            this.firstFloat = firstFloat;
            this.vertexCount = vertexCount;
            this.strideFloats = strideFloats;
            this.transform = transform;
        }
    }

    /**
     * Counts vertices while forwarding every call to the real buffer builder.
     * A wrapper is required because the builder's vertex count is private and
     * only finalized when the engine uploads the draw.
     */
    private static final class CountingConsumer implements VertexConsumer {
        private final VertexConsumer delegate;
        private int count;

        private CountingConsumer(VertexConsumer delegate) {
            this.delegate = delegate;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            count++;
            delegate.addVertex(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            delegate.setColor(r, g, b, a);
            return this;
        }

        @Override
        public VertexConsumer setColor(int color) {
            delegate.setColor(color);
            return this;
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            delegate.setUv(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            delegate.setUv1(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            delegate.setUv2(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv3(float u, float v) {
            delegate.setUv3(u, v);
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            delegate.setNormal(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            delegate.setLineWidth(width);
            return this;
        }
    }
}
