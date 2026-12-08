#version 330 core
// Fullscreen triangle for the rain haze and streak layers. Each vertex passes its camera-relative point on the far
// plane; for a perspective projection that point is affine in screen space, so it interpolates exactly.

uniform mat4 uProj;
uniform mat4 uView;

noperspective out vec3 vFar; // camera-relative world position on the far plane
flat out vec3 vOrigin;       // camera-relative eye position (view bobbing moves it slightly off zero)
flat out float vFarViewZ;    // view-space z of the far plane (negative)

void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2)) * 2.0 - 1.0;
    mat4 inverseView = inverse(uView);
    vec4 far = inverse(uProj) * vec4(p, 1.0, 1.0);
    far /= far.w;
    vFar = (inverseView * far).xyz;
    vOrigin = (inverseView * vec4(0.0, 0.0, 0.0, 1.0)).xyz;
    vFarViewZ = far.z;
    gl_Position = vec4(p, 0.0, 1.0);
}
