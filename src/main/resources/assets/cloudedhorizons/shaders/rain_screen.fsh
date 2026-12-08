#version 330 core
// Rain beyond the particle drops, as one fullscreen pass over the scene depth:
// - Streak layers: LAYERS vertical cylinders around the camera, each covered with procedural falling streaks in
//   world-fixed columns. They give distant rain its mass, independent of the particle count.
// - Haze: extinction inside the rain column (the cloud's footprint below its base), integrated along the view ray up
//   to the scene depth. A drifting 2D density makes it uneven, so from outside the column it shows as curtains.
// Composited front to back and written premultiplied (blend ONE, ONE_MINUS_SRC_ALPHA).

uniform mat4 uProj;
uniform sampler2D uDepth;     // copy of the scene depth
uniform ivec2 uViewportOrigin;
uniform vec2 uViewport;
uniform vec3 uColour;         // fog colour: rain and haze scatter the surrounding light
uniform float uFall;          // fall distance in seconds at the base speed (see RainRenderer.advanceFall)
uniform float uSpeedScale;    // current fall speed relative to FALL_SPEED
uniform vec3 uRainColour;     // rain tint at the camera times the sky brightness
uniform float uIntensity;     // 0..1
uniform float uHaze;          // extinction per block at full density
uniform float uLayerOpacity;
uniform vec3 uCloudMin;       // relative to the camera
uniform vec3 uCloudMax;
uniform float uCamY;
uniform vec2 uWorldWrap;      // camera X/Z modulo HAZE_PERIOD
uniform vec3 uWind;
uniform vec2 uWindDrift;    // distance the wind has carried the rain, wrapped at a multiple of every tile
uniform sampler2D uHeights;
uniform ivec2 uMapOffset;
uniform vec3 uCamFrac;

noperspective in vec3 vFar;
flat in vec3 vOrigin;
flat in float vFarViewZ;
layout(location = 0) out vec4 outColor;

/** Tile of the haze density field in blocks; must match RainRenderer.HAZE_PERIOD. */
const float HAZE_PERIOD = 1024.0;
const int HAZE_STEPS = 12;
const float FALL_SPEED = 26.0;
const int LAYERS = 4;
const float LAYER_RADIUS[LAYERS] = float[LAYERS](28.0, 44.0, 68.0, 104.0);
/** Layers inside this radius are tested against the precipitation height map (it reaches 64 - 16 blocks). */
const float MAP_REACH = 48.0;
const float COLUMN_SPACING = 0.5;
const float DROP_WIDTH = 0.02;
const float MIN_PIXELS = 1.5;
/** The rain column lies in the cloud's shadow, so its haze is darker than the open sky; this shows the curtains. */
const float HAZE_SHADE = 0.72;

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

// Relative rain density at a camera-relative X/Z: 64- and 21-block cells, tiled over HAZE_PERIOD so the jump of
// uWorldWrap is invisible, drifting with the wind.
float rainDensity(vec2 relXZ) {
    vec2 p = (relXZ + uWorldWrap - mod(uWindDrift, HAZE_PERIOD)) / HAZE_PERIOD;
    float n = 0.6 * tiledNoise(p * 16.0, 16) + 0.4 * tiledNoise(p * 48.0 + 0.5, 48);
    return mix(0.3, 1.4, smoothstep(0.2, 0.8, n));
}

float surfaceHeight(vec2 relXZ) {
    ivec2 texel = ivec2(floor(relXZ + uCamFrac.xz)) + uMapOffset;
    return texelFetch(uHeights, clamp(texel, ivec2(0), textureSize(uHeights, 0) - 1), 0).r;
}

bool inRain(vec3 p) {
    return p.y <= uCloudMin.y && all(greaterThanEqual(p.xz, uCloudMin.xz)) && all(lessThanEqual(p.xz, uCloudMax.xz));
}

// Opacity of the streaks on the cylinder of the given radius at camera-relative point p, distance t.
// Columns are fixed in world orientation and sheared by the wind; (s + slant * y, y + speed * time) is constant
// along a drop's path, so the pattern falls and drifts without sliding.
float layerStreaks(vec3 p, float radius, float t, int layer) {
    float columns = floor(6.2831853 * radius / COLUMN_SPACING);
    float theta = atan(p.z, p.x);
    vec2 tangent = vec2(-sin(theta), cos(theta));
    float worldY = uCamY + p.y;
    float u = (theta / 6.2831853 + 0.5) * columns + worldY * dot(uWind.xz, tangent) / (FALL_SPEED * uSpeedScale)
            / COLUMN_SPACING;
    float cell = floor(u);
    int column = int(mod(cell, columns));
    uint state = hash(uint(column) * 0x9e3779b9u ^ uint(layer) * 0x85ebca6bu);
    if (random(state) > 0.3 + 0.7 * uIntensity) {
        return 0.0;
    }
    float centre = mix(0.2, 0.8, random(state));
    float speed = FALL_SPEED * mix(0.85, 1.15, random(state));
    float period = mix(3.0, 9.0, random(state));
    float streakLength = mix(0.8, 1.6, random(state));
    float brightness = mix(0.6, 1.1, random(state));

    // Position within the column's repeating drop sequence, 0 at a drop's lowest point (its head).
    float s = fract((worldY + speed * uFall) / period + random(state)) * period;
    float x = s / streakLength;
    if (x >= 1.0) {
        return 0.0;
    }
    float along = smoothstep(0.0, 0.08, x) * (1.0 - 0.6 * x);

    // At least MIN_PIXELS wide on screen, fainter by the same factor.
    float blocksPerPixel = t / (uProj[1][1] * 0.5 * uViewport.y);
    float halfWidth = 0.5 * max(DROP_WIDTH, MIN_PIXELS * blocksPerPixel);
    float across = (u - cell - centre) * COLUMN_SPACING / halfWidth;
    float profile = max(1.0 - across * across, 0.0);
    return profile * along * brightness * (DROP_WIDTH / (2.0 * halfWidth));
}

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy) - uViewportOrigin;
    float ndcZ = texelFetch(uDepth, pixel, 0).r * 2.0 - 1.0;
    float viewZ = uProj[3][2] / (-ndcZ - uProj[2][2]);
    vec3 ray = vFar - vOrigin;
    float rayLength = length(ray);
    vec3 dir = ray / rayLength;
    float sceneDistance = rayLength * clamp(viewZ / vFarViewZ, 0.0, 1.0);
    float jitter = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));

    vec3 colour = vec3(0.0);
    float transmittance = 1.0;
    float hazeAtCamera = uHaze * rainDensity(vOrigin.xz);

    float horizontal = length(dir.xz);

    // Streak layers, near to far.
    if (horizontal > 0.05 && uLayerOpacity > 0.0) {
        for (int i = 0; i < LAYERS; i++) {
            float t = LAYER_RADIUS[i] / horizontal;
            if (t > sceneDistance) {
                break;
            }
            vec3 p = vOrigin + dir * t;
            if (!inRain(p) || (LAYER_RADIUS[i] < MAP_REACH && uCamY + p.y < surfaceHeight(p.xz))) {
                continue;
            }
            float a = uLayerOpacity * layerStreaks(p, LAYER_RADIUS[i], t, i) * min(rainDensity(p.xz), 1.0)
                    * smoothstep(0.05, 0.25, horizontal) * exp(-hazeAtCamera * t);
            a = min(a, 0.9);
            colour += transmittance * a * uRainColour;
            transmittance *= 1.0 - a;
        }
    }

    // Haze: intersect the ray with the rain column (unbounded below) and integrate the density up to the scene.
    vec3 boxMin = vec3(uCloudMin.x, -1.0e6, uCloudMin.z);
    vec3 boxMax = vec3(uCloudMax.x, uCloudMin.y, uCloudMax.z);
    vec3 safeDir = mix(dir, vec3(1.0e-6), lessThan(abs(dir), vec3(1.0e-6)));
    vec3 t0 = (boxMin - vOrigin) / safeDir;
    vec3 t1 = (boxMax - vOrigin) / safeDir;
    vec3 near = min(t0, t1);
    vec3 far = max(t0, t1);
    float enter = max(max(near.x, near.y), max(near.z, 0.0));
    float exit = min(min(far.x, far.y), min(far.z, sceneDistance));
    if (exit > enter && uHaze > 0.0) {
        float stepLength = (exit - enter) / float(HAZE_STEPS);
        float opticalDepth = 0.0;
        for (int i = 0; i < HAZE_STEPS; i++) {
            vec3 p = vOrigin + dir * (enter + (float(i) + jitter) * stepLength);
            opticalDepth += rainDensity(p.xz);
        }
        float a = 1.0 - exp(-uHaze * opticalDepth * stepLength);
        colour += transmittance * a * uColour * HAZE_SHADE;
        transmittance *= 1.0 - a;
    }

    if (transmittance > 0.999) {
        discard;
    }
    outColor = vec4(colour, 1.0 - transmittance);
}
