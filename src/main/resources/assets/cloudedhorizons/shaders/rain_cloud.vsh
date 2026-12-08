#version 330 core
// The placeholder rain cloud box: 36 vertices from gl_VertexID, no vertex attributes.

uniform mat4 uProj;
uniform mat4 uView;
uniform vec3 uMin; // box corners relative to the camera
uniform vec3 uMax;

flat out vec3 vNormal;
out float vHeight;

// Same face tables as mesh.vsh: cross(U, W) = N, so every quad is counter-clockwise from outside.
const vec3 N[6] = vec3[6](vec3(1, 0, 0), vec3(-1, 0, 0), vec3(0, 1, 0), vec3(0, -1, 0), vec3(0, 0, 1), vec3(0, 0, -1));
const vec3 U[6] = vec3[6](vec3(0, 1, 0), vec3(0, 0, 1), vec3(0, 0, 1), vec3(1, 0, 0), vec3(1, 0, 0), vec3(0, 1, 0));
const vec3 W[6] = vec3[6](vec3(0, 0, 1), vec3(0, 1, 0), vec3(1, 0, 0), vec3(0, 0, 1), vec3(0, 1, 0), vec3(1, 0, 0));
const vec2 CORNERS[6] = vec2[6](vec2(0, 0), vec2(1, 0), vec2(1, 1), vec2(0, 0), vec2(1, 1), vec2(0, 1));

void main() {
    int d = gl_VertexID / 6;
    vec2 corner = CORNERS[gl_VertexID % 6];
    vec3 unit = max(N[d], vec3(0.0)) + U[d] * corner.x + W[d] * corner.y;
    vNormal = N[d];
    vHeight = unit.y;
    gl_Position = uProj * uView * vec4(mix(uMin, uMax, unit), 1.0);
}
