#version 330 core
// Fullscreen triangle that also inverts the view-projection once per vertex instead of once per pixel.
uniform mat4 uProj;
uniform mat4 uView;
flat out mat4 vInvViewProj;

void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
    vInvViewProj = inverse(uProj * uView);
}
