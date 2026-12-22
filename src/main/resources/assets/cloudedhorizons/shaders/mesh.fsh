#version 330 core
// Minecraft's cloud colour, a little darker where more cloud lies above (the depth, see mesh.comp): thin clouds stay
// white underneath, thick ones get greyer bottoms. Stormy clouds darken much more by the light through that depth.
uniform vec3 uColour;
uniform float uStorminess; // the cloud type's storminess, 0 to 1

// Share of the light a fully stormy cloud loses where no light reaches through the cloud above, per channel: blue
// loses a little less, so the dark bottoms look slate rather than grey.
const vec3 STORM_DARKNESS = vec3(0.9, 0.88, 0.82);
// Share of the light any cloud loses at most, under SHADE_DEPTH or more of cloud above.
const float SHADE = 0.2;
// Depth of full opacity above a face, in units of 256 level-0 voxels, from which it is shaded fully.
const float SHADE_DEPTH = 0.75;
// How quickly light fades through the cloud above, per 256 level-0 voxels of full opacity.
const float SHADOW_DENSITY = 3.0;

flat in float vAlpha;
flat in float vDepth;
out vec4 outColor;

void main() {
    // smoothstep keeps thin clouds nearly unshaded.
    float light = 1.0 - SHADE * smoothstep(0.0, SHADE_DEPTH, vDepth);
    // The share of the light reaching the face through the cloud above.
    float through = exp(-SHADOW_DENSITY * vDepth);
    vec3 storm = 1.0 - uStorminess * STORM_DARKNESS * (1.0 - through);
    outColor = vec4(uColour * light * storm, vAlpha);
}
