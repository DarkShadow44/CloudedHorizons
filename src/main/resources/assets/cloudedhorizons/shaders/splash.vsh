#version 330 core
// Our replacement for vanilla's rain splash particles: each impact draws a ground crown and five droplets thrown
// up and out under gravity (36 vertices per instance).
// Each splash repeats with its own period and shows for SPLASH_SECONDS at the start of every cycle, at a new random
// spot in a uSplashSize box around the camera. The spot wraps in world space like the drops, so it stays put while
// the camera moves.

uniform mat4 uProj;
uniform mat4 uView;
uniform vec2 uViewport;
uniform vec2 uFieldWrap;
uniform float uTime;
uniform float uSplashScale; // splash size: heavier rain has bigger drops
uniform float uIntensity;
uniform float uPopulation;
uniform vec3 uCamWrap;
uniform vec3 uWind;
uniform vec2 uWindDrift;    // distance the wind has carried the rain, wrapped at a multiple of every tile
uniform float uBox;      // rain box size; density and gusts repeat over it, like the wrap offset
uniform float uSplashSize;
uniform float uOpacity;
uniform vec3 uCloudMin;
uniform vec3 uCloudMax;
uniform sampler2D uHeights;
uniform ivec2 uMapOffset;
uniform vec3 uCamFrac;
uniform float uCamY;
uniform sampler2D uPrecipitation; // per-column precipitation weights, same area as uHeights

out vec2 vQuad;  // -1..1 over the quad
out float vAge;  // 0..1 over the splash's lifetime
out float vAlpha;
out vec3 vRel;
flat out int vKind;
flat out float vSeed;

// Long enough for the highest droplet to land: 2 * 3.2 * sqrt(1.3) / GRAVITY = 0.41 s.
const float SPLASH_SECONDS = 0.45;
const float GRAVITY = 18.0;      // blocks per second^2
const float DROPLET_BLUR = 0.03; // motion-blur exposure of the droplets, in seconds
// Wind acceleration of the droplets per wind speed: ~0.1 blocks of drift at the default wind, ~1 in a storm gust.
const float DROPLET_DRAG = 0.6;

const vec2 CORNERS[6] = vec2[6](vec2(-1, -1), vec2(1, -1), vec2(1, 1), vec2(-1, -1), vec2(1, 1), vec2(-1, 1));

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

float surfaceHeight(vec2 relXZ) {
    ivec2 texel = ivec2(floor(relXZ + uCamFrac.xz)) + uMapOffset;
    return texelFetch(uHeights, clamp(texel, ivec2(0), textureSize(uHeights, 0) - 1), 0).r;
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

float density(vec2 wrappedXZ) {
    vec2 p = (wrappedXZ - mod(uWindDrift, uBox)) / uBox;
    float n = 0.65 * tiledNoise(p * 4.0, 4) + 0.35 * tiledNoise(p * 8.0 + 0.37, 8);
    float floorDensity = mix(0.35, 0.7, uIntensity);
    return mix(floorDensity, 1.0, smoothstep(0.25, 0.75, n));
}

/** Rain share of the column: R of RainRenderer's precipitation map (R rain, G snow, B sand), blended at borders. */
float rainWeight(vec2 relXZ) {
    vec2 size = vec2(textureSize(uPrecipitation, 0));
    return texture(uPrecipitation, (relXZ + uCamFrac.xz + vec2(uMapOffset)) / size).r;
}

void hide() {
    gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
    vQuad = vec2(0.0);
    vAge = 0.0;
    vAlpha = 0.0;
    vRel = vec3(0.0);
    vKind = 0;
    vSeed = 0.0;
}

void main() {
    uint state = uint(gl_InstanceID) * 0x9e3779b9u + 0x1b873593u;
    float period = mix(0.55, 1.4, random(state));
    float cycles = uTime / period + random(state);
    float age = fract(cycles) * period / SPLASH_SECONDS;
    if (age >= 1.0) {
        hide();
        return;
    }

    state = hash(state ^ hash(uint(floor(cycles))));
    vec2 spot = vec2(random(state), random(state));
    float size = mix(0.7, 1.3, random(state)) * uSplashScale;
    vec2 xz = mod(spot * uSplashSize - uCamWrap.xz, uSplashSize) - 0.5 * uSplashSize;
    // Splashes follow the rain's density patches.
    // Gusts whip up more spray.
    vec3 feet = vec3(xz.x, -1.6, xz.y);
    if (random(state) > density(xz + uFieldWrap) + 0.6 * gustAmount(feet)) {
        hide();
        return;
    }
    float ground = surfaceHeight(xz);
    if (ground <= 0.0 || ground > uCamY + uCloudMin.y
            || any(lessThan(xz, uCloudMin.xz)) || any(greaterThan(xz, uCloudMax.xz))) {
        hide();
        return;
    }
    // Only rain splashes; at borders they thin out over the blend.
    if (float(hash(state ^ 0x5bd1e995u) >> 8) * (1.0 / 16777216.0) >= rainWeight(xz)) {
        hide();
        return;
    }

    int part = gl_VertexID / 6;
    vec2 corner = CORNERS[gl_VertexID % 6];
    vKind = part == 0 ? 0 : 1;
    vSeed = random(state);
    vQuad = corner;
    vAge = age;
    float populationFade = clamp(uPopulation - float(gl_InstanceID), 0.0, 1.0);
    vAlpha = uOpacity * (1.0 - smoothstep(0.25 * uSplashSize, 0.5 * uSplashSize, length(xz))) * populationFade;

    vec3 rel = vec3(xz.x, ground - uCamY + 0.025, xz.y);
    if (part == 0) {
        // A brief, broken crown rather than a large luminous ripple on every block.
        float radius = mix(0.04, 0.25, sqrt(age)) * size;
        rel.xz += corner * radius;
        vRel = rel;
        gl_Position = uProj * uView * vec4(rel, 1.0);
    } else {
        // Droplets thrown up and out, falling back under gravity until they land.
        state = hash(state ^ (uint(part) * 0x9e3779b9u));
        float angle = (float(part) + random(state) * 0.65) * (6.2831853 / 5.0);
        vec3 velocity = vec3(cos(angle), 0.0, sin(angle)) * mix(0.6, 1.6, random(state)) * size;
        // Throw height grows with velocity squared, so it scales with the splash size.
        velocity.y = mix(1.8, 3.2, random(state)) * sqrt(uSplashScale);
        float seconds = age * SPLASH_SECONDS;
        // The wind accelerates the droplets after launch, so they curve downwind.
        vec2 windPush = (uWind.xz + gustWind(feet)) * DROPLET_DRAG;
        vec3 displacement = velocity * seconds
                + vec3(windPush.x, -GRAVITY, windPush.y) * (0.5 * seconds * seconds);
        if (displacement.y < 0.0) {
            hide();
            return;
        }
        rel += displacement;
        if (uCamY + rel.y < surfaceHeight(rel.xz)) {
            hide();
            return;
        }
        // Stretched along the screen-space motion over DROPLET_BLUR, at least 1.5 px wide.
        vec3 current = velocity + vec3(windPush.x, -GRAVITY, windPush.y) * seconds;
        vec4 clipHead = uProj * uView * vec4(rel, 1.0);
        vec4 clipTail = uProj * uView * vec4(rel - current * DROPLET_BLUR, 1.0);
        if (clipHead.w < 0.05 || clipTail.w < 0.05) {
            hide();
            return;
        }
        vec2 screenHead = clipHead.xy / clipHead.w * 0.5 * uViewport;
        vec2 screenTail = clipTail.xy / clipTail.w * 0.5 * uViewport;
        vec2 direction = screenHead - screenTail;
        float travel = length(direction);
        direction = travel > 0.01 ? direction / travel : vec2(0.0, 1.0);
        vec2 side = vec2(-direction.y, direction.x);
        float pixels = mix(0.02, 0.04, random(state)) * uSplashScale * uProj[1][1] * 0.5 * uViewport.y / clipHead.w;
        float drawn = max(pixels, 1.5);
        vec4 clip = mix(clipTail, clipHead, 0.5);
        vec2 offset = side * corner.x * 0.5 * drawn + direction * corner.y * 0.5 * (drawn + travel);
        clip.xy += offset * 2.0 / uViewport * clip.w;
        vAlpha *= pixels / drawn;
        vRel = rel;
        gl_Position = clip;
    }
}
