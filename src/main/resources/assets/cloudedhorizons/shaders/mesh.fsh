#version 330 core
// Minecraft's cloud colour, darkened by storminess the lower the face lies within the cloud type's height: one height,
// one colour, whatever cloud lies above it. The type's bottom is fully dark, its top white, so even a thin type gets
// a stormy bottom and a white top.
uniform vec3 uColour;
uniform float uStorminess;  // the cloud type's storminess, 0 to 1
uniform vec2 uCloudExtent;  // the type's lowest band bottom and highest band top, in level-0 voxels

// Share of the light a cloud loses per storminess at the field bottom, per channel: blue loses less, so the dark
// bottoms turn dark blue rather than grey.
const vec3 STORM_DARKNESS = vec3(1.1, 1.1, 0.9);

in float vHeight;
flat in float vAlpha;
out vec4 outColor;

void main() {
    float lit = clamp((vHeight - uCloudExtent.x) / max(uCloudExtent.y - uCloudExtent.x, 1.0), 0.0, 1.0);
    vec3 storm = max(1.0 - uStorminess * STORM_DARKNESS * (1.0 - lit), 0.0);
    outColor = vec4(uColour * storm, vAlpha);
}
