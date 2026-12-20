package com.deepseasaltyfish.BeLodCompat.shader;

import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;

/** Optional argument: directory of local shader pack zips. Nothing is extracted or written. */
public final class ShaderPatchSmoke {
    public static void main(String[] args) throws IOException {
        Path vertex = Path.of("shaders/program/dh_terrain.vsh");
        String snap = "pos = floor(pos + camera_offset + 0.5) - camera_offset;";
        String sample = "// Photon Shader by SixthSurge\nvec3 pos = gl_Vertex.xyz;\n" + snap
                + "\npos = transform(gl_ModelViewMatrix, pos);\n";
        check(exercise(vertex, sample).contains("preserve DH model offsets"), vertex);
        check(exercise(vertex, sample + snap).equals(sample + snap), vertex);
        check(exercise(Path.of("program/other.vsh"), sample).equals(sample), vertex);
        check(exercise(Path.of("program/gbuffers_all_solid.fsh"), "#ifdef WHITE_WORLD").equals("#ifdef WHITE_WORLD"), vertex);
        Path solid = Path.of("program/gbuffers_all_solid.fsh");
        String fragment = """
                // Photon Shader by SixthSurge
                #define PROGRAM_GBUFFERS_TERRAIN
                in vec3 scene_pos;
                uniform float far;
                uniform vec2 view_res;
                uniform int frameCounter;
                #include "/include/utility/space_conversion.glsl"
                void main () {
                    float dither = interleaved_gradient_noise(gl_FragCoord.xy, frameCounter);
                #ifdef WHITE_WORLD
                #endif
                }
                """;
        check(exercise(solid, fragment).contains("float beDistance"), solid);
        for (String invalid : new String[]{fragment.replace("uniform float far;", "// uniform float far;"),
                fragment.replace("float dither", "float noise"), fragment.replace("scene_pos", "pos"),
                fragment + "#ifdef WHITE_WORLD\n#endif\n", fragment + "uniform sampler2D dhDepthTex;"}) {
            check(exercise(solid, invalid) == invalid, solid);
        }
        Path iteration = Path.of("shaders/Lib/Programs/Gbuffers/DH_Terrain_FS.glsl");
        String color = "vec3 albedo = v_color;\n#ifdef DH_TEXTURE_NOISE\nDH_noise(albedo, p);\n#endif\n"
                + "framebuffer_albedo = vec4(albedo, 1.0);\n";
        String textured = exercise(iteration, color);
        check(textured.contains("#ifdef DISTANT_HORIZONS_TEXTURES") && textured.contains("dh_sampleTexture()")
                && textured.indexOf("dh_sampleTexture()") < textured.indexOf("DH_noise("), iteration);
        check(exercise(iteration, color + "// dh_sampleTexture()").equals(color + "// dh_sampleTexture()"), iteration);
        Path combined = Path.of("shaders/program/gbuffer/distant_horizons/terrain.glsl");
        String both = exercise(combined, sample + "vec3 adjusted_color = color;\n"
                + "gbuffer_data_0.x = pack_unorm_2x8(adjusted_color.rg);\n");
        check(!both.contains(snap) && both.contains("dh_sampleTexture()"), combined);
        try (var shader = ShaderPackPatches.class.getResourceAsStream("/assets/be_lod_compat/shaders/compat/photon_handover.glsl")) {
            check(shader != null && shader.read() >= 0, "handover resource");
        }
        for (String directory : args) {
            try (var packs = Files.newDirectoryStream(Path.of(directory), "*.zip")) {
                for (var pack : packs) scan(pack);
            }
        }
        System.out.println("Shader patch smoke passed: independent switches, unknown sources, CRLF, idempotence");
    }

    private static void scan(Path zip) throws IOException {
        try (var fs = FileSystems.newFileSystem(zip); var paths = Files.walk(fs.getPath("/"))) {
            for (Path file : paths.filter(p -> p.toString().matches(".*/shaders/(program|dimensions|Lib/Programs/Gbuffers)/.*\\.(vsh|fsh|glsl)")).toList()) {
                String source = Files.readString(file);
                if (exercise(file, source) != source) System.out.println(zip.getFileName() + " -> " + file);
            }
        }
    }

    private static String exercise(Path file, String source) {
        check(ShaderPackPatches.apply(file, source, false, false) == source, file);
        String models = ShaderPackPatches.apply(file, source, true, false);
        String fade = ShaderPackPatches.apply(file, source, false, true);
        String both = ShaderPackPatches.apply(file, source, true, true);
        check(models == source || fade == source, file);
        check(both.equals(models == source ? fade : models), file);
        check(ShaderPackPatches.apply(file, both, true, true) == both, file);
        if (both != source) {
            String crlf = source.replace("\r\n", "\n").replace("\n", "\r\n");
            check(ShaderPackPatches.apply(file, crlf, true, true).replace("\r\n", "\n").equals(both.replace("\r\n", "\n")), file);
            if (fade != source) {
                check(fade.contains("float beDistance"), file);
                String fork = "// new build\n/*\n#ifdef WHITE_WORLD\n*/\n" + source.replace("#ifdef WHITE_WORLD", "  #ifdef   WHITE_WORLD");
                check(ShaderPackPatches.apply(file, fork, false, true).contains("float beDistance"), file);
                String missing = source.replace("view_res", "renamed_input");
                check(ShaderPackPatches.apply(file, missing, false, true) == missing, file);
            }
        }
        return both;
    }

    private static void check(boolean condition, Object message) {
        if (!condition) throw new AssertionError(message);
    }
}
