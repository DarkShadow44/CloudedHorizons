#version 330 core
// Stable six-lobe texture, with analytic Gaussian blur. No time-varying noise or volume fog.
uniform mat4 uProj;
uniform sampler2D uDepth;
uniform sampler2D uSolidHeights; // top of the highest full block per column (RainRenderer.SOLID_UNIT)
uniform ivec2 uViewportOrigin;
uniform ivec2 uMapOffset;
uniform vec3 uCamFrac;
uniform float uCamY;
uniform vec3 uCloudMin;
uniform vec3 uCloudMax;
uniform vec3 uColour;
uniform float uHaze;

in vec2 vUV;
in vec3 vRel;
in float vViewDepth;
flat in float vOpacity;
flat in float vSeed;
flat in vec2 vBlur;
layout(location = 0) out vec4 outColor;

// Starting LCG states for the HTML's 20 textures (seed 24128, six lobes, five draws per lobe).
const uint TEXTURE_SEEDS[20] = uint[20](
        24128u, 2758759166u, 2940592524u, 3072996714u, 1573948952u,
        1690115862u, 112390116u, 3255286786u, 2236928752u, 1933375534u,
        54477628u, 1959722906u, 656968904u, 3281731142u, 289422228u,
        274096178u, 1891310496u, 3929559390u, 1050622188u, 216546762u);
float random(inout uint state) {
    state = state * 1664525u + 1013904223u;
    return float(state) * (1.0 / 4294967296.0);
}

void main() {
    if (vOpacity <= 0.0 || vRel.y > uCloudMin.y || any(lessThan(vRel.xz, uCloudMin.xz))
            || any(greaterThan(vRel.xz, uCloudMax.xz))) discard;
    ivec2 cell = ivec2(floor(vRel.xz + uCamFrac.xz)) + uMapOffset;
    if (all(greaterThanEqual(cell, ivec2(0))) && all(lessThan(cell, textureSize(uSolidHeights, 0)))) {
        float ground = texelFetch(uSolidHeights, cell, 0).r;
        if (uCamY + vRel.y < ground) discard;
    }
    float ndcZ = texelFetch(uDepth, ivec2(gl_FragCoord.xy) - uViewportOrigin, 0).r * 2.0 - 1.0;
    float sceneDepth = -uProj[3][2] / (-ndcZ - uProj[2][2]);
    float intersectionFade = smoothstep(0.0, 0.35, sceneDepth - vViewDepth);
    if (intersectionFade <= 0.0) discard;

    uint state = TEXTURE_SEEDS[int(vSeed)];
    float density = 0.0;
    for (int i = 0; i < 6; i++) {
        float cx = mix(-0.55, 0.55, random(state));
        float cy = mix(-0.4, 0.4, random(state));
        float rx = 0.29 * mix(0.5, 1.5, random(state));
        float ry = 0.29 * mix(0.5, 1.5, random(state));
        float amplitude = mix(0.3, 0.8, random(state));
        vec2 radius = vec2(rx, ry);
        vec2 blurred = sqrt(radius * radius + 4.0 * vBlur * vBlur);
        vec2 d = (vUV - vec2(cx, cy)) / blurred;
        density += amplitude * (rx * ry / (blurred.x * blurred.y)) * exp(-2.0 * dot(d, d));
    }
    vec2 edge = 1.0 - smoothstep(vec2(0.65), vec2(1.0), abs(vUV));
    float a = min(0.95, density) * edge.x * edge.y * vOpacity * intersectionFade
            * exp(-uHaze * length(vRel));
    outColor = vec4(uColour * a, a);
}
