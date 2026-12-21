#version 150
#moj_import <light.glsl>

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

uniform mat4 ModelViewMat, ProjMat;
uniform vec3 Light0_Direction, Light1_Direction;
uniform sampler2D Sampler1, Sampler2;

out vec3 viewPosition;
out vec2 uv;
out vec4 tint, overlay;

void main() {
    viewPosition = (ModelViewMat * vec4(Position, 1.0)).xyz;
    // Keep the same multiplication order as UMC for equal-depth fragments.
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    uv = UV0;
    // Match the projection-space normals and fixed lightmap coordinates of UMC block VBOs.
    vec3 normal = normalize(mat3(ProjMat) * Normal);
    tint = minecraft_mix_light(Light0_Direction, Light1_Direction, normal, Color)
            * texelFetch(Sampler2, UV2 / 16, 0);
    overlay = texelFetch(Sampler1, UV1, 0);
}
