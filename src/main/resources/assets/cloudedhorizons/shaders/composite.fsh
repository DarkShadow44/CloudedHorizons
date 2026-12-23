#version 330 core
// Composites the half-resolution translucent clouds (CloudHalfResolution): their colour is premultiplied by their
// coverage, so it is blended with (ONE, ONE_MINUS_SRC_ALPHA). Linear filtering scales it up.

uniform sampler2D uClouds;

in vec2 vUv;
out vec4 outColor;

void main() {
    outColor = texture(uClouds, vUv);
}
