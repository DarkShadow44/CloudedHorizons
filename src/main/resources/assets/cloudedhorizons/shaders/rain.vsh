#version 330 core
// One rain drop per instance, drawn as a motion-blurred streak (6 vertices, no attributes).
// Each drop has a fixed random spot in a box of uSize around the camera. The box wraps in world space (uCamWrap is
// the camera position modulo uSize), so a drop keeps its world position while the camera moves.

uniform mat4 uProj;
uniform mat4 uView;
uniform vec2 uViewport;  // in pixels
uniform float uTime;     // seconds
uniform float uFall;     // fall distance in seconds at the base speeds; advances faster in heavier rain
uniform float uSpeedScale; // current fall speed relative to the base speeds
uniform vec3 uCamWrap;
uniform vec2 uFieldWrap; // camera modulo uBox, independent of the particle layer's box
uniform float uNearLayer;
uniform float uIntensity;
uniform float uPopulation; // fractional submitted population, for a continuous density control
uniform vec3 uSize;
uniform vec3 uWind;      // blocks per second
uniform vec2 uWindDrift;    // distance the wind has carried the rain, wrapped at a multiple of every tile
uniform float uBox;      // rain box size; the density repeats over it, like the wrap offset
uniform float uStreak;   // exposure time of the motion blur, in seconds
uniform float uWidth;    // drop width in blocks
uniform vec3 uCamVelocity; // blocks per second; motion blur is relative to the camera
uniform float uOpacity;
uniform float uVeilAtCamera; // gust veil extinction per block at the camera (Gusts)
uniform float uHaze;      // rain haze extinction per block, so drops sit in the same air as rain_screen
uniform vec3 uCloudMin;  // relative to the camera
uniform vec3 uCloudMax;
uniform sampler2D uPrecipitation; // per-column precipitation weights around the camera, same area as uHeights
uniform ivec2 uMapOffset;
uniform vec3 uCamFrac;

out vec3 vRel;      // position relative to the camera
// The fragment shader derives its streak coordinates from gl_FragCoord and these. Interpolated noperspective
// coordinates gave NaN on long thin streaks (black streaks in the Mesa preview).
flat out vec2 vScreenTail;  // streak tail in pixels from the viewport centre
flat out vec2 vDirection;   // screen direction from tail to head
out float vAlpha;
flat out vec2 vSide;      // screen direction of +x across the streak, in pixels
flat out float vHalfPixels; // half the drawn width in pixels
flat out float vLengthRatio; // streak length / half width, both on screen
flat out vec3 vDrop;      // highlight position, strength, glint side (-1 or 1)

// Streaks are at least this wide on screen; thinner ones are widened and made fainter by the same factor.
const float MIN_PIXELS = 1.5;

const vec2 CORNERS[6] = vec2[6](vec2(-1, 0), vec2(1, 0), vec2(1, 1), vec2(-1, 0), vec2(1, 1), vec2(-1, 1));

uint hash(uint x) {
    x ^= x >> 16;
    x *= 0x7feb352du;
    x ^= x >> 15;
    x *= 0x846ca68bu;
    x ^= x >> 16;
    return x;
}

float random(inout uint state) {
    state = hash(state);
    return float(state >> 8) * (1.0 / 16777216.0);
}

// Rain density, 0..1: tiled value noise over the wrapped world position (camera-relative position plus uFieldWrap).
// Its period is uBox, so the jump of uFieldWrap when the camera crosses a box boundary changes
// nothing. The pattern drifts with the wind.
float lattice(ivec2 c, int period) {
    c = (c % period + period) % period;
    return float(hash(uint(c.x) * 0x8da6b343u ^ uint(c.y) * 0xd8163841u ^ uint(period)) >> 8) * (1.0 / 16777216.0);
}

float tiledNoise(vec2 p, int period) {
    vec2 cell = floor(p);
    vec2 f = p - cell;
    f = f * f * (3.0 - 2.0 * f);
    ivec2 c = ivec2(cell);
    return mix(mix(lattice(c, period), lattice(c + ivec2(1, 0), period), f.x),
            mix(lattice(c + ivec2(0, 1), period), lattice(c + ivec2(1, 1), period), f.x), f.y);
}

float density(vec2 wrappedXZ) {
    vec2 p = (wrappedXZ - mod(uWindDrift, uBox)) / uBox;
    float n = 0.65 * tiledNoise(p * 4.0, 4) + 0.35 * tiledNoise(p * 8.0 + 0.37, 8);
    float floorDensity = mix(0.35, 0.7, uIntensity);
    return mix(floorDensity, 1.0, smoothstep(0.25, 0.75, n));
}

// Gust events (Gusts.java), camera-relative: A = (centre x, bottom y, centre z, envelope), B = (direction x, z, half
// depth, half width), C = (height, extra wind speed, 0, 0).
const int MAX_GUSTS = 24;
uniform vec4 uGustA[MAX_GUSTS];
uniform vec4 uGustB[MAX_GUSTS];
uniform vec4 uGustC[MAX_GUSTS];
uniform int uGustCount;

// Gust i's profile at camera-relative p, 0..1: gaussian along and across its path, from near the ground up to its
// height. Must match Gusts.profileAt.
float gustProfile(int i, vec3 p) {
    vec2 d = p.xz - uGustA[i].xz;
    vec2 dir = uGustB[i].xy;
    float along = dot(d, dir) / uGustB[i].z;
    float across = dot(d, vec2(-dir.y, dir.x)) / uGustB[i].w;
    float h = p.y - uGustA[i].y;
    return uGustA[i].w * exp(-along * along - across * across) * smoothstep(-1.0, 1.0, h)
            * (1.0 - smoothstep(uGustC[i].x - 3.0, uGustC[i].x, h));
}

// How much p is inside gusts, 0..1.
float gustAmount(vec3 p) {
    float amount = 0.0;
    for (int i = 0; i < uGustCount; i++) {
        amount += gustProfile(i, p);
    }
    return min(amount, 1.0);
}

// The gusts' wind at p, blocks per second.
vec2 gustWind(vec3 p) {
    vec2 wind = vec2(0.0);
    for (int i = 0; i < uGustCount; i++) {
        wind += uGustB[i].xy * (uGustC[i].y * gustProfile(i, p));
    }
    return wind;
}

/** Rain share of the column: R of RainRenderer's precipitation map (R rain, G snow, B sand), blended at borders. */
float rainWeight(vec2 relXZ) {
    vec2 size = vec2(textureSize(uPrecipitation, 0));
    return texture(uPrecipitation, (relXZ + uCamFrac.xz + vec2(uMapOffset)) / size).r;
}

void hide() {
    gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
    vRel = vec3(0.0);
    vScreenTail = vec2(0.0);
    vDirection = vec2(0.0);
    vAlpha = 0.0;
    vSide = vec2(0.0);
    vHalfPixels = 0.0;
    vLengthRatio = 0.0;
    vDrop = vec3(0.0);
}

void main() {
    uint particle = uint(gl_InstanceID) | (uint(uNearLayer) << 28u);
    uint state = particle * 0x9e3779b9u + 0x632be5abu;
    vec3 seed = vec3(random(state), random(state), random(state));
    // More small drops than large ones; larger drops fall faster.
    float size = random(state);
    size *= sqrt(size);
    float speed = mix(22.0, 34.0, sqrt(size)) * mix(0.9, 1.1, random(state));
    float width = uWidth * mix(0.65, 1.9, size);
    float brightness = mix(0.65, 1.1, sqrt(size)) * mix(0.85, 1.15, random(state));
    float exposure = uStreak * mix(0.65, 1.35, random(state));
    float threshold = random(state);
    vec3 drop = vec3(random(state), random(state), random(state) < 0.5 ? -1.0 : 1.0);
    vec3 velocity = vec3(uWind.x, -speed * uSpeedScale, uWind.z);

    vec3 travel = vec3(uWindDrift.x, -speed * uFall, uWindDrift.y);
    vec3 head = mod(seed * uSize - uCamWrap + travel, uSize) - 0.5 * uSize;
    vec2 wrapped = head.xz + uFieldWrap;

    // Rain only falls in rain columns; at borders the drops thin out over the blend.
    if (float(hash(particle ^ 0x5bd1e995u) >> 8) * (1.0 / 16777216.0) >= rainWeight(head.xz)) {
        hide();
        return;
    }

    // Patches of heavier rain: a drop shows where the local density exceeds its own threshold. Inside a gust the
    // rain is denser.
    float visible = smoothstep(threshold - 0.1, threshold + 0.1, density(wrapped) + 0.6 * gustAmount(head));
    if (visible <= 0.0) {
        hide();
        return;
    }

    // Inside a gust the rain is driven with the gust's wind.
    velocity.xz += gustWind(head);
    vec3 tail = head - (velocity - uCamVelocity) * exposure;

    // Conservative bounds: keep streaks crossing the cloud boundary, even during rapid camera motion.
    // Roof/ground clipping happens per fragment; testing only the tail would drop streaks crossing roof edges.
    if (min(head.y, tail.y) > uCloudMin.y || any(lessThan(max(head.xz, tail.xz), uCloudMin.xz))
            || any(greaterThan(min(head.xz, tail.xz), uCloudMax.xz))) {
        hide();
        return;
    }

    vec4 clipHead = uProj * uView * vec4(head, 1.0);
    vec4 clipTail = uProj * uView * vec4(tail, 1.0);
    if (clipHead.w < 0.05 || clipTail.w < 0.05) {
        hide();
        return;
    }

    vec2 corner = CORNERS[gl_VertexID];
    vec4 clip = corner.y > 0.5 ? clipHead : clipTail;

    // Screen-space capsule: perpendicular to the streak's direction on screen, extended by half the width at both
    // ends for the round caps. Offsets are in pixels; 2 / uViewport turns them into NDC.
    vec2 screenHead = clipHead.xy / clipHead.w * 0.5 * uViewport;
    vec2 screenTail = clipTail.xy / clipTail.w * 0.5 * uViewport;
    vec2 direction = screenHead - screenTail;
    float streakPixels = max(sqrt(dot(direction, direction)), 0.01);
    direction = streakPixels > 0.01 ? direction / streakPixels : vec2(0.0, 1.0);
    vec2 side = vec2(-direction.y, direction.x);
    // One width for the entire screen-space quad (and its flat varyings).
    float pixels = width * uProj[1][1] * 0.5 * uViewport.y / max(0.5 * (clipHead.w + clipTail.w), 0.05);
    float distance = length(head);
    float defocus = uNearLayer * 2.5 * (1.0 - smoothstep(0.7, 3.0, distance));
    float drawn = sqrt(max(pixels, MIN_PIXELS) * max(pixels, MIN_PIXELS) + defocus * defocus);
    float halfWidth = 0.5 * drawn;
    float end = corner.y > 0.5 ? 1.0 : -1.0;
    clip.xy += (side * corner.x + direction * end) * halfWidth * 2.0 / uViewport * clip.w;

    // Fade out towards the edges of the wrapping box and right in front of the camera.
    float edge = (1.0 - smoothstep(0.3 * uSize.x, 0.5 * uSize.x - 1.5, length(head.xz)))
            * (1.0 - smoothstep(0.35 * uSize.y, 0.5 * uSize.y, abs(head.y)));
    // Complementary spherical fades prevent a thin band between the two volumes. The near sphere ends safely
    // inside its wrapping cube, so it needs no additional box-edge fade. Java normalizes particle density.
    float fieldBlend = smoothstep(6.0, 10.0, distance);
    float near = mix(fieldBlend, 1.0 - fieldBlend, uNearLayer) * smoothstep(0.5, 1.5, distance);
    edge = mix(edge, 1.0, uNearLayer);

    vRel = corner.y > 0.5 ? head : tail;
    vScreenTail = screenTail;
    vDirection = direction;
    vSide = side;
    vHalfPixels = halfWidth;
    vLengthRatio = streakPixels / halfWidth;
    vDrop = drop;
    float populationFade = clamp(uPopulation - float(gl_InstanceID), 0.0, 1.0);
    vAlpha = uOpacity * brightness * visible * edge * near * (pixels / drawn) * populationFade
            * exp(-(uHaze + uVeilAtCamera) * distance);
    gl_Position = clip;
}
