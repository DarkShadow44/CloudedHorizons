#version 330 core
// Minecraft's cloud colour with a gentle height ramp, so the cloud bottoms are a little darker. Stormy clouds are
// darker still where more cloud lies above them.
uniform vec3 uColour;
uniform float uStorminess; // the cloud type's storminess, 0 to 1

// Share of the light a fully stormy cloud loses where no light reaches through the cloud above, per channel: blue
// loses a little less, so the dark bottoms look slate rather than grey.
const vec3 STORM_DARKNESS = vec3(0.9, 0.88, 0.82);

in float vHeight;
flat in float vAlpha;
flat in float vLight;
out vec4 outColor;

void main() {
    float light = mix(0.88, 1.0, smoothstep(0.0, 1.0, vHeight));
    vec3 storm = 1.0 - uStorminess * STORM_DARKNESS * (1.0 - vLight);
    outColor = vec4(uColour * light * storm, vAlpha);
}
