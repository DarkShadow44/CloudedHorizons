#version 330 core
// Minecraft's cloud colour, darker the further the face lies below the top of the cloud type's highest band: thin
// clouds stay white underneath, the low parts of tall ones get dark bottoms, whether or not cloud lies right above
// them. Stormy clouds darken much more by the light left at that depth. The low cloud around and between tall shapes
// is then dark too, so the tall shapes stand out instead of merging with it.
uniform vec3 uColour;
uniform float uStorminess; // the cloud type's storminess, 0 to 1
uniform float uCloudTop;   // top of the type's highest band, in level-0 voxels above the field bottom

// Share of the light a fully stormy cloud loses where no light is left, per channel: blue loses less, so the dark
// bottoms turn dark blue rather than grey.
const vec3 STORM_DARKNESS = vec3(1.0, 1.0, 0.8);
// Share of the light any cloud loses at most, at SHADE_DEPTH or more below the top.
const float SHADE = 0.2;
// Depth below the top, in units of 256 level-0 voxels, from which a face is shaded fully.
const float SHADE_DEPTH = 0.75;
// How quickly the light fades below the top, per 256 level-0 voxels.
const float SHADOW_DENSITY = 2.0;

flat in float vAlpha;
in float vHeight;
flat in float vFaceDarkness; // share of the darkening by the face's direction (mesh.vsh)
out vec4 outColor;

void main() {
    float depth = max(uCloudTop - vHeight, 0.0) / 256.0;
    // smoothstep keeps thin clouds nearly unshaded.
    float light = 1.0 - SHADE * vFaceDarkness * smoothstep(0.0, SHADE_DEPTH, depth);
    // The share of the light left at that depth.
    float through = exp(-SHADOW_DENSITY * depth);
    vec3 storm = 1.0 - uStorminess * vFaceDarkness * STORM_DARKNESS * (1.0 - through);
    outColor = vec4(uColour * light * storm, vAlpha);
}
