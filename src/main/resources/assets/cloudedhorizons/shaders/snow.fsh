#version 400 core
// Snowflakes in vanilla's 3 x 3 pixel shapes; too small on screen to show the shape, they become soft dots of the same
// brightness. Lit like the rain (rain.fsh): mostly brightened fog colour, so they darken at night.
uniform float uLight;     // sky brightness
uniform vec3 uColour;     // fog colour
uniform vec3 uCloudMin;
uniform vec3 uCloudMax;
uniform sampler2D uHeights;
uniform ivec2 uMapOffset;
uniform vec3 uCamFrac;
uniform float uCamY;

in vec3 vRel;
in vec2 vQuad;
in float vAlpha;
flat in int vShape;
flat in float vPixels;
layout(location = 0) out vec4 outColor;

float surfaceHeight(vec2 relXZ) {
    ivec2 texel = ivec2(floor(relXZ + uCamFrac.xz)) + uMapOffset;
    return texelFetch(uHeights, clamp(texel, ivec2(0), textureSize(uHeights, 0) - 1), 0).r;
}

void main() {
    float d2 = dot(vQuad, vQuad);
    if (vRel.y > uCloudMin.y || any(lessThan(vRel.xz, uCloudMin.xz))
            || any(greaterThan(vRel.xz, uCloudMax.xz)) || uCamY + vRel.y < surfaceHeight(vRel.xz)) {
        discard;
    }
    // The shape's pixel under this fragment.
    ivec2 cell = clamp(ivec2(floor((vQuad * 0.5 + 0.5) * 3.0)), ivec2(0), ivec2(2));
    float pixel = float((vShape >> (cell.y * 3 + cell.x)) & 1);
    // Small flakes: a soft dot carrying the shape's share of lit pixels.
    float lit = float(bitCount(vShape)) / 9.0;
    float soft = max(1.0 - d2, 0.0) * (0.6 + 0.4 * exp(-3.0 * d2)) * min(lit / 0.4, 1.0);
    float alpha = vAlpha * mix(soft, pixel, smoothstep(3.0, 6.0, vPixels));
    // Written so that NaN also discards; a NaN fragment would blend as black.
    if (!(alpha >= 0.002)) {
        discard;
    }
    // Snow scatters more light than rain: whiter than the rain's 1.5 x fog + 0.05, still following the sky.
    vec3 colour = min(1.6 * uColour + 0.1, vec3(1.0)) * mix(0.85, 1.0, uLight);
    outColor = vec4(colour, min(alpha, 0.9));
}
