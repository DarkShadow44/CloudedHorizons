// Inserted into Celeritas' terrain vertex shader (block_layer_opaque.vsh) before main() by PlantSway; main() then
// calls cloudedhorizons_sway right after _vert_init(). Uses Celeritas' _vert_color, _material_params and
// _material_alpha_cutoff. All names carry the cloudedhorizons_ prefix to avoid collisions.
//
// Swaying vertices are marked at meshing time (PlantSway.markQuad): vertex alpha 255 - 15 * weight, where weight is
// 0 at a plant's roots and 1 at its top (0.5 at the top of a double plant's lower half). Only cutout materials are
// considered, where vertex alpha is never blended; the alpha is restored to 1 here.
//
// Until the uniforms are set (PlantSway.applyUniforms) they are 0, and plants only sway gently (no gusts).

uniform vec2 cloudedhorizons_WindDir;      // unit direction the wind blows towards
uniform float cloudedhorizons_WindSpeed;   // blocks per second
uniform vec2 cloudedhorizons_GustOffset;   // camera position in the wind's frame minus the gust front travel
uniform float cloudedhorizons_Time;        // seconds, wrapped hourly

// The gust events (Gusts.java), as in rain.vsh: A = (centre x, bottom y, centre z, envelope), B = (direction x, z,
// half depth, half width), C = (height, speed, extinction, 0), camera-relative.
const int CLOUDEDHORIZONS_MAX_GUSTS = 24;
uniform vec4 cloudedhorizons_GustA[CLOUDEDHORIZONS_MAX_GUSTS];
uniform vec4 cloudedhorizons_GustB[CLOUDEDHORIZONS_MAX_GUSTS];
uniform vec4 cloudedhorizons_GustC[CLOUDEDHORIZONS_MAX_GUSTS];
uniform int cloudedhorizons_GustCount;
const float CLOUDEDHORIZONS_TAU = 6.2831853;

// The gusts' wind at camera-relative p, blocks per second; the profile matches Gusts.profileAt.
vec2 cloudedhorizons_gustWind(vec3 p) {
    vec2 wind = vec2(0.0);
    for (int i = 0; i < cloudedhorizons_GustCount; i++) {
        vec2 d = p.xz - cloudedhorizons_GustA[i].xz;
        vec2 dir = cloudedhorizons_GustB[i].xy;
        float along = dot(d, dir) / cloudedhorizons_GustB[i].z;
        float across = dot(d, vec2(-dir.y, dir.x)) / cloudedhorizons_GustB[i].w;
        float h = p.y - cloudedhorizons_GustA[i].y;
        float profile = cloudedhorizons_GustA[i].w * exp(-along * along - across * across)
                * smoothstep(-1.0, 1.0, h) * (1.0 - smoothstep(cloudedhorizons_GustC[i].x - 3.0,
                        cloudedhorizons_GustC[i].x, h));
        wind += dir * (cloudedhorizons_GustC[i].y * profile);
    }
    return wind;
}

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
    // World-anchored coordinates in the wind's frame; "along" moves downwind with the gust fronts, so the waves run
    // across the field with them. The wave lengths divide the gust tiles, so the wrapped offset does not jump.
    float along = dot(rel.xz, dir) + cloudedhorizons_GustOffset.x;
    float side = dot(rel.xz, across) + cloudedhorizons_GustOffset.y;
    // The gusts' wind adds to the steady wind, so a passing gust flattens the grass as it crosses.
    vec2 windVector = dir * cloudedhorizons_WindSpeed + cloudedhorizons_gustWind(rel);
    float wind = length(windVector);
    vec2 leanDir = wind > 0.01 ? windVector / wind : dir;

    // A lean with the wind, slow waves running downwind, and a quick flutter. Capped so that a full storm gust bends
    // a plant's top by at most about 0.8 blocks.
    float lean = min(0.018 * wind, 0.5);
    float wave = min(0.03 + 0.008 * wind, 0.25)
            * sin(along * (CLOUDEDHORIZONS_TAU / 16.0) + side * (CLOUDEDHORIZONS_TAU / 40.0));
    float flutter = min(0.01 + 0.003 * wind, 0.08)
            * sin(cloudedhorizons_Time * (4.0 + 0.2 * wind) + along * (CLOUDEDHORIZONS_TAU / 8.0)
                    + side * (CLOUDEDHORIZONS_TAU / 20.0));
    vec2 offset = leanDir * lean + dir * (wave + flutter) + across * (0.6 * flutter);
    // Bending also lowers the top a little.
    return vec3(offset.x, -0.3 * length(offset), offset.y) * bend;
}
