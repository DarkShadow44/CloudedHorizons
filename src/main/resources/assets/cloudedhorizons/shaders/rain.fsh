#version 330 core
// Tapered, exposure-shaped streaks. Broad highlights replace the old periodic beads along every drop.
// Wide foreground drops subtly refract the scene; all lighting remains tied to the environment, including at night.
uniform sampler2D uTints; // per-column rain tint around the camera, same area as uHeights
uniform float uLight;     // sky brightness
uniform vec3 uColour;     // fog colour
/** Share of the biome rain tint; the rest is brightened fog colour. Same in rain.fsh/splash.fsh/rain_screen.fsh. */
const float BIOME_TINT = 0.25;
uniform vec3 uCloudMin;
uniform vec3 uCloudMax;
uniform sampler2D uHeights;
uniform ivec2 uMapOffset;
uniform vec3 uCamFrac;
uniform float uCamY;
uniform sampler2D uScene;
uniform ivec2 uViewportOrigin;
uniform vec2 uViewport;

in vec3 vRel;
flat in vec2 vScreenTail;
flat in vec2 vDirection;
in float vAlpha;
flat in vec2 vSide;
flat in float vHalfPixels;
flat in float vLengthRatio;
flat in vec3 vDrop;
layout(location = 0) out vec4 outColor;

float surfaceHeight(vec2 relXZ) {
    ivec2 texel = ivec2(floor(relXZ + uCamFrac.xz)) + uMapOffset;
    return texelFetch(uHeights, clamp(texel, ivec2(0), textureSize(uHeights, 0) - 1), 0).r;
}

vec3 rainTint(vec2 relXZ) {
    vec2 size = vec2(textureSize(uTints, 0));
    vec3 biome = uLight * texture(uTints, (relXZ + uCamFrac.xz + vec2(uMapOffset)) / size).rgb;
    return mix(min(1.5 * uColour + 0.05, vec3(1.0)), biome, BIOME_TINT);
}

float gaussian(float x) {
    return exp(-x * x);
}

void main() {
    // Streak coordinates of this pixel: x across in half widths, y along from tail (0) to head (1).
    vec2 pixel = gl_FragCoord.xy - vec2(uViewportOrigin) - 0.5 * uViewport - vScreenTail;
    vec2 quad = vec2(dot(pixel, vSide) / vHalfPixels, dot(pixel, vDirection) / (vLengthRatio * vHalfPixels));
    // Distance from the streak's centre line in half widths, including the caps beyond either end.
    float t = quad.y;
    float beyond = max(max(-t, t - 1.0), 0.0) * vLengthRatio;
    float along = clamp(t, 0.0, 1.0);
    float taper = mix(0.75, 1.0, smoothstep(0.0, 0.8, along));
    float across = quad.x / taper;
    float d2 = across * across + beyond * beyond;
    if (d2 >= 1.0 || vRel.y > uCloudMin.y || any(lessThan(vRel.xz, uCloudMin.xz))
            || any(greaterThan(vRel.xz, uCloudMax.xz)) || uCamY + vRel.y < surfaceHeight(vRel.xz)) {
        discard;
    }
    // This profile already reaches zero continuously at the edge. A second derivative-based edge fade was
    // suppressing the entire core of narrow streaks; minimum raster width and coverage scaling live in rain.vsh.
    float body = (1.0 - d2) * (0.65 + 0.35 * exp(-2.2 * d2));
    float shutter = mix(0.55, 1.0, smoothstep(0.0, 0.65, along));
    float highlight = gaussian((along - mix(0.45, 0.85, vDrop.x)) / 0.24);
    float alpha = vAlpha * body * shutter;
    // Written so that NaN also discards; a NaN fragment would blend as black.
    if (!(alpha >= 0.002)) {
        discard;
    }

    // A lens inverts the image: sample the scene mirrored across the centre line, spread over a few drop widths.
    float lens = smoothstep(1.0, 4.0, vHalfPixels);
    vec3 tint = rainTint(vRel.xz);
    vec3 colour = tint;
    if (lens > 0.0) {
        ivec2 sceneSize = textureSize(uScene, 0);
        vec2 samplePixel = gl_FragCoord.xy - vec2(uViewportOrigin) - vSide * quad.x * vHalfPixels * 1.6;
        vec2 uv = clamp(samplePixel, vec2(0.5), vec2(sceneSize) - 0.5) / vec2(sceneSize);
        vec3 behind = textureLod(uScene, uv, 0.0).rgb;
        colour = mix(tint, behind * 0.92 + tint * 0.08, 0.4 * lens);
    }

    float glint = gaussian((across - 0.35 * vDrop.z) / 0.28);
    colour *= 0.75 + 0.25 * vDrop.y;
    colour += tint * glint * highlight * mix(0.1, 0.5, vDrop.y);
    outColor = vec4(colour, min(alpha, 0.85));
}
