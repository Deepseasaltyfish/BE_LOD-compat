#version 150
#moj_import <fog.glsl>

uniform sampler2D Sampler0;
uniform vec2 BandSquared;
uniform vec4 ColorModulator, FogColor;
uniform float FogStart, FogEnd;
uniform int FogShape;

in vec3 viewPosition;
in vec2 uv;
in vec4 tint, overlay;
out vec4 fragColor;

void main() {
    // A single parent VBO can span both boundaries. Never copy its far end into vanilla depth.
    float d2 = dot(viewPosition, viewPosition);
    bool replay = BandSquared.y > 0.0;
    if (replay && (d2 < BandSquared.x || d2 > BandSquared.y)) discard;
    vec4 texel = texture(Sampler0, uv);
    if (texel.a < 1.0 / 255.0) discard;
    vec4 color = texel * tint * ColorModulator;
    color.rgb = mix(overlay.rgb, color.rgb, overlay.a);
    // DH applies its own fog. Only the vanilla replay needs the vanilla distance fade.
    fragColor = replay ? linear_fog(color, fog_distance(viewPosition, FogShape), FogStart, FogEnd, FogColor) : color;
}
