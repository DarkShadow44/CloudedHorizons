#version 330 core
// Temporary torch fog: every torch spawns a wide, low layer of ground fog with jagged edges. The fog is raymarched
// along the view ray up to the scene depth. It absorbs what lies behind it, is lit by a dim ambient (day/night) and by
// the torches, whose light is itself absorbed by the fog on its way, so a torch only lights a few blocks around it.
#define MAX_LIGHTS 16
#define STEPS 48

uniform sampler2D uSceneDepth;
uniform ivec2 uViewportOrigin;
uniform ivec2 uViewportSize;
uniform int uLightCount;
// xyz: flame position relative to the render position, w: per-torch random seed.
uniform vec4 uLights[MAX_LIGHTS];
// Ground height under each torch (top of the first solid block below it), relative to the render position.
uniform float uGround[MAX_LIGHTS];
// Render position, wrapped, so the noise stays fixed in the world while the camera moves.
uniform vec3 uNoiseOrigin;
uniform float uTime;
// Torch light colour times power.
uniform vec3 uLightColour;
// Light the fog receives from the sky (fog colour scaled by daylight and sky exposure).
uniform vec3 uAmbient;
flat in mat4 vInvViewProj;
out vec4 outColor;

// Horizontal radius of one torch's fog patch, in blocks; the noise pushes the outline in and out by up to EDGE_NOISE.
const float RADIUS = 20.0;
const float EDGE_NOISE = 8.0;
// Fog depth above the ground; the noise varies the top between 0.3x and 1.7x of it.
const float THICKNESS = 2.5;
// Fog below the ground level, so it also fills small dips.
const float BELOW = 2.0;
// Width of the density ramps at the outline and the top; small values make crisp, jagged edges.
const float EDGE_SOFTNESS = 1.2;
const float TOP_SOFTNESS = 0.35;
// Extinction per block inside the fog: visibility (5% transmittance) of about 3 / SIGMA = 12 blocks.
const float SIGMA = 0.25;
// Softens the 1/r^2 light falloff at the flame, in blocks^2.
const float CORE = 0.5;

float hash(vec3 p) {
    p = fract(p * 0.3183099 + 0.1);
    p *= 17.0;
    return fract(p.x * p.y * p.z * (p.x + p.y + p.z));
}

float valueNoise(vec3 p) {
    vec3 i = floor(p);
    vec3 f = fract(p);
    f = f * f * (3.0 - 2.0 * f);
    return mix(
            mix(mix(hash(i), hash(i + vec3(1, 0, 0)), f.x),
                mix(hash(i + vec3(0, 1, 0)), hash(i + vec3(1, 1, 0)), f.x), f.y),
            mix(mix(hash(i + vec3(0, 0, 1)), hash(i + vec3(1, 0, 1)), f.x),
                mix(hash(i + vec3(0, 1, 1)), hash(i + vec3(1, 1, 1)), f.x), f.y),
            f.z);
}

// Slowly drifting billows inside the fog, about [0, 1].
float billows(vec3 p) {
    vec3 q = p * 0.12 + vec3(0.06, 0.0, 0.04) * uTime;
    return 0.6 * valueNoise(q) + 0.3 * valueNoise(q * 2.7 + 11.0) + 0.1 * valueNoise(q * 6.1 + 23.0);
}

// Horizontal noise for the ragged edges: high-frequency octaves weigh a lot, so the outline and top are jagged.
// The third coordinate is time, so the edges creep slowly.
float jagged(vec2 xz, float frequency) {
    vec3 q = vec3(xz * frequency, uTime * 0.03);
    return 0.45 * valueNoise(q) + 0.3 * valueNoise(q * 2.3 + 5.0) + 0.25 * valueNoise(q * 5.3 + 17.0);
}

vec3 unproject(vec2 ndc, float z) {
    vec4 p = vInvViewProj * vec4(ndc, z, 1.0);
    return p.xyz / p.w;
}

// Ray against an axis-aligned box; returns the entry and exit distances (entry > exit when missed).
vec2 intersectBox(vec3 origin, vec3 invDir, vec3 boxMin, vec3 boxMax) {
    vec3 a = (boxMin - origin) * invDir;
    vec3 b = (boxMax - origin) * invDir;
    vec3 tNear = min(a, b);
    vec3 tFar = max(a, b);
    return vec2(max(max(tNear.x, tNear.y), tNear.z), min(min(tFar.x, tFar.y), tFar.z));
}

void main() {
    ivec2 pixel = ivec2(gl_FragCoord.xy) - uViewportOrigin;
    float depth = texelFetch(uSceneDepth, pixel, 0).r;
    vec2 ndc = (vec2(pixel) + 0.5) / vec2(uViewportSize) * 2.0 - 1.0;
    // The camera is not exactly at the render position (view bobbing, third person), so start on the near plane.
    vec3 origin = unproject(ndc, -1.0);
    vec3 dir = normalize(unproject(ndc, 1.0) - origin);
    float len = 1e6;
    if (depth < 1.0) {
        len = distance(unproject(ndc, depth * 2.0 - 1.0), origin);
    }

    // March only over the part of the ray that passes through some patch's bounding box.
    // Nudge axis-parallel components so the slab test never computes 0 * inf.
    vec3 invDir = 1.0 / mix(dir, vec3(1e-6), lessThan(abs(dir), vec3(1e-6)));
    float outer = RADIUS + EDGE_NOISE;
    float tMin = 1e6;
    float tMax = 0.0;
    for (int i = 0; i < uLightCount; i++) {
        vec3 c = vec3(uLights[i].x, uGround[i], uLights[i].z);
        vec2 hit = intersectBox(
                origin, invDir, c - vec3(outer, BELOW, outer), c + vec3(outer, THICKNESS * 1.7, outer));
        if (hit.x < hit.y) {
            tMin = min(tMin, hit.x);
            tMax = max(tMax, hit.y);
        }
    }
    tMin = max(tMin, 0.0);
    tMax = min(tMax, len);
    if (tMax <= tMin) {
        discard;
    }

    float dt = (tMax - tMin) / float(STEPS);
    // Per-pixel jitter (interleaved gradient noise) turns step banding into fine noise.
    float jitter = fract(52.9829189 * fract(dot(gl_FragCoord.xy, vec2(0.06711056, 0.00583715))));
    float transmittance = 1.0;
    vec3 light = vec3(0.0);
    for (int s = 0; s < STEPS; s++) {
        vec3 p = origin + dir * (tMin + (float(s) + jitter) * dt);
        vec3 world = p + uNoiseOrigin;
        float outline = (jagged(world.xz, 0.12) - 0.5) * 2.0 * EDGE_NOISE;
        float top = THICKNESS * (0.3 + 1.4 * jagged(world.xz + 71.0, 0.3));
        float density = 0.0;
        vec3 radiance = uAmbient;
        for (int i = 0; i < uLightCount; i++) {
            vec3 toLight = uLights[i].xyz - p;
            // Patch shape: a flat disc on the ground with a noisy outline and a noisy top.
            float height = p.y - uGround[i];
            float edge = RADIUS + outline;
            density += (1.0 - smoothstep(edge - EDGE_SOFTNESS, edge, length(toLight.xz)))
                    * (1.0 - smoothstep(top - TOP_SOFTNESS, top, height))
                    * smoothstep(-BELOW, 1.0 - BELOW, height);
            float d2 = dot(toLight, toLight);
            float seed = uLights[i].w;
            float flicker = 0.85 + 0.15 * sin(uTime * 7.3 + seed) * sin(uTime * 2.9 + seed * 1.7);
            // The fog between the point and the flame absorbs the torch light too.
            radiance += uLightColour * flicker * exp(-SIGMA * sqrt(d2)) / (d2 + CORE);
        }
        if (density <= 0.0) {
            continue;
        }
        float sigma = SIGMA * min(density, 1.0) * (0.55 + 0.9 * billows(world));
        float stepTransmittance = exp(-sigma * dt);
        light += transmittance * (1.0 - stepTransmittance) * radiance;
        transmittance *= stepTransmittance;
        if (transmittance < 0.01) {
            break;
        }
    }
    // Premultiplied: scene * transmittance + fog light.
    outColor = vec4(light, 1.0 - transmittance);
}
