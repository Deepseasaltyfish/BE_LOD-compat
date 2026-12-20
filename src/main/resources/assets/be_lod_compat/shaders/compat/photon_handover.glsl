#if defined DISTANT_HORIZONS && defined PROGRAM_GBUFFERS_TERRAIN
    // BE_LOD: use Photon's own fade window and the same per-pixel noise as dh_terrain.
#if defined DH_OVERDRAW_DISTANCE && defined DH_OVERDRAW_FADE_LENGTH
    float beEnd = max(0.0, far - DH_OVERDRAW_DISTANCE);
    float beStart = max(0.0, beEnd - DH_OVERDRAW_FADE_LENGTH);
#else
    // Older Photon draws DH starting at 80% of the vanilla distance.
    float beStart = 0.8 * far;
    float beEnd = min(far, beStart + 16.0);
#endif
    float beDistance = length(scene_pos);
    // IR models can already be in DH depth before the terrain starts fading in.
    if (beDistance >= 0.5 * beStart && textureSize(dhDepthTex, 0) == ivec2(view_res)) {
        float beDepth = texelFetch(dhDepthTex, ivec2(gl_FragCoord.xy), 0).r;
        if (beDepth > 0.0 && beDepth < 1.0) {
            // Compare positive view-space distances, not incompatible depth values.
            float beZ = screen_to_view_space_depth(dhProjectionInverse, beDepth);
            float beDelta = beZ - 1.0 / gl_FragCoord.w;
            float beFade = beEnd > beStart ? smoothstep(beStart, beEnd, beDistance)
                                           : step(beEnd, beDistance);
            // A closer rail/train wins even before the fade. Cross-fade matching
            // surfaces only: a background LOD is not a replacement for a nearby wall.
            const float beTolerance = 1.0 / 64.0;
            if (beZ > 0.0 && (beDelta < -beTolerance ||
                (beDelta <= beTolerance && beFade > 0.0 && dither <= beFade))) {
                discard;
            }
        }
    }
#endif
