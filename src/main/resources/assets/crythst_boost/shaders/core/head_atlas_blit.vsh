#version 330
#extension GL_ARB_separate_shader_objects : require

layout(push_constant) uniform BlitInfo {
    vec4 DestRect;
    vec4 SrcRect;
};

layout(location = 0) out vec2 texCoord;

void main() {
    vec2 corner;
    switch (gl_VertexIndex) {
        case 0: corner = vec2(0.0, 0.0); break;
        case 1: corner = vec2(1.0, 0.0); break;
        case 2: corner = vec2(0.0, 1.0); break;
        case 3: corner = vec2(1.0, 0.0); break;
        case 4: corner = vec2(1.0, 1.0); break;
        default: corner = vec2(0.0, 1.0); break;
    }

    texCoord = SrcRect.xy + corner * SrcRect.zw;
    vec2 atlasUv = DestRect.xy + corner * DestRect.zw;
    vec2 ndc = atlasUv * 2.0 - 1.0;
#ifdef RENDERPEARL_DEPTH_IS_ZERO_TO_ONE
    float z = 0.0;
#else
    float z = -1.0;
#endif
    gl_Position = vec4(ndc, z, 1.0);
}
