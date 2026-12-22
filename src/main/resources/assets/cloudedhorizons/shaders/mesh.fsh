#version 330 core
// Minecraft's cloud colour, a little darker where more cloud lies above (the light through it, see mesh.comp): thin
// clouds stay white underneath, thick ones get greyer bottoms. Stormy clouds darken much more by the same light.
uniform vec3 uColour;
uniform float uStorminess; // the cloud type's storminess, 0 to 1

// Share of the light a fully stormy cloud loses where no light reaches through the cloud above, per channel: blue
// loses a little less, so the dark bottoms look slate rather than grey.
const vec3 STORM_DARKNESS = vec3(0.9, 0.88, 0.82);
// Share of the light any cloud loses at most, under SHADE_DEPTH or more of cloud above.
const float SHADE = 0.2;
// Depth of full opacity above a face, in field heights, from which it is shaded fully.
const float SHADE_DEPTH = 0.75;
// How quickly the light fades through the cloud above, per field height (mesh.comp's SHADOW_DENSITY).
const float SHADOW_DENSITY = 3.0;

flat in float vAlpha;
flat in float vLight;
out vec4 outColor;

void main() {
    // The depth back from the light, exp(-SHADOW_DENSITY * depth); smoothstep keeps thin clouds nearly unshaded.
    float depth = -log(max(vLight, 1.0 / 255.0)) / SHADOW_DENSITY;
    float light = 1.0 - SHADE * smoothstep(0.0, SHADE_DEPTH, depth);
    vec3 storm = 1.0 - uStorminess * STORM_DARKNESS * (1.0 - vLight);
    outColor = vec4(uColour * light * storm, vAlpha);
}
