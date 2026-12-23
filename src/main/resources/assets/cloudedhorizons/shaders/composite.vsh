#version 330 core
// One triangle over the whole viewport, for compositing the half-resolution translucent clouds (CloudHalfResolution).
// No vertex data: gl_VertexID 0, 1, 2 give the corners (0, 0), (2, 0) and (0, 2) in texture coordinates.

out vec2 vUv;

void main() {
    vUv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(vUv * 2.0 - 1.0, 0.0, 1.0);
}
