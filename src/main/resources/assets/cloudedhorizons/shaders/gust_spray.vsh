#version 330 core
// Preset 12: 2.3 x 2.1 block patches, size variation on CPU, only 1.1x motion stretch.
uniform mat4 uProj;
uniform mat4 uView;
uniform vec2 uViewport;
const int MAX_PATCHES = 96;
uniform vec4 uPatchPosition[MAX_PATCHES];
uniform vec4 uPatchDetail[MAX_PATCHES];

out vec2 vUV;
out vec3 vRel;
out float vViewDepth;
flat out float vOpacity;
flat out float vSeed;
flat out vec2 vBlur;

const vec2 CORNERS[6] = vec2[6](vec2(-1, -1), vec2(1, -1), vec2(1, 1),
        vec2(-1, -1), vec2(1, 1), vec2(-1, 1));

void main() {
    vec4 item = uPatchPosition[gl_InstanceID];
    vec4 detail = uPatchDetail[gl_InstanceID];
    vec3 centre = (uView * vec4(item.xyz, 1.0)).xyz;
    vec3 velocity = mat3(uView) * vec3(detail.x, 0.0, detail.y);
    // Projected motion includes expansion away from the vanishing point when heading towards the camera.
    vec2 motion = velocity.xy * max(-centre.z, 0.01) + centre.xy * velocity.z;
    vec2 along = length(motion) > 1e-5 ? normalize(motion) : vec2(1.0, 0.0);
    vec2 across = vec2(-along.y, along.x);
    float stretch = 1.0 + 0.1 * (0.35 + 0.65 * abs(velocity.x));
    vec2 halfSize = 0.5 * item.w * vec2(2.3 * stretch, 2.1);
    vec2 corner = CORNERS[gl_VertexID];
    vec2 offset = along * corner.x * halfSize.x + across * corner.y * halfSize.y;
    vec3 viewPoint = centre + vec3(offset, 0.0);
    vUV = corner;
    vRel = item.xyz + transpose(mat3(uView)) * vec3(offset, 0.0);
    vViewDepth = -viewPoint.z;
    vOpacity = detail.z * smoothstep(0.4, 2.8, -centre.z);
    vSeed = detail.w;
    // HTML blur .75 * pixelsPerBlock * .14, capped at 28 pixels. Convert to local texture coordinates.
    float pixelsPerBlock = 0.5 * uViewport.y * uProj[1][1] / max(-centre.z, 0.1);
    float blurWorld = min(0.105, 28.0 / max(pixelsPerBlock, 0.001));
    vBlur = blurWorld / halfSize;
    gl_Position = centre.z < -0.18 ? uProj * vec4(viewPoint, 1.0) : vec4(2.0, 2.0, 2.0, 1.0);
}
