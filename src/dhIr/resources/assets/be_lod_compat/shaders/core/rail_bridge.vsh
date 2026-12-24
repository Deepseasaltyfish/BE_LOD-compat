#version 150

in vec3 Position;
in vec4 Color;
in vec2 UV0;
in ivec2 UV1;
in ivec2 UV2;
in vec3 Normal;

uniform mat4 ModelViewMat, ProjMat;
uniform mat3 ModelToWorld;
uniform int RollingStock;
uniform sampler2D Sampler1, Sampler2;

out vec3 viewPosition;
out vec2 uv;
out vec4 tint, overlay;

void main() {
    viewPosition = (ModelViewMat * vec4(Position, 1.0)).xyz;
    // Keep the same multiplication order as UMC for equal-depth fragments.
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
    uv = UV0;
    // Rails are already oriented in the VBO. Cars rotate per draw and scale uniformly.
    vec3 n = ModelToWorld * Normal;
    if (RollingStock != 0) {
        // Blend the original axis brightnesses by squared world normal, independent of gauge.
        vec3 w = n * n;
        float total = w.x + w.y + w.z;
        float shade = total > 0.0 ? dot(w, vec3(0.6, n.y < 0.0 ? 0.5 : 1.0, 0.8)) / total : 1.0;
        tint = vec4(Color.rgb * shade, Color.a);
    } else {
        vec3 a = abs(n);
        float shade = a.y >= max(a.x, a.z) ? (n.y < 0.0 ? 0.5 : 1.0)
                                            : (a.z >= a.x ? 0.8 : 0.6);
        tint = vec4(Color.rgb * shade, Color.a);
    }
    tint *= texelFetch(Sampler2, UV2 / 16, 0);
    overlay = texelFetch(Sampler1, UV1, 0);
}
