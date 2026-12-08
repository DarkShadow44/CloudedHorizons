#version 330 core
// Flat-shaded storm cloud: darker than the normal cloud colour, darkest at the base.
uniform vec3 uColour;

flat in vec3 vNormal;
in float vHeight;
layout(location = 0) out vec4 outColor;

void main() {
    float face = vNormal.y > 0.5 ? 1.0 : (vNormal.y < -0.5 ? 0.55 : 0.75);
    float ramp = mix(0.85, 1.0, vHeight);
    outColor = vec4(uColour * 0.7 * face * ramp, 1.0);
}
