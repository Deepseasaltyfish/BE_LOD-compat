package com.deepseasaltyfish.BeLodCompat.shader;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.UTF_8;

/** Source-only Iris compatibility. No pack writes, Iris class references or per-frame work. */
public final class ShaderPackPatches {
    private ShaderPackPatches() {}

    public static String apply(Path path, String source, boolean models, boolean transition) {
        // v1.0a has a single file containing both stages, so apply both edits in sequence.
        if (models && (path.endsWith("dh_terrain.fsh") || path.endsWith("terrain.glsl")
                || path.endsWith("DH_Terrain_FS.glsl") || path.endsWith("DH_solid.fsh"))) {
            source = terrainTexture(path, source);
        }
        if (models && path.endsWith("dimensions/DH_solid.vsh")
                && source.contains("vec4 vPos = gl_Vertex;") && source.contains("vec4 viewPos = gl_ModelViewMatrix * vPos;")) {
            return removeSnap(source, "vPos.xyz = floor(vPos.xyz + cameraOffset + 0.5) - cameraOffset;");
        }
        if (models && (path.endsWith("program/dh_terrain.vsh") || path.endsWith("program/dh_water.vsh")
                || path.endsWith("program/gbuffer/distant_horizons/terrain.glsl")
                || path.endsWith("program/gbuffer/distant_horizons/water.glsl"))
                && source.contains("Photon Shader by SixthSurge") && source.contains("vec3 pos = gl_Vertex.xyz;")
                && source.contains("pos = transform(gl_ModelViewMatrix, pos);")) {
            return removeSnap(source, "pos = floor(pos + camera_offset + 0.5) - camera_offset;");
        }
        if (transition && (path.endsWith("program/gbuffers_all_solid.fsh") || path.endsWith("program/gbuffer/solid.glsl"))) {
            return handover(source);
        }
        return source;
    }

    // IrisAdditions 1.6.2 only selects the OFFSET vertex format when both irisOffsetData
    // AND dhBlockAtlas survive program linking. Use the atlas in the actual albedo path,
    // not a dummy read that the driver can optimize out. Leave native support untouched.
    private static String terrainTexture(Path path, String source) {
        if (source.contains("dh_sampleTexture") || source.contains("dhBlockAtlas")) return source;
        if ((path.endsWith("program/dh_terrain.fsh") || path.endsWith("program/gbuffer/distant_horizons/terrain.glsl"))
                && source.contains("Photon Shader by SixthSurge") && source.contains("vec3 adjusted_color = color;")
                && source.contains("pack_unorm_2x8(adjusted_color.rg)")) {
            return sampleBefore(source, "gbuffer_data_0.x", "adjusted_color");
        }
        if (path.endsWith("Lib/Programs/Gbuffers/DH_Terrain_FS.glsl") && source.contains("DH_noise(albedo,")
                && source.contains("= vec4(albedo, 1.0);") && (source.contains("vec3 albedo = v_color;")
                || source.contains("vec3 albedo = color;"))) {
            // Keep iteration's wetness, lighting, normal packing and debug overrides downstream.
            return sampleBefore(source, "#ifdef DH_TEXTURE_NOISE", "albedo");
        }
        if (path.endsWith("dimensions/DH_solid.fsh") && source.contains("vec4 Albedo = vec4(gcolor.rgb, 1.0);")
                && source.contains("encodeVec2(Albedo.x,")) {
            return sampleBefore(source, "#ifdef AEROCHROME_MODE", "Albedo.rgb");
        }
        return source;
    }

    private static String sampleBefore(String source, String anchor, String rgb) {
        int at = source.indexOf(anchor);
        if (at < 0 || at != source.lastIndexOf(anchor)) return source;
        int line = source.lastIndexOf('\n', at) + 1;
        if (!source.substring(line, at).isBlank()) return source;
        // DH's atlas contains color ratios; retain the block tint and untextured fallback.
        String sample = """
                #ifdef DISTANT_HORIZONS_TEXTURES
                    if (dh_hasTexture()) {
                        vec4 beLodTile = dh_sampleTexture();
                        %1$s = mix(%1$s, clamp(%1$s * beLodTile.rgb * 2.0, 0.0, 1.0), beLodTile.a);
                    }
                #endif
                """.formatted(rgb);
        return source.substring(0, line) + sample + source.substring(line);
    }

    private static String removeSnap(String source, String snap) {
        int at = source.indexOf(snap);
        if (at < 0 || at != source.lastIndexOf(snap)) return source;
        // Only remove a standalone vertex statement, never texture or noise quantization.
        int lineStart = source.lastIndexOf('\n', at) + 1;
        if (!source.substring(lineStart, at).isBlank()) return source;
        return source.replace(snap, "/* BE_LOD: preserve DH model offsets */");
    }

    private static final Pattern COMMENTS = Pattern.compile("//[^\\r\\n]*|/\\*(?s:.*?)\\*/");
    private static final Pattern MAIN = Pattern.compile("(?m)^\\h*void\\s+main\\s*\\(\\s*\\)\\s*\\{");
    private static final Pattern WHITE_WORLD = Pattern.compile("(?m)^\\h*#\\h*ifdef\\h+WHITE_WORLD\\h*$");

    private static String handover(String source) {
        // Match the fragment interface, not the pack name or a byte-for-byte release.
        // Blank comments without shifting offsets; write only to the original source.
        if (!source.contains("Photon Shader by SixthSurge")) return source;
        String code = COMMENTS.matcher(source).replaceAll(m -> " ".repeat(m.end() - m.start()));
        var white = WHITE_WORLD.matcher(code);
        if (!white.find()) return source;
        int insert = white.start();
        if (white.find() || code.contains("dhDepthTex") || code.contains("beDistance")) return source;

        // v1.0a keeps vertex and fragment programs in one include. Select the main
        // following the fragment input, not the vertex main near the top of the file.
        var main = MAIN.matcher(code);
        int fragment = -1, previous = 0;
        while (main.find() && main.start() < insert) {
            if (fragment >= 0) previous = fragment;
            fragment = main.start();
        }
        if (fragment < 0) return source;
        String declarations = code.substring(previous, fragment).replaceAll("\\s+", " ");
        String body = code.substring(fragment, insert).replaceAll("\\s+", "");
        if (!declarations.contains("in vec3 scene_pos;") || !declarations.contains("uniform float far;")
                || !declarations.contains("uniform vec2 view_res;") || !declarations.contains("uniform int frameCounter;")
                || !declarations.contains("/include/utility/space_conversion.glsl")
                || !body.contains("floatdither=interleaved_gradient_noise(gl_FragCoord.xy,frameCounter);")
                || !code.contains("PROGRAM_GBUFFERS_TERRAIN")) return source;

        // Modern Photon includes lod_mod_support via space_conversion. Old versions
        // have dhProjectionInverse but no sampler. Let the pack's preprocessor decide.
        String sampler = """
                #if defined DISTANT_HORIZONS && defined PROGRAM_GBUFFERS_TERRAIN && !defined INCLUDE_MISC_LOD_MOD_SUPPORT
                uniform sampler2D dhDepthTex;
                #endif
                """;
        try (var in = ShaderPackPatches.class.getResourceAsStream("/assets/be_lod_compat/shaders/compat/photon_handover.glsl")) {
            if (in == null) throw new IllegalStateException("Missing Photon handover resource");
            return source.substring(0, fragment) + sampler + source.substring(fragment, insert)
                    + new String(in.readAllBytes(), UTF_8) + "\n" + source.substring(insert);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
