#version 400 core
// One snowflake per instance, drawn as a camera-facing quad (6 vertices, no attributes) with one of vanilla's 3 x 3
// pixel flake shapes (snow.fsh).
// Like the rain drops (rain.vsh), each flake has a fixed random spot in a box of uSize around the camera that wraps
// in world space (uCamWrap is the camera position modulo uSize). Flakes fall slowly, drift fully with the wind and
// flutter sideways.

uniform mat4 uProj;
uniform mat4 uView;
uniform vec2 uViewport;  // in pixels
uniform float uTime;     // seconds
uniform vec3 uCamWrap;
uniform vec2 uFieldWrap; // camera modulo uBox, independent of the flake box
uniform float uIntensity;
uniform float uPopulation; // fractional submitted population, for a continuous density control
uniform vec3 uSize;
uniform vec2 uWindDrift;    // distance the wind has carried the precipitation, wrapped at a multiple of every tile
uniform vec2 uSnowDrift;    // the same for the flakes, faster in heavy snow (RainRenderer.blizzard)
uniform float uCamY;
uniform float uEddyStrength; // wind 0..1 x (0.5 + 0.5 intensity), see RainRenderer.blizzard
uniform float uBox;      // density tile; the density repeats over it, like the wrap offset
uniform float uOpacity;
uniform vec3 uCloudMin;  // relative to the camera
uniform vec3 uCloudMax;
uniform sampler2D uPrecipitation; // per-column precipitation weights around the camera, same area as uHeights
uniform ivec2 uMapOffset;
uniform vec3 uCamFrac;
uniform sampler2D uSnowShadow; // per-column lowest height snow reaches from upwind (RainRenderer.updateSnowShadow)
uniform sampler2D uSnowReach;  // air below the shadow that snow reaches from the side (RainRenderer.updateSnowReach)
uniform vec3 uReachOffset;     // camera position relative to the reach grid's origin, in blocks
uniform float uReachValid;     // 0 until the grid is first filled

out vec3 vRel;      // position relative to the camera
out vec2 vQuad;     // -1..1 over the flake
out float vAlpha;
flat out int vShape;    // 3 x 3 bit mask of the flake's pixels, see SHAPES
flat out float vPixels; // flake width on screen in pixels

// Flakes are at least this wide on screen; smaller ones are widened and made fainter by the same factor.
const float MIN_PIXELS = 1.5;

// Vanilla's snow.png flakes, 3 x 3 pixels (bit 4 is the centre): dot, ring, plus, cross, with roughly the texture's
// mix (more dots and rings).
const int SHAPES[4] = int[4](0x010, 0x0AA, 0x0BA, 0x155);
const float SHAPE_SHARE[3] = float[3](0.4, 0.65, 0.85);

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

// Snow density, 0..1: the rain's tiled value noise (rain.vsh), so heavier patches drift with the wind.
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

const float TAU = 6.2831853;

// Eddy displacement in blocks (sideways swirl, up and down) at full wind and intensity, scaled by uEddyStrength.
const float EDDY_SWIRL = 3.0;
const float EDDY_RISE = 1.6;

// Eddies: four travelling waves; x/y = cycles per uBox along x/z (periodic, so a jump of uFieldWrap changes nothing),
// z = angular speed in rad/s. EDDY_Y tilts them in height (rad per block).
const vec3 EDDY_WAVES[4] = vec3[4](vec3(3.0, 1.0, 0.6), vec3(1.0, -4.0, 0.45), vec3(-5.0, 2.0, 0.8),
        vec3(2.0, 6.0, 0.35));
const float EDDY_Y[4] = float[4](0.25, -0.3, 0.2, -0.15);

/**
 * Eddy displacement at a wrapped XZ and world Y, about -2..2 per axis: XZ is the curl of the waves (swirls without
 * bunching the flakes), Y a sway that lets some flakes hang or rise.
 */
vec3 eddy(vec2 xz, float y) {
    vec2 swirl = vec2(0.0);
    float rise = 0.0;
    for (int i = 0; i < 4; i++) {
        vec2 k = EDDY_WAVES[i].xy * (TAU / uBox);
        float phase = dot(k, xz) + EDDY_Y[i] * y + EDDY_WAVES[i].z * uTime + 1.7 * float(i);
        swirl += vec2(k.y, -k.x) / length(k) * cos(phase);
        rise += sin(phase + 1.3 + float(i));
    }
    return 0.5 * vec3(swirl.x, rise, swirl.y);
}

/** Snow share of the column: G of RainRenderer's precipitation map (R rain, G snow, B sand), blended at borders. */
float snowWeight(vec2 relXZ) {
    vec2 size = vec2(textureSize(uPrecipitation, 0));
    return texture(uPrecipitation, (relXZ + uCamFrac.xz + vec2(uMapOffset)) / size).g;
}

/**
 * Flakes cannot pass through blocks: below the wind shadow (the lowest height snow reaches from upwind, linear
 * filtered between columns) they are hidden, fading over SHADOW_FADE blocks. Checked at the final position, flutter
 * and eddies included, so it also leaves wind shadows behind walls and no snow under roofs.
 */
const float SHADOW_FADE = 0.5;

/** The reach grid (RainRenderer.REACH_*): REACH_Y slices of REACH_XZ^2 blocks, tiled REACH_TILES across. */
const int REACH_XZ = 48;
const int REACH_Y = 32;
const int REACH_TILES = 8;

float reachSlice(int y, vec2 xz) {
    vec2 tile = vec2(float(y % REACH_TILES), float(y / REACH_TILES)) * float(REACH_XZ);
    return texture(uSnowReach, (tile + xz) / vec2(textureSize(uSnowReach, 0))).r;
}

/** Whether snow reaches a camera-relative point below the wind shadow, blended between blocks; 0 outside the grid. */
float reachAt(vec3 rel) {
    vec3 g = rel + uReachOffset;
    if (uReachValid <= 0.0 || any(lessThan(g, vec3(0.0)))
            || any(greaterThanEqual(g, vec3(float(REACH_XZ), float(REACH_Y), float(REACH_XZ))))) {
        return 0.0;
    }
    // Linear within a slice (kept off the tile border), mixed between the two nearest slices.
    vec2 xz = clamp(g.xz, vec2(0.5), vec2(float(REACH_XZ) - 0.5));
    float fy = g.y - 0.5;
    int y0 = int(floor(fy));
    float ty = fy - float(y0);
    int lower = clamp(y0, 0, REACH_Y - 1);
    int upper = clamp(y0 + 1, 0, REACH_Y - 1);
    return mix(reachSlice(lower, xz), reachSlice(upper, xz), ty);
}

float shadowHeight(vec2 relXZ) {
    vec2 size = vec2(textureSize(uSnowShadow, 0));
    return texture(uSnowShadow, (relXZ + uCamFrac.xz + vec2(uMapOffset)) / size).r - uCamY;
}

void hide() {
    gl_Position = vec4(2.0, 2.0, 2.0, 1.0);
    vRel = vec3(0.0);
    vQuad = vec2(0.0);
    vAlpha = 0.0;
    vShape = 0;
    vPixels = 0.0;
}

void main() {
    uint particle = uint(gl_InstanceID) | (1u << 29u);
    uint state = particle * 0x9e3779b9u + 0x632be5abu;
    vec3 seed = vec3(random(state), random(state), random(state));
    // A flake pixel is 1/64..1/36 block (vanilla's snow texture has 64 pixels per block); the flake is 3 pixels.
    float radius = 1.5 * mix(1.0 / 64.0, 1.0 / 36.0, random(state));
    float pick = random(state);
    int shape = SHAPES[pick < SHAPE_SHARE[0] ? 0 : pick < SHAPE_SHARE[1] ? 1 : pick < SHAPE_SHARE[2] ? 2 : 3];
    float speed = mix(1.0, 2.0, random(state));
    float brightness = mix(0.8, 1.1, random(state));
    float threshold = random(state);
    // Flutter: a slow sideways swing on its own circle, period 1.5..3 s, radius 0.15..0.4 blocks.
    float flutterSpeed = 6.2831853 / mix(1.5, 3.0, random(state));
    float flutterPhase = 6.2831853 * random(state);
    float flutterRadius = mix(0.15, 0.4, random(state));


    vec3 travel = vec3(uSnowDrift.x, -speed * uTime, uSnowDrift.y);
    vec3 centre = mod(seed * uSize - uCamWrap + travel, uSize) - 0.5 * uSize;
    vec2 wrapped = centre.xz + uFieldWrap;

    float angle = uTime * flutterSpeed + flutterPhase;
    centre.xz += flutterRadius * vec2(cos(angle), sin(angle));

    // Eddies are fixed to the air: sampled where the flake is, carried with the wind like the density patches.
    centre += uEddyStrength * vec3(EDDY_SWIRL, EDDY_RISE, EDDY_SWIRL)
            * eddy(wrapped - mod(uWindDrift, uBox), uCamY + centre.y);

    // Snow only falls in snow columns; at borders the flakes thin out over the blend.
    if (float(hash(particle ^ 0x5bd1e995u) >> 8) * (1.0 / 16777216.0) >= snowWeight(centre.xz)) {
        hide();
        return;
    }

    float visible = smoothstep(threshold - 0.1, threshold + 0.1, density(wrapped));
    if (visible <= 0.0 || centre.y - radius > uCloudMin.y || any(lessThan(centre.xz + radius, uCloudMin.xz))
            || any(greaterThan(centre.xz - radius, uCloudMax.xz))) {
        hide();
        return;
    }

    float shadow = shadowHeight(centre.xz);
    // Above the wind shadow, or below it where the snow blows in from the side.
    float exposed = smoothstep(shadow, shadow + SHADOW_FADE, centre.y);
    if (exposed < 1.0) {
        exposed = max(exposed, reachAt(centre));
    }
    if (exposed <= 0.0) {
        hide();
        return;
    }

    vec4 clip = uProj * uView * vec4(centre, 1.0);
    if (clip.w < 0.05) {
        hide();
        return;
    }

    // Screen-space disc: one size for the whole quad, at least MIN_PIXELS across.
    float pixels = 2.0 * radius * uProj[1][1] * 0.5 * uViewport.y / clip.w;
    float drawn = max(pixels, MIN_PIXELS);
    vec2 corner = CORNERS[gl_VertexID];
    clip.xy += corner * 0.5 * drawn * 2.0 / uViewport * clip.w;

    // Fade out towards the edges of the wrapping box and right in front of the camera.
    float distance = length(centre);
    float edge = (1.0 - smoothstep(0.3 * uSize.x, 0.5 * uSize.x - 1.5, length(centre.xz)))
            * (1.0 - smoothstep(0.35 * uSize.y, 0.5 * uSize.y, abs(centre.y)));
    float near = smoothstep(0.3, 1.0, distance);

    vRel = centre;
    vQuad = corner;
    vShape = shape;
    vPixels = drawn;
    float populationFade = clamp(uPopulation - float(gl_InstanceID), 0.0, 1.0);
    vAlpha = uOpacity * brightness * visible * edge * near * (pixels / drawn) * (pixels / drawn) * populationFade
            * exposed;
    gl_Position = clip;
}
