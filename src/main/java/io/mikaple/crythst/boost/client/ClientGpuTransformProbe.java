package io.mikaple.crythst.boost.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.device.GpuDevice;
import io.mikaple.crythst.boost.CrythstBoost;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.FloatBuffer;
import java.nio.charset.StandardCharsets;

/**
 * In-game integration probe for the Accelerated-Rendering-style compute path.
 *
 * <p>This does not replace Minecraft's renderer yet. It runs the same
 * model-space-vertex + per-instance-matrix transform on the client's OpenGL
 * context, verifies it against a CPU reference, and reports the measured
 * dispatch time. The result tells us whether the driver path is viable before
 * wiring it into {@code SubmitNodeCollector}.</p>
 *
 * <p>This is a blocking debug command: the last timestamp query and the output
 * readback stall the render thread until the GPU has finished. The workload is
 * therefore deliberately small by default and capped below. It must only be
 * called from the render thread and only on an OpenGL backend; other backends
 * return a failed result without touching GL state.</p>
 */
public final class ClientGpuTransformProbe {
    public record Result(boolean passed, String message) {
    }

    private static final int GROUP_SIZE = 128;
    private static final int SSBO_BINDING_COUNT = 3;
    private static final long MAX_OUTPUT_BYTES = 64L * 1024L * 1024L;
    private static final long MAX_INPUT_BYTES = 16L * 1024L * 1024L;
    private static final int MAX_FRAMES = 100;
    private static final String OPENGL_BACKEND = "OpenGL";

    private ClientGpuTransformProbe() {
    }

    public static Result run(int vertices, int instances, int frames) {
        RenderSystem.assertOnRenderThread();

        GpuDevice device;
        String backend;
        try {
            device = RenderSystem.tryGetDevice();
            if (device == null) {
                return new Result(false, "GPU transform probe: render device is not initialized");
            }
            backend = device.getDeviceInfo().backendName();
        } catch (Throwable t) {
            return new Result(false, "GPU transform probe: could not query render backend: " + t);
        }
        if (!OPENGL_BACKEND.equals(backend)) {
            return new Result(false, "GPU transform probe requires the OpenGL backend, found '"
                    + backend + "'");
        }

        if (vertices <= 0 || instances <= 0 || frames <= 0) {
            return new Result(false, "vertices, instances and frames must be positive");
        }
        if (frames > MAX_FRAMES) {
            return new Result(false, "frames must be <= " + MAX_FRAMES
                    + " (the probe blocks the render thread)");
        }

        final long transformCount;
        final long vertexBytes;
        final long matrixBytes;
        final long outputBytes;
        try {
            transformCount = Math.multiplyExact((long) vertices, (long) instances);
            vertexBytes = Math.multiplyExact((long) vertices, 16L);
            matrixBytes = Math.multiplyExact((long) instances, 64L);
            outputBytes = Math.multiplyExact(transformCount, 16L);
        } catch (ArithmeticException e) {
            return new Result(false, "vertex/instance count overflows the probe size calculation");
        }
        if (outputBytes > MAX_OUTPUT_BYTES) {
            return new Result(false, "workload too large: output would be " + outputBytes
                    + " bytes, limit is " + MAX_OUTPUT_BYTES + " bytes");
        }
        if (vertexBytes + matrixBytes > MAX_INPUT_BYTES) {
            return new Result(false, "workload too large: input buffers would be "
                    + (vertexBytes + matrixBytes) + " bytes, limit is "
                    + MAX_INPUT_BYTES + " bytes");
        }
        if (transformCount > Integer.MAX_VALUE / Float.BYTES) {
            return new Result(false, "workload too large for a single readback");
        }
        final int transformCountInt = (int) transformCount;
        final int vertexFloats = (int) (vertexBytes / Float.BYTES);
        final int matrixFloats = (int) (matrixBytes / Float.BYTES);
        final int outputFloats = (int) (outputBytes / Float.BYTES);

        int program = 0;
        int vertexBuffer = 0;
        int transformBuffer = 0;
        int outputBuffer = 0;
        int startQuery = 0;
        int endQuery = 0;
        FloatBuffer vertexUpload = null;
        FloatBuffer matrixUpload = null;
        FloatBuffer cpuOutput = null;
        FloatBuffer gpuOutput = null;

        boolean touchedGl = false;
        int savedProgram = 0;
        int savedBufferBinding = 0;
        int[] savedBaseBindings = new int[SSBO_BINDING_COUNT];
        int[] scratch = new int[1];

        try {
            GLCapabilities capabilities = GL.getCapabilities();
            if (!capabilities.OpenGL43) {
                return new Result(false, "OpenGL 4.3 compute shaders are unavailable");
            }

            savedProgram = GL46C.glGetInteger(GL46C.GL_CURRENT_PROGRAM);
            savedBufferBinding = GL46C.glGetInteger(GL46C.GL_SHADER_STORAGE_BUFFER_BINDING);
            for (int i = 0; i < SSBO_BINDING_COUNT; i++) {
                GL46C.glGetIntegeri_v(GL46C.GL_SHADER_STORAGE_BUFFER_BINDING, i, scratch);
                savedBaseBindings[i] = scratch[0];
            }
            touchedGl = true;

            GL46C.glGetIntegeri_v(GL46C.GL_MAX_COMPUTE_WORK_GROUP_COUNT, 0, scratch);
            long maxGroupCount = Integer.toUnsignedLong(scratch[0]);
            GL46C.glGetIntegeri_v(GL46C.GL_MAX_COMPUTE_WORK_GROUP_SIZE, 0, scratch);
            long maxGroupSize = Integer.toUnsignedLong(scratch[0]);
            int maxInvocations = GL46C.glGetInteger(GL46C.GL_MAX_COMPUTE_WORK_GROUP_INVOCATIONS);
            if (GROUP_SIZE > maxGroupSize || GROUP_SIZE > maxInvocations) {
                return new Result(false, "driver compute work-group limits are too small for "
                        + GROUP_SIZE + " invocations (size=" + maxGroupSize
                        + ", invocations=" + maxInvocations + ")");
            }
            long groups = (transformCount + GROUP_SIZE - 1L) / GROUP_SIZE;
            if (groups > maxGroupCount || groups > Integer.MAX_VALUE) {
                return new Result(false, "workload needs " + groups
                        + " work groups, driver limit is " + maxGroupCount);
            }

            program = createProgram();
            vertexBuffer = GL46C.glGenBuffers();
            transformBuffer = GL46C.glGenBuffers();
            outputBuffer = GL46C.glGenBuffers();

            vertexUpload = MemoryUtil.memAllocFloat(vertexFloats);
            for (int i = 0; i < vertices; i++) {
                int offset = i * 4;
                vertexUpload.put(offset, (i % 7) * 0.125f);
                vertexUpload.put(offset + 1, ((i / 7) % 5) * 0.25f);
                vertexUpload.put(offset + 2, ((i / 35) % 3) * 0.5f);
                vertexUpload.put(offset + 3, 1.0f);
            }

            matrixUpload = MemoryUtil.memAllocFloat(matrixFloats);
            for (int i = 0; i < instances; i++) {
                fillMatrix(matrixUpload, i * 16, i);
            }

            GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, vertexBuffer);
            GL46C.glBufferData(GL46C.GL_SHADER_STORAGE_BUFFER, vertexUpload,
                    GL46C.GL_STATIC_DRAW);
            GL46C.glBindBufferBase(GL46C.GL_SHADER_STORAGE_BUFFER, 0, vertexBuffer);

            GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, transformBuffer);
            GL46C.glBufferData(GL46C.GL_SHADER_STORAGE_BUFFER, matrixUpload,
                    GL46C.GL_STATIC_DRAW);
            GL46C.glBindBufferBase(GL46C.GL_SHADER_STORAGE_BUFFER, 1, transformBuffer);

            GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, outputBuffer);
            GL46C.glBufferData(GL46C.GL_SHADER_STORAGE_BUFFER, outputBytes, GL46C.GL_DYNAMIC_DRAW);
            GL46C.glBindBufferBase(GL46C.GL_SHADER_STORAGE_BUFFER, 2, outputBuffer);

            GL46C.glUseProgram(program);
            int vertexLocation = GL46C.glGetUniformLocation(program, "vertexCount");
            int instanceLocation = GL46C.glGetUniformLocation(program, "instanceCount");
            if (vertexLocation == -1 || instanceLocation == -1) {
                throw new IllegalStateException("compute shader uniforms were optimized out");
            }
            GL46C.glUniform1ui(vertexLocation, vertices);
            GL46C.glUniform1ui(instanceLocation, instances);

            cpuOutput = MemoryUtil.memAllocFloat(outputFloats);
            long cpuStart = System.nanoTime();
            for (int frame = 0; frame < frames; frame++) {
                for (int instance = 0; instance < instances; instance++) {
                    int matrixOffset = instance * 16;
                    for (int vertex = 0; vertex < vertices; vertex++) {
                        int vertexOffset = vertex * 4;
                        float x = vertexUpload.get(vertexOffset);
                        float y = vertexUpload.get(vertexOffset + 1);
                        float z = vertexUpload.get(vertexOffset + 2);
                        int outputOffset = (instance * vertices + vertex) * 4;
                        cpuOutput.put(outputOffset, matrixUpload.get(matrixOffset) * x
                                + matrixUpload.get(matrixOffset + 4) * y
                                + matrixUpload.get(matrixOffset + 8) * z
                                + matrixUpload.get(matrixOffset + 12));
                        cpuOutput.put(outputOffset + 1, matrixUpload.get(matrixOffset + 1) * x
                                + matrixUpload.get(matrixOffset + 5) * y
                                + matrixUpload.get(matrixOffset + 9) * z
                                + matrixUpload.get(matrixOffset + 13));
                        cpuOutput.put(outputOffset + 2, matrixUpload.get(matrixOffset + 2) * x
                                + matrixUpload.get(matrixOffset + 6) * y
                                + matrixUpload.get(matrixOffset + 10) * z
                                + matrixUpload.get(matrixOffset + 14));
                        cpuOutput.put(outputOffset + 3, matrixUpload.get(matrixOffset + 3) * x
                                + matrixUpload.get(matrixOffset + 7) * y
                                + matrixUpload.get(matrixOffset + 11) * z
                                + matrixUpload.get(matrixOffset + 15));
                    }
                }
            }
            long cpuNanos = System.nanoTime() - cpuStart;

            startQuery = GL46C.glGenQueries();
            endQuery = GL46C.glGenQueries();
            GL46C.glQueryCounter(startQuery, GL46C.GL_TIMESTAMP);
            for (int frame = 0; frame < frames; frame++) {
                GL46C.glDispatchCompute((int) groups, 1, 1);
            }
            GL46C.glQueryCounter(endQuery, GL46C.GL_TIMESTAMP);
            long endNanos = GL46C.glGetQueryObjectui64(endQuery, GL46C.GL_QUERY_RESULT);
            long startNanos = GL46C.glGetQueryObjectui64(startQuery, GL46C.GL_QUERY_RESULT);
            long gpuNanos = endNanos - startNanos;

            gpuOutput = MemoryUtil.memAllocFloat(outputFloats);
            GL46C.glMemoryBarrier(GL46C.GL_SHADER_STORAGE_BARRIER_BIT
                    | GL46C.GL_BUFFER_UPDATE_BARRIER_BIT);
            GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, outputBuffer);
            GL46C.glGetBufferSubData(GL46C.GL_SHADER_STORAGE_BUFFER, 0, gpuOutput);

            double maxError = 0.0;
            for (int i = 0; i < outputFloats; i++) {
                maxError = Math.max(maxError,
                        Math.abs((double) cpuOutput.get(i) - gpuOutput.get(i)));
            }

            double cpuMs = cpuNanos / 1.0e6 / frames;
            double gpuMs = gpuNanos / 1.0e6 / frames;
            double speedup = gpuMs == 0.0 ? 0.0 : cpuMs / gpuMs;
            String message = String.format(
                    "transforms=%d cpu=%.3fms/frame gpu=%.3fms/frame speedup=%.2fx maxError=%.9g",
                    transformCount, cpuMs, gpuMs, speedup, maxError);
            return new Result(maxError < 1.0e-3, message);
        } catch (Throwable t) {
            CrythstBoost.LOGGER.error("GPU transform probe failed", t);
            return new Result(false, t.toString());
        } finally {
            if (touchedGl) {
                try {
                    for (int i = 0; i < SSBO_BINDING_COUNT; i++) {
                        GL46C.glBindBufferBase(GL46C.GL_SHADER_STORAGE_BUFFER, i,
                                savedBaseBindings[i]);
                    }
                    GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, savedBufferBinding);
                    GL46C.glUseProgram(savedProgram);
                } catch (Throwable t) {
                    CrythstBoost.LOGGER.error("GPU transform probe could not restore GL state", t);
                }
                deleteProgramQuietly(program);
                deleteBufferQuietly(vertexBuffer);
                deleteBufferQuietly(transformBuffer);
                deleteBufferQuietly(outputBuffer);
                deleteQueryQuietly(startQuery);
                deleteQueryQuietly(endQuery);
            }
            freeQuietly(vertexUpload);
            freeQuietly(matrixUpload);
            freeQuietly(cpuOutput);
            freeQuietly(gpuOutput);
        }
    }

    private static int createProgram() {
        String source = readShader();
        int shader = GL46C.glCreateShader(GL46C.GL_COMPUTE_SHADER);
        if (shader == 0) {
            throw new IllegalStateException("could not create compute shader");
        }
        int program = 0;
        boolean linked = false;
        try {
            GL46C.glShaderSource(shader, source);
            GL46C.glCompileShader(shader);
            if (GL46C.glGetShaderi(shader, GL46C.GL_COMPILE_STATUS) == GL46C.GL_FALSE) {
                String log = GL46C.glGetShaderInfoLog(shader);
                throw new IllegalStateException("compute shader compile failed: " + log);
            }
            program = GL46C.glCreateProgram();
            if (program == 0) {
                throw new IllegalStateException("could not create compute program");
            }
            GL46C.glAttachShader(program, shader);
            GL46C.glLinkProgram(program);
            if (GL46C.glGetProgrami(program, GL46C.GL_LINK_STATUS) == GL46C.GL_FALSE) {
                String log = GL46C.glGetProgramInfoLog(program);
                throw new IllegalStateException("compute program link failed: " + log);
            }
            linked = true;
            return program;
        } finally {
            GL46C.glDeleteShader(shader);
            if (!linked && program != 0) {
                GL46C.glDeleteProgram(program);
            }
        }
    }

    private static String readShader() {
        try (InputStream input = ClientGpuTransformProbe.class.getResourceAsStream(
                "/assets/crythst_boost/shaders/ar_transform.comp")) {
            if (input == null) {
                throw new IllegalStateException("ar_transform.comp is missing");
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("could not read ar_transform.comp", e);
        }
    }

    private static void fillMatrix(FloatBuffer matrices, int offset, int instance) {
        for (int i = 0; i < 16; i++) {
            matrices.put(offset + i, 0.0f);
        }
        float scale = 0.75f + (instance % 17) * 0.015f;
        matrices.put(offset, scale);
        matrices.put(offset + 5, scale);
        matrices.put(offset + 10, scale);
        matrices.put(offset + 12, (instance % 257) * 0.25f);
        matrices.put(offset + 13, (instance % 113) * 0.5f);
        matrices.put(offset + 14, (instance % 61) * 0.75f);
        matrices.put(offset + 15, 1.0f);
    }

    private static void deleteProgramQuietly(int program) {
        if (program == 0) {
            return;
        }
        try {
            GL46C.glDeleteProgram(program);
        } catch (Throwable t) {
            CrythstBoost.LOGGER.error("GPU transform probe could not delete program {}", program, t);
        }
    }

    private static void deleteBufferQuietly(int buffer) {
        if (buffer == 0) {
            return;
        }
        try {
            GL46C.glDeleteBuffers(buffer);
        } catch (Throwable t) {
            CrythstBoost.LOGGER.error("GPU transform probe could not delete buffer {}", buffer, t);
        }
    }

    private static void deleteQueryQuietly(int query) {
        if (query == 0) {
            return;
        }
        try {
            GL46C.glDeleteQueries(query);
        } catch (Throwable t) {
            CrythstBoost.LOGGER.error("GPU transform probe could not delete query {}", query, t);
        }
    }

    private static void freeQuietly(FloatBuffer buffer) {
        if (buffer == null) {
            return;
        }
        try {
            MemoryUtil.memFree(buffer);
        } catch (Throwable t) {
            CrythstBoost.LOGGER.error("GPU transform probe could not free native buffer", t);
        }
    }
}
