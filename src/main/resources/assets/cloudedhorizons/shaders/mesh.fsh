#version 330 core
// Minecraft's cloud colour with a gentle height ramp, so the cloud bottoms are a little darker.
uniform vec3 uColour;

in float vHeight;
flat in float vAlpha;
out vec4 outColor;

void main() {
    float light = mix(0.88, 1.0, smoothstep(0.0, 1.0, vHeight));
    outColor = vec4(uColour * light, vAlpha);
}
