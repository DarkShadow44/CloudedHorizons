// Inserted into Celeritas' terrain vertex shader (block_layer_opaque.vsh) before main() by PlantSway; main() then
// calls cloudedhorizons_sway right after _vert_init(). Uses Celeritas' _vert_color, _material_params and
// _material_alpha_cutoff. All names carry the cloudedhorizons_ prefix to avoid collisions.
//
// Swaying vertices are marked at meshing time (PlantSway.markQuad): vertex alpha 255 - 15 * weight, where weight is
// 0 at a plant's roots and 1 at its top (0.5 at the top of a double plant's lower half). Only cutout materials are
// considered, where vertex alpha is never blended; the alpha is restored to 1 here.
//
// Until the uniforms are set (PlantSway.applyUniforms) they are 0, and plants only sway gently.
//
// The sway does not follow the gust events: fast, narrow gusts made plants bend and snap back. Instead plants sway
// together in waves that roll downwind across the field, as hard as the steady wind is strong.

uniform vec2 cloudedhorizons_WindDir;      // unit direction the wind blows towards
uniform float cloudedhorizons_WindSpeed;   // blocks per second, 0..15
uniform vec2 cloudedhorizons_GustOffset;   // camera position in the wind's frame minus the gust front travel
uniform float cloudedhorizons_Time;        // seconds, wrapped hourly
const float CLOUDEDHORIZONS_TAU = 6.2831853;

// Displacement of the current vertex at camera-relative position rel, or zero if it is not a swaying plant vertex.
vec3 cloudedhorizons_sway(vec3 rel) {
    float code = floor(255.0 - _vert_color.a * 255.0 + 0.5);
    if (code < 1.0 || code > 15.0 || _material_alpha_cutoff(_material_params) <= 0.0) {
        return vec3(0.0);
    }
    _vert_color.a = 1.0;
    float weight = code / 15.0;
    float bend = weight * weight;

    vec2 dir = cloudedhorizons_WindDir;
    vec2 across = vec2(-dir.y, dir.x);
    if (dot(dir, dir) < 0.5) {
        dir = vec2(1.0, 0.0);
        across = vec2(0.0, 1.0);
    }
    // World-anchored coordinates in the wind's frame, drifting downwind with the broad gust fronts. Every wavelength
    // divides the 640 x 800 block gust tile, so the wrapped offset does not jump.
    float along = dot(rel.xz, dir) + cloudedhorizons_GustOffset.x;
    float side = dot(rel.xz, across) + cloudedhorizons_GustOffset.y;
    float strength = clamp(cloudedhorizons_WindSpeed / 15.0, 0.0, 1.0);

    // Waves 16 blocks long roll downwind with a 1.6 s period, gently curved across the wind, so neighbours sway
    // together band after band. Frequencies are constant: a wind-dependent frequency times the running time makes
    // the phase race whenever the wind changes (vibration). The wind only sets the sizes: the plants lean with it
    // and swing between almost upright and lean + swing, never far into the wind. Up to wind 0.4 the sway stays
    // super gentle (tip ~0.08 blocks); above it rises smoothly to ~0.75 blocks at full wind.
    float phase = CLOUDEDHORIZONS_TAU * (cloudedhorizons_Time / 1.6 - along / 16.0)
            + 0.8 * sin(side * (CLOUDEDHORIZONS_TAU / 40.0));
    float gentle = min(strength / 0.4, 1.0);
    float hard = smoothstep(0.4, 1.0, strength);
    float lean = 0.01 + 0.03 * gentle + 0.33 * hard;
    float swing = 0.01 + 0.03 * gentle + 0.34 * hard;
    float flutter = (0.004 + 0.022 * hard) * sin(cloudedhorizons_Time * 7.0
            + along * (CLOUDEDHORIZONS_TAU / 8.0) + side * (CLOUDEDHORIZONS_TAU / 20.0));
    vec2 offset = dir * (lean + swing * sin(phase) + flutter)
            + across * (0.25 * swing * sin(0.5 * phase + 1.3) + 0.6 * flutter);
    // Bending also lowers the top a little.
    return vec3(offset.x, -0.3 * length(offset), offset.y) * bend;
}
