#version 330 core
// Rain beyond the particle drops, as one fullscreen pass over the scene depth:
// - Near streaks (after the Voxel plains sandbox): NEAR_SHELLS thin cylinders around the eye, 0.35 to 11.6 blocks,
//   densely covered with short motion-blurred streaks, brightened towards the fog colour. They carry most of the
//   feeling of heavy rain right in front of the camera.
// - Streak layers: LAYERS vertical cylinders around the camera, each covered with procedural falling streaks in
//   world-fixed columns. They give distant rain its mass, independent of the particle count.
// - Haze: extinction inside the rain column (the cloud's footprint below its base), integrated along the view ray up
//   to the scene depth. A drifting 2D density makes it uneven, so from outside the column it shows as curtains.
//   Only rain columns have haze (far precipitation map).
//   Inside, falling 3D sheets (after the sandbox) make the veil visibly move down with the rain.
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
uniform float uNearStreaks;   // fraction of near streak slots with a drop, 0.9 in a storm
uniform float uTime;          // seconds, wrapped hourly: near streaks and sheets fall at fixed speeds
uniform vec3 uCloudMin;       // relative to the camera
uniform vec3 uCloudMax;
uniform float uCamY;
uniform vec2 uWorldWrap;      // camera X/Z modulo HAZE_PERIOD
uniform vec3 uWind;
uniform vec2 uWindDrift;    // distance the wind has carried the rain, wrapped at a multiple of every tile
uniform sampler2D uHeights;
uniform ivec2 uMapOffset;
uniform vec3 uCamFrac;
uniform sampler2D uPrecipitation; // per-column precipitation weights, same area as uHeights
uniform sampler2D uFarPrecipitation; // the same weights in FAR_CELL-block cells, beyond the height map
uniform vec2 uFarOffset;      // camera X/Z relative to the far map's origin, in blocks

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
/** Share of the biome rain tint; the rest is brightened fog colour. Same in rain.fsh/splash.fsh/rain_screen.fsh. */
const float BIOME_TINT = 0.25;
const int NEAR_SHELLS = 11;
/** The innermost shells (0.35 and 0.5 blocks, the widened out-of-focus drops) are skipped; was 0 in the sandbox. */
const int FIRST_NEAR_SHELL = 2;
/**
 * uSpeedScale at intensity 1. The near streaks and sheets always use their storm wind slant: at lower intensities
 * the slower base fall gave a steep slant whose perspective made the streaks converge behind the camera.
 */
const float SANDBOX_SPEED_SCALE = 1.2;
/** Falling haze sheets: cells per HAZE_PERIOD across (about 0.9 per block), fall speed in blocks per second. */
const int SHEET_CELLS = 896;
const float SHEET_FALL = 8.0;
/** Cell size of the far precipitation map in blocks; must match RainRenderer.FAR_CELL. */
const float FAR_CELL = 8.0;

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

float lattice3(ivec3 c) {
    c.xz = (c.xz % SHEET_CELLS + SHEET_CELLS) % SHEET_CELLS;
    return float(hash(uint(c.x) * 0x8da6b343u ^ uint(c.y) * 0xcb1ab31fu ^ uint(c.z) * 0xd8163841u) >> 8)
            * (1.0 / 16777216.0);
}

// Value noise tiled over SHEET_CELLS in x and z.
float sheetNoise(vec3 p) {
    vec3 cell = floor(p);
    vec3 f = p - cell;
    f = f * f * (3.0 - 2.0 * f);
    ivec3 c = ivec3(cell);
    return mix(mix(mix(lattice3(c), lattice3(c + ivec3(1, 0, 0)), f.x),
                    mix(lattice3(c + ivec3(0, 1, 0)), lattice3(c + ivec3(1, 1, 0)), f.x), f.y),
            mix(mix(lattice3(c + ivec3(0, 0, 1)), lattice3(c + ivec3(1, 0, 1)), f.x),
                    mix(lattice3(c + ivec3(0, 1, 1)), lattice3(c + ivec3(1, 1, 1)), f.x), f.y), f.z);
}

// Haze density factor 0.55..1.45 (mean 1): sheets falling at SHEET_FALL, sheared and carried by the wind.
float rainSheets(vec3 p, vec2 slant) {
    vec2 xz = (p.xz + uWorldWrap + slant * p.y - mod(uWindDrift, HAZE_PERIOD)) * (float(SHEET_CELLS) / HAZE_PERIOD);
    float y = (uCamY + p.y + uTime * SHEET_FALL) * 0.12;
    return 0.55 + 0.9 * sheetNoise(vec3(xz.x, y, xz.y));
}

float surfaceHeight(vec2 relXZ) {
    ivec2 texel = ivec2(floor(relXZ + uCamFrac.xz)) + uMapOffset;
    return texelFetch(uHeights, clamp(texel, ivec2(0), textureSize(uHeights, 0) - 1), 0).r;
}

/** Rain share of the column: R of RainRenderer's precipitation map (R rain, G snow, B sand), blended at borders. */
float rainWeight(vec2 relXZ) {
    vec2 size = vec2(textureSize(uPrecipitation, 0));
    return texture(uPrecipitation, (relXZ + uCamFrac.xz + vec2(uMapOffset)) / size).r;
}

/** Rain share from the coarse far map, for the haze, which reaches beyond the height map. */
float farRainWeight(vec2 relXZ) {
    vec2 size = vec2(textureSize(uFarPrecipitation, 0)) * FAR_CELL;
    return texture(uFarPrecipitation, (relXZ + uFarOffset) / size).r;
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

// Opacity of the near streaks on the shell of the given radius at camera-relative point p, after the sandbox's
// streak(). Columns are cells of the angle around the camera, sheared by the wind; each column repeats drops with
// its own speed and period, and a drop exists where its random value is below uNearStreaks. Width is at least 0.6
// pixel, fainter by the same factor; the nearest shells (nearK) are widened as out-of-focus drops.
float nearStreak(vec3 p, float radius, int shell, float nearK, float blocksPerPixel, vec2 slant) {
    float cell = 0.07 + 0.022 * radius;
    vec2 d = p.xz + slant * p.y;
    float columns = floor(6.2831853 * radius / cell);
    float q = (atan(d.y, d.x) / 6.2831853 + 0.5) * columns;
    float id = floor(q);
    uint state = hash(uint(id) * 0x9e3779b9u ^ uint(shell) * 0x85ebca6bu ^ 0x5bd1e995u);
    float c1 = random(state);
    float c2 = random(state);
    float big = step(0.9, random(state));
    float speed = mix(7.0, 9.5, c1) + 1.5 * big;
    float period = mix(0.7, 1.8, c2);
    float y = uCamY + p.y + uTime * speed + 91.7 * c1;
    float k = floor(y / period);
    float v = y - k * period;
    uint drop = hash(uint(int(k)) * 0x27d4eb2du ^ state);
    if (random(drop) > uNearStreaks) {
        return 0.0;
    }
    float r2 = random(drop);
    float r3 = random(drop);
    float r4 = random(drop);
    // About one frame of motion blur; longer when the wind slants the rain.
    float streakLength = (0.14 + 0.3 * r2) * (1.0 + 0.6 * big) * (1.0 + 0.5 * length(slant));
    float s = (v - r3 * max(period - streakLength, 0.0)) / streakLength;
    if (s <= 0.0 || s >= 1.0) {
        return 0.0;
    }
    float body = smoothstep(0.0, 0.12, s) * pow(1.0 - s, 1.2);
    float width = (0.0025 + 0.0012 * radius) * (0.6 + 0.8 * r2) * (1.0 + big) * mix(1.0, 8.0, nearK);
    float drawn = max(width, 0.6 * blocksPerPixel);
    float across = (q - id - (0.15 + 0.7 * r4)) * cell / drawn;
    return exp(-2.0 * across * across) * (width / drawn) * body * (0.5 + 0.5 * r2 + 0.4 * big);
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
    // Rain is mostly brightened fog colour (after the sandbox), with a hint of the biome tint.
    vec3 rainColour = mix(min(1.5 * uColour + 0.05, vec3(1.0)), uRainColour, BIOME_TINT);
    float transmittance = 1.0;
    float hazeAtCamera = uHaze * rainDensity(vOrigin.xz) * farRainWeight(vOrigin.xz);

    float horizontal = length(dir.xz);
    // Horizontal drift per block of fall of the near streaks and sheets, the same at every intensity.
    vec2 slant = uWind.xz / (FALL_SPEED * SANDBOX_SPEED_SCALE);

    // Near streaks, nearest of all, composited first.
    if (uNearStreaks > 0.0) {
        float glow = 0.0;
        float pixelScale = 1.0 / (uProj[1][1] * 0.5 * uViewport.y);
        for (int i = FIRST_NEAR_SHELL; i < NEAR_SHELLS; i++) {
            float radius = 0.35 * pow(1.42, float(i));
            float t = radius / max(horizontal, 1.0e-3);
            if (t > sceneDistance) {
                break;
            }
            vec3 p = vOrigin + dir * t;
            if (!inRain(p) || uCamY + p.y < surfaceHeight(p.xz)) {
                continue;
            }
            float nearK = i < 1 ? 1.0 : i < 2 ? 0.5 : 0.0;
            float fade = 1.0 - smoothstep(1.5 * radius + 1.0, 3.0 * radius + 3.0, abs(p.y - vOrigin.y));
            // Close drops sweep across a steep view far too fast: fade the shells within a few blocks when looking
            // up or down, so overhead rain comes from the slower, farther shells.
            fade *= mix(smoothstep(0.2, 0.6, horizontal), 1.0, smoothstep(1.0, 4.0, radius));
            glow += nearStreak(p, radius, i, nearK, t * pixelScale, slant) * fade * (1.0 - 0.045 * float(i))
                    * mix(1.0, 0.3, nearK) * rainWeight(p.xz);
        }
        float a = clamp(0.55 * glow, 0.0, 0.85);
        colour += a * rainColour;
        transmittance *= 1.0 - a;
    }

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
            // Beyond the map the precipitation type is unknown; the far layers still ignore it.
            if (LAYER_RADIUS[i] < MAP_REACH) {
                a *= rainWeight(p.xz);
            }
            a = min(a, 0.9);
            colour += transmittance * a * rainColour;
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
            opticalDepth += rainDensity(p.xz) * rainSheets(p, slant) * farRainWeight(p.xz);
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
