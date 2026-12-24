#version 460 core
// UMC sets up the NEW_ENTITY attributes on its own VAO before each submission.
layout(location = 0) in vec3 position;
layout(location = 1) in vec4 color;
layout(location = 2) in vec2 uv;
layout(location = 4) in ivec2 light;
layout(location = 5) in vec3 normal;

layout(location = 0) uniform mat4 viewProjection;
layout(location = 4) uniform mat4 model;
#ifndef PATCHED_SHADER
layout(location = 8) uniform bool rollingStock;
#endif

// Match the section renderer's distant.frag, including the shader pack's face numbering.
layout(location = 0) out vec2 fUv;
layout(location = 1) out vec2 fLightUv;
layout(location = 2) out float fShade;
layout(location = 3) flat out uint fFace;
layout(location = 4) out vec4 fColor;
layout(location = 5) flat out uint fCustomId;

vec2 irTaaShift();

void main() {
    gl_Position = viewProjection * (model * vec4(position, 1.0));
    gl_Position.xy += irTaaShift() * gl_Position.w;
    fUv = uv;
    fLightUv = (vec2(light) + 8.0) / 256.0;
    fColor = color;
    fCustomId = 0u;
    // Rolling stock has a per-car orientation. Report the dominant world axis, not
    // model space or camera space, to the pack's terrain lighting function.
    vec3 n = mat3(model) * normal;
    vec3 a = abs(n);
    if (a.y >= max(a.x, a.z)) fFace = n.y < 0.0 ? 0u : 1u;
    else if (a.z >= a.x) fFace = n.z < 0.0 ? 2u : 3u;
    else fFace = n.x < 0.0 ? 4u : 5u;
#ifndef PATCHED_SHADER
    // Keep the discrete face only for Voxy metadata, not for vehicle brightness.
    if (rollingStock) {
        // Blend the original axis brightnesses by squared world normal, independent of gauge.
        vec3 w = n * n;
        float total = w.x + w.y + w.z;
        fShade = total > 0.0 ? dot(w, vec3(0.6, n.y < 0.0 ? 0.5 : 1.0, 0.8)) / total : 1.0;
        return;
    }
#endif
    fShade = fFace == 0u ? 0.5 : fFace == 1u ? 1.0 : fFace < 4u ? 0.8 : 0.6;
}
