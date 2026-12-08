#version 330 core
// Short, broken impact crowns and soft spray beads. No additive glow.
uniform sampler2D uTints; // per-column rain tint around the camera, same area as uHeights
uniform float uLight;     // sky brightness
uniform vec3 uCloudMin;
uniform vec3 uCloudMax;
uniform sampler2D uHeights;
uniform ivec2 uMapOffset;
uniform vec3 uCamFrac;
uniform float uCamY;

in vec2 vQuad;
in float vAge;
in float vAlpha;
in vec3 vRel;
flat in int vKind;
flat in float vSeed;
layout(location = 0) out vec4 outColor;

void main() {
    ivec2 texel = ivec2(floor(vRel.xz + uCamFrac.xz)) + uMapOffset;
    float ground = texelFetch(uHeights, clamp(texel, ivec2(0), textureSize(uHeights, 0) - 1), 0).r;
    if (uCamY + vRel.y < ground || vRel.y > uCloudMin.y
            || any(lessThan(vRel.xz, uCloudMin.xz)) || any(greaterThan(vRel.xz, uCloudMax.xz))) {
        discard;
    }
    float d = length(vQuad);
    if (d > 1.0) {
        discard;
    }
    float alpha;
    if (vKind == 0) {
        float angle = atan(vQuad.y, vQuad.x);
        float broken = 0.35 + 0.65 * smoothstep(-0.2, 0.6, sin(angle * 5.0 + vSeed * 6.2831853));
        float ringDistance = (d - 0.72) / 0.18;
        float ring = exp(-ringDistance * ringDistance) * broken;
        float impact = exp(-d * d * 18.0) * (1.0 - smoothstep(0.0, 0.25, vAge));
        alpha = vAlpha * (0.45 * ring + 0.7 * impact) * (1.0 - smoothstep(0.05, 0.65, vAge));
    } else {
        alpha = vAlpha * exp(-3.5 * d * d) * (1.0 - smoothstep(0.4, 1.0, vAge));
    }
    alpha *= 1.0 - smoothstep(0.8, 1.0, d);
    if (alpha < 0.002) {
        discard;
    }
    vec3 tint = uLight * texture(uTints, (vRel.xz + uCamFrac.xz + vec2(uMapOffset)) / vec2(textureSize(uTints, 0))).rgb;
    outColor = vec4(tint * mix(0.85, 1.1, vSeed), alpha);
}
