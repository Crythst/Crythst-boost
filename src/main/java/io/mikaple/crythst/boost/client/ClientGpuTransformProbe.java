package io.mikaple.crythst.boost.client;

import com.mojang.renderpearl.backend.opengl.GlStateManager;
import io.mikaple.crythst.boost.CrythstBoost;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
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
 */
public final class ClientGpuTransformProbe {
    public record Result(boolean passed, String message) {
    }

    private static final int GROUP_SIZE = 128;

    private ClientGpuTransformProbe() {
    }

    public static Result run(int vertices, int instances, int frames) {
        if (vertices <= 0 || instances <= 0 || frames <= 0) {
            return new Result(false, "vertices, instances and frames must be positive");
        }
        if (!GL.getCapabilities().OpenGL43) {
            return new Result(false, "OpenGL 4.3 compute shaders are unavailable");
        }

        int program = 0;
        int vertexBuffer = 0;
        int transformBuffer = 0;
        int outputBuffer = 0;
        int query = 0;
        try {
            program = createProgram();
            vertexBuffer = GL46C.glGenBuffers();
            transformBuffer = GL46C.glGenBuffers();
            outputBuffer = GL46C.glGenBuffers();

            float[] vertexData = new float[vertices * 4];
            for (int i = 0; i < vertices; i++) {
                int offset = i * 4;
                vertexData[offset] = (i % 7) * 0.125f;
                vertexData[offset + 1] = ((i / 7) % 5) * 0.25f;
                vertexData[offset + 2] = ((i / 35) % 3) * 0.5f;
                vertexData[offset + 3] = 1.0f;
            }
            float[] matrices = new float[instances * 16];
            for (int i = 0; i < instances; i++) {
                fillMatrix(matrices, i * 16, i);
            }

            FloatBuffer vertexUpload = directFloat(vertexData);
            FloatBuffer matrixUpload = directFloat(matrices);
            int outputBytes = vertices * instances * 4 * 4;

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
            GL46C.glUniform1ui(GL46C.glGetUniformLocation(program, "vertexCount"), vertices);
            GL46C.glUniform1ui(GL46C.glGetUniformLocation(program, "instanceCount"), instances);

            long total = (long) vertices * instances;
            int groups = (int) ((total + GROUP_SIZE - 1) / GROUP_SIZE);

            FloatBuffer cpuOutput = MemoryUtil.memAllocFloat((int) total * 4);
            long cpuStart = System.nanoTime();
            for (int frame = 0; frame < frames; frame++) {
                for (int instance = 0; instance < instances; instance++) {
                    int matrixOffset = instance * 16;
                    for (int vertex = 0; vertex < vertices; vertex++) {
                        int vertexOffset = vertex * 4;
                        float x = vertexData[vertexOffset];
                        float y = vertexData[vertexOffset + 1];
                        float z = vertexData[vertexOffset + 2];
                        int outputOffset = (instance * vertices + vertex) * 4;
                        cpuOutput.put(outputOffset, matrices[matrixOffset] * x
                                + matrices[matrixOffset + 4] * y
                                + matrices[matrixOffset + 8] * z
                                + matrices[matrixOffset + 12]);
                        cpuOutput.put(outputOffset + 1, matrices[matrixOffset + 1] * x
                                + matrices[matrixOffset + 5] * y
                                + matrices[matrixOffset + 9] * z
                                + matrices[matrixOffset + 13]);
                        cpuOutput.put(outputOffset + 2, matrices[matrixOffset + 2] * x
                                + matrices[matrixOffset + 6] * y
                                + matrices[matrixOffset + 10] * z
                                + matrices[matrixOffset + 14]);
                        cpuOutput.put(outputOffset + 3, matrices[matrixOffset + 3] * x
                                + matrices[matrixOffset + 7] * y
                                + matrices[matrixOffset + 11] * z
                                + matrices[matrixOffset + 15]);
                    }
                }
            }
            long cpuNanos = System.nanoTime() - cpuStart;

            query = GL46C.glGenQueries();
            GL46C.glBeginQuery(GL46C.GL_TIME_ELAPSED, query);
            for (int frame = 0; frame < frames; frame++) {
                GL46C.glDispatchCompute(groups, 1, 1);
                GL46C.glMemoryBarrier(GL46C.GL_SHADER_STORAGE_BARRIER_BIT);
            }
            GL46C.glEndQuery(GL46C.GL_TIME_ELAPSED);
            GL46C.glFinish();
            long gpuNanos = GL46C.glGetQueryObjectui64(query, GL46C.GL_QUERY_RESULT);

            FloatBuffer gpuOutput = MemoryUtil.memAllocFloat((int) total * 4);
            GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, outputBuffer);
            GL46C.glMemoryBarrier(GL46C.GL_BUFFER_UPDATE_BARRIER_BIT);
            GL46C.glGetBufferSubData(GL46C.GL_SHADER_STORAGE_BUFFER, 0, gpuOutput);

            double maxError = 0.0;
            for (int i = 0; i < total * 4; i++) {
                maxError = Math.max(maxError,
                        Math.abs((double) cpuOutput.get(i) - gpuOutput.get(i)));
            }
            MemoryUtil.memFree(cpuOutput);
            MemoryUtil.memFree(gpuOutput);

            double cpuMs = cpuNanos / 1.0e6 / frames;
            double gpuMs = gpuNanos / 1.0e6 / frames;
            double speedup = gpuMs == 0.0 ? 0.0 : cpuMs / gpuMs;
            String message = String.format(
                    "transforms=%d cpu=%.3fms/frame gpu=%.3fms/frame speedup=%.2fx maxError=%.9g",
                    total, cpuMs, gpuMs, speedup, maxError);
            return new Result(maxError < 1.0e-3, message);
        } catch (Throwable t) {
            CrythstBoost.LOGGER.error("GPU transform probe failed", t);
            return new Result(false, t.toString());
        } finally {
            GL46C.glBindBufferBase(GL46C.GL_SHADER_STORAGE_BUFFER, 0, 0);
            GL46C.glBindBufferBase(GL46C.GL_SHADER_STORAGE_BUFFER, 1, 0);
            GL46C.glBindBufferBase(GL46C.GL_SHADER_STORAGE_BUFFER, 2, 0);
            GL46C.glBindBuffer(GL46C.GL_SHADER_STORAGE_BUFFER, 0);
            GL46C.glUseProgram(0);
            GlStateManager._glUseProgram(0);
            if (query != 0) {
                GL46C.glDeleteQueries(query);
            }
            if (vertexBuffer != 0) {
                GL46C.glDeleteBuffers(vertexBuffer);
            }
            if (transformBuffer != 0) {
                GL46C.glDeleteBuffers(transformBuffer);
            }
            if (outputBuffer != 0) {
                GL46C.glDeleteBuffers(outputBuffer);
            }
            if (program != 0) {
                GL46C.glDeleteProgram(program);
            }
        }
    }

    private static int createProgram() {
        String source = readShader();
        int shader = GL46C.glCreateShader(GL46C.GL_COMPUTE_SHADER);
        GL46C.glShaderSource(shader, source);
        GL46C.glCompileShader(shader);
        if (GL46C.glGetShaderi(shader, GL46C.GL_COMPILE_STATUS) == GL46C.GL_FALSE) {
            String log = GL46C.glGetShaderInfoLog(shader);
            GL46C.glDeleteShader(shader);
            throw new IllegalStateException("compute shader compile failed: " + log);
        }
        int program = GL46C.glCreateProgram();
        GL46C.glAttachShader(program, shader);
        GL46C.glLinkProgram(program);
        GL46C.glDeleteShader(shader);
        if (GL46C.glGetProgrami(program, GL46C.GL_LINK_STATUS) == GL46C.GL_FALSE) {
            String log = GL46C.glGetProgramInfoLog(program);
            GL46C.glDeleteProgram(program);
            throw new IllegalStateException("compute program link failed: " + log);
        }
        return program;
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

    private static FloatBuffer directFloat(float[] values) {
        ByteBuffer bytes = ByteBuffer.allocateDirect(values.length * Float.BYTES)
                .order(ByteOrder.nativeOrder());
        FloatBuffer buffer = bytes.asFloatBuffer();
        buffer.put(values).flip();
        return buffer;
    }

    private static void fillMatrix(float[] matrices, int offset, int instance) {
        java.util.Arrays.fill(matrices, offset, offset + 16, 0.0f);
        float scale = 0.75f + (instance % 17) * 0.015f;
        matrices[offset] = scale;
        matrices[offset + 5] = scale;
        matrices[offset + 10] = scale;
        matrices[offset + 12] = (instance % 257) * 0.25f;
        matrices[offset + 13] = (instance % 113) * 0.5f;
        matrices[offset + 14] = (instance % 61) * 0.75f;
        matrices[offset + 15] = 1.0f;
    }
}
