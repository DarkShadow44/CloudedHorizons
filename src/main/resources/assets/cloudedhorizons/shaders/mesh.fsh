#version 330 core
// Minecraft's cloud colour, darker where more cloud lies above (the depth, see mesh.comp): thin clouds stay light
// underneath, thick ones get dark bottoms. Stormy clouds darken much more by the light through that depth.
uniform vec3 uColour;
uniform float uStorminess; // the cloud type's storminess, 0 to 1

// Share of the light a fully stormy cloud loses where no light reaches through the cloud above, per channel: blue
// loses less, so the dark bottoms turn dark blue rather than grey.
const vec3 STORM_DARKNESS = vec3(1.0, 1.0, 0.8);
// Share of the light any cloud loses at most, under SHADE_DEPTH or more of cloud above.
const float SHADE = 0.2;
// Depth of full opacity above a face, in units of 256 level-0 voxels, from which it is shaded fully.
const float SHADE_DEPTH = 0.75;
// How quickly light fades through the cloud above, per 256 level-0 voxels of full opacity.
const float SHADOW_DENSITY = 16.0;

flat in float vAlpha;
flat in float vDepth;
flat in float vFaceDarkness; // share of the darkening by the face's direction (mesh.vsh)
out vec4 outColor;

void main() {
    // smoothstep keeps thin clouds nearly unshaded.
    float light = 1.0 - SHADE * vFaceDarkness * smoothstep(0.0, SHADE_DEPTH, vDepth);
    // The share of the light reaching the face through the cloud above.
    float through = exp(-SHADOW_DENSITY * vDepth);
    vec3 storm = 1.0 - uStorminess * vFaceDarkness * STORM_DARKNESS * (1.0 - through);
    outColor = vec4(uColour * light * storm, vAlpha);
}
