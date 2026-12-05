/*
 * Headless EGL/OpenGL compute prototype for an Accelerated-Rendering-style
 * entity vertex transform: one small vertex stream, one matrix per instance,
 * and a compute shader that writes transformed vertices.
 *
 * This is an experiment, not part of the mod runtime.
 *
 * Build/run: ./run.sh [vertices] [instances]
 */
#define GL_GLEXT_PROTOTYPES
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GL/glcorearb.h>
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

#define GROUP_SIZE 128

typedef struct {
    float x, y, z, w;
} vec4;

static double now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (double) ts.tv_sec * 1000.0 + (double) ts.tv_nsec / 1.0e6;
}

static void die(const char *what) {
    fprintf(stderr, "fatal: %s\n", what);
    exit(1);
}

static char *read_file(const char *path) {
    FILE *file = fopen(path, "rb");
    if (!file) {
        die("could not open shader");
    }
    if (fseek(file, 0, SEEK_END) != 0) {
        die("could not seek shader");
    }
    long size = ftell(file);
    if (size < 0) {
        die("could not size shader");
    }
    rewind(file);
    char *text = malloc((size_t) size + 1);
    if (!text) {
        die("out of memory reading shader");
    }
    if (fread(text, 1, (size_t) size, file) != (size_t) size) {
        die("could not read shader");
    }
    text[size] = '\0';
    fclose(file);
    return text;
}

static GLuint compile_shader(GLenum type, const char *source) {
    GLuint shader = glCreateShader(type);
    glShaderSource(shader, 1, &source, NULL);
    glCompileShader(shader);
    GLint ok = 0;
    glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        GLint length = 0;
        glGetShaderiv(shader, GL_INFO_LOG_LENGTH, &length);
        char *log = calloc((size_t) length + 1, 1);
        glGetShaderInfoLog(shader, length, NULL, log);
        fprintf(stderr, "shader compile failed:\n%s\n", log);
        free(log);
        exit(1);
    }
    return shader;
}

static GLuint build_program(const char *path) {
    char *source = read_file(path);
    GLuint shader = compile_shader(GL_COMPUTE_SHADER, source);
    GLuint program = glCreateProgram();
    glAttachShader(program, shader);
    glLinkProgram(program);
    GLint ok = 0;
    glGetProgramiv(program, GL_LINK_STATUS, &ok);
    if (!ok) {
        GLint length = 0;
        glGetProgramiv(program, GL_INFO_LOG_LENGTH, &length);
        char *log = calloc((size_t) length + 1, 1);
        glGetProgramInfoLog(program, length, NULL, log);
        fprintf(stderr, "program link failed:\n%s\n", log);
        free(log);
        exit(1);
    }
    glDeleteShader(shader);
    free(source);
    return program;
}

static int create_context(EGLDisplay *display_out, EGLContext *context_out,
                          EGLSurface *surface_out) {
    EGLDisplay display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (display == EGL_NO_DISPLAY || !eglInitialize(display, NULL, NULL)) {
        return 0;
    }
    if (!eglBindAPI(EGL_OPENGL_API)) {
        return 0;
    }

    const EGLint config_attributes[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_BIT,
        EGL_SURFACE_TYPE, EGL_PBUFFER_BIT,
        EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_BLUE_SIZE, 8,
        EGL_ALPHA_SIZE, 8,
        EGL_NONE
    };
    EGLConfig config;
    EGLint config_count = 0;
    if (!eglChooseConfig(display, config_attributes, &config, 1, &config_count)
            || config_count == 0) {
        return 0;
    }

    const EGLint context_attributes[] = {
        EGL_CONTEXT_MAJOR_VERSION, 4,
        EGL_CONTEXT_MINOR_VERSION, 3,
        EGL_CONTEXT_OPENGL_PROFILE_MASK, EGL_CONTEXT_OPENGL_CORE_PROFILE_BIT,
        EGL_NONE
    };
    EGLContext context = eglCreateContext(display, config, EGL_NO_CONTEXT,
                                          context_attributes);
    if (context == EGL_NO_CONTEXT) {
        return 0;
    }

    const EGLint surface_attributes[] = {
        EGL_WIDTH, 1,
        EGL_HEIGHT, 1,
        EGL_NONE
    };
    EGLSurface surface = eglCreatePbufferSurface(display, config,
                                                 surface_attributes);
    if (surface == EGL_NO_SURFACE) {
        return 0;
    }
    if (!eglMakeCurrent(display, surface, surface, context)) {
        return 0;
    }

    *display_out = display;
    *context_out = context;
    *surface_out = surface;
    return 1;
}

static void transform_cpu(const float *matrix, const vec4 *in, vec4 *out) {
    out->x = matrix[0] * in->x + matrix[4] * in->y + matrix[8] * in->z + matrix[12] * in->w;
    out->y = matrix[1] * in->x + matrix[5] * in->y + matrix[9] * in->z + matrix[13] * in->w;
    out->z = matrix[2] * in->x + matrix[6] * in->y + matrix[10] * in->z + matrix[14] * in->w;
    out->w = matrix[3] * in->x + matrix[7] * in->y + matrix[11] * in->z + matrix[15] * in->w;
}

static void identity_translation_scale(float *m, int instance) {
    memset(m, 0, 16 * sizeof(float));
    float scale = 0.75f + (float) (instance % 17) * 0.015f;
    m[0] = scale;
    m[5] = scale;
    m[10] = scale;
    m[12] = (float) (instance % 257) * 0.25f;
    m[13] = (float) (instance % 113) * 0.5f;
    m[14] = (float) (instance % 61) * 0.75f;
    m[15] = 1.0f;
}

int main(int argc, char **argv) {
    unsigned vertices = argc > 1 ? (unsigned) strtoul(argv[1], NULL, 10) : 256;
    unsigned instances = argc > 2 ? (unsigned) strtoul(argv[2], NULL, 10) : 32768;
    unsigned frames = argc > 3 ? (unsigned) strtoul(argv[3], NULL, 10) : 5;
    if (vertices == 0 || instances == 0 || frames == 0) {
        die("vertices, instances and frames must be positive");
    }

    EGLDisplay display;
    EGLContext context;
    EGLSurface surface;
    if (!create_context(&display, &context, &surface)) {
        die("could not create headless EGL/OpenGL 4.3 context");
    }
    printf("GL: %s\n", (const char *) glGetString(GL_VERSION));
    printf("GPU: %s\n", (const char *) glGetString(GL_RENDERER));
    printf("vertices=%u instances=%u transforms=%llu frames=%u\n",
           vertices, instances, (unsigned long long) vertices * instances, frames);

    const char *shader_path = argc > 4 ? argv[4] : "tools/ar-compute/transform.comp";
    GLuint program = build_program(shader_path);
    GLuint vertex_buffer, transform_buffer, output_buffer;
    glGenBuffers(1, &vertex_buffer);
    glGenBuffers(1, &transform_buffer);
    glGenBuffers(1, &output_buffer);

    vec4 *verts = malloc((size_t) vertices * sizeof(vec4));
    float *matrices = malloc((size_t) instances * 16 * sizeof(float));
    vec4 *cpu_out = malloc((size_t) vertices * instances * sizeof(vec4));
    vec4 *gpu_out = malloc((size_t) vertices * instances * sizeof(vec4));
    if (!verts || !matrices || !cpu_out || !gpu_out) {
        die("out of memory");
    }
    for (unsigned i = 0; i < vertices; i++) {
        verts[i].x = (float) (i % 7) * 0.125f;
        verts[i].y = (float) ((i / 7) % 5) * 0.25f;
        verts[i].z = (float) ((i / 35) % 3) * 0.5f;
        verts[i].w = 1.0f;
    }
    for (unsigned i = 0; i < instances; i++) {
        identity_translation_scale(matrices + (size_t) i * 16, (int) i);
    }

    glBindBuffer(GL_SHADER_STORAGE_BUFFER, vertex_buffer);
    glBufferData(GL_SHADER_STORAGE_BUFFER,
                 (GLsizeiptr) vertices * sizeof(vec4), verts, GL_STATIC_DRAW);
    glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 0, vertex_buffer);

    glBindBuffer(GL_SHADER_STORAGE_BUFFER, transform_buffer);
    glBufferData(GL_SHADER_STORAGE_BUFFER,
                 (GLsizeiptr) instances * 16 * sizeof(float), matrices,
                 GL_STATIC_DRAW);
    glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, transform_buffer);

    glBindBuffer(GL_SHADER_STORAGE_BUFFER, output_buffer);
    glBufferData(GL_SHADER_STORAGE_BUFFER,
                 (GLsizeiptr) vertices * instances * sizeof(vec4), NULL,
                 GL_DYNAMIC_DRAW);
    glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, output_buffer);

    glUseProgram(program);
    glUniform1ui(glGetUniformLocation(program, "vertexCount"), vertices);
    glUniform1ui(glGetUniformLocation(program, "instanceCount"), instances);

    unsigned groups = (vertices * instances + GROUP_SIZE - 1) / GROUP_SIZE;

    double cpu_start = now_ms();
    for (unsigned frame = 0; frame < frames; frame++) {
        for (unsigned instance = 0; instance < instances; instance++) {
            const float *matrix = matrices + (size_t) instance * 16;
            for (unsigned vertex = 0; vertex < vertices; vertex++) {
                transform_cpu(matrix, &verts[vertex],
                              &cpu_out[(size_t) instance * vertices + vertex]);
            }
        }
    }
    double cpu_ms = now_ms() - cpu_start;

    GLuint query;
    glGenQueries(1, &query);
    glBeginQuery(GL_TIME_ELAPSED, query);
    for (unsigned frame = 0; frame < frames; frame++) {
        glDispatchCompute(groups, 1, 1);
        glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT);
    }
    glEndQuery(GL_TIME_ELAPSED);
    glFinish();
    GLuint64 gpu_ns = 0;
    glGetQueryObjectui64v(query, GL_QUERY_RESULT, &gpu_ns);
    double gpu_ms = (double) gpu_ns / 1.0e6;
    glDeleteQueries(1, &query);

    glBindBuffer(GL_SHADER_STORAGE_BUFFER, output_buffer);
    glMemoryBarrier(GL_BUFFER_UPDATE_BARRIER_BIT);
    glGetBufferSubData(GL_SHADER_STORAGE_BUFFER, 0,
                       (GLsizeiptr) vertices * instances * sizeof(vec4),
                       gpu_out);

    double max_error = 0.0;
    for (size_t i = 0; i < (size_t) vertices * instances; i++) {
        double dx = fabs((double) cpu_out[i].x - gpu_out[i].x);
        double dy = fabs((double) cpu_out[i].y - gpu_out[i].y);
        double dz = fabs((double) cpu_out[i].z - gpu_out[i].z);
        double dw = fabs((double) cpu_out[i].w - gpu_out[i].w);
        double error = dx > dy ? dx : dy;
        error = error > dz ? error : dz;
        error = error > dw ? error : dw;
        if (error > max_error) {
            max_error = error;
        }
    }

    printf("cpu: %.3f ms (%.3f ms/frame)\n", cpu_ms, cpu_ms / frames);
    printf("gpu: %.3f ms (%.3f ms/frame)\n", gpu_ms, gpu_ms / frames);
    printf("speedup: %.2fx\n", cpu_ms / gpu_ms);
    printf("max_error: %.9g\n", max_error);

    int ok = max_error < 1.0e-3;
    printf("RESULT: %s\n", ok ? "PASS" : "FAIL");

    glDeleteBuffers(1, &vertex_buffer);
    glDeleteBuffers(1, &transform_buffer);
    glDeleteBuffers(1, &output_buffer);
    glDeleteProgram(program);
    free(verts);
    free(matrices);
    free(cpu_out);
    free(gpu_out);

    eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    eglDestroySurface(display, surface);
    eglDestroyContext(display, context);
    eglTerminate(display);
    return ok ? 0 : 1;
}
