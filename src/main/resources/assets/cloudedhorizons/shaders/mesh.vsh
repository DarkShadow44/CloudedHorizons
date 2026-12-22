#version 430 core
// Builds the cloud quads directly from the face buffer written by mesh.comp. Each face is 6 vertices (two triangles),
// and gl_VertexID selects the face and the corner. gl_VertexID includes the draw command's first vertex, so it also
// selects the command's range of the buffer. The face's chunk record gives its world position and voxel size.
//
// The back-to-front order of the translucent faces (see Todo.md) needs some ranges drawn in reverse. The only vertex
// attribute, aMirror, is instanced and read at the command's baseInstance, so it is a value per command: 0 draws the
// range forward, otherwise face f is drawn as aMirror - 1 - f. Entry 0 of the mirror buffer is always 0, so commands
// with baseInstance 0 are drawn forward.
//
// Positions are computed relative to the camera in field coordinates (world X and Z, Y from the bottom of the cloud
// field). The chunk origin and the camera's whole blocks are subtracted as integers, so the result stays exact far
// from the world origin; floats only hold the small offset from the camera.

layout(std430, binding = 0) readonly buffer Faces { uvec2 faces[]; };
// Per chunk: origin in blocks (x, y, z; y from the bottom of the cloud field) and voxel size in blocks.
layout(std430, binding = 1) readonly buffer Chunks { ivec4 chunks[]; };

layout(location = 0) in uint aMirror;

uniform mat4 uProj;
uniform mat4 uView;
uniform ivec3 uCameraBlock;   // camera position in field coordinates, whole blocks (floor)
uniform vec3 uCameraFraction; // and the remainder, 0..1
uniform float uFieldHeight;   // in blocks, for the height-based lighting

out float vHeight;
flat out float vAlpha;
flat out float vLight; // share of the light reaching the face through the cloud above (see mesh.comp)

// Per direction (+X, -X, +Y, -Y, +Z, -Z): normal and the two edge vectors of the face, ordered so that
// cross(U, W) = N, which makes the quad counter-clockwise when seen from outside.
const vec3 N[6] = vec3[6](vec3(1, 0, 0), vec3(-1, 0, 0), vec3(0, 1, 0), vec3(0, -1, 0), vec3(0, 0, 1), vec3(0, 0, -1));
const vec3 U[6] = vec3[6](vec3(0, 1, 0), vec3(0, 0, 1), vec3(0, 0, 1), vec3(1, 0, 0), vec3(1, 0, 0), vec3(0, 1, 0));
const vec3 W[6] = vec3[6](vec3(0, 0, 1), vec3(0, 1, 0), vec3(1, 0, 0), vec3(0, 0, 1), vec3(0, 1, 0), vec3(1, 0, 0));
// Corners of the two triangles (0, 1, 2) and (0, 2, 3) as (u, w).
const vec2 CORNERS[6] = vec2[6](vec2(0, 0), vec2(1, 0), vec2(1, 1), vec2(0, 0), vec2(1, 1), vec2(0, 1));

void main() {
    uint vertex = uint(gl_VertexID);
    uint index = vertex / 6u;
    if (aMirror != 0u) index = aMirror - 1u - index;
    uvec2 face = faces[index];
    vec3 voxel = vec3(float(face.x & 31u), float((face.x >> 10) & 255u), float((face.x >> 5) & 31u));
    ivec4 chunk = chunks[face.x >> 18];
    uint d = face.y & 7u;
    uint alpha = (face.y >> 8) & 0xffu;
    uint light = (face.y >> 16) & 0xffu;

    vec2 corner = CORNERS[vertex % 6u];
    // Faces on the positive side lie on the voxel's far plane.
    vec3 p = voxel + max(N[d], vec3(0.0)) + U[d] * corner.x + W[d] * corner.y;

    vec3 local = p * float(chunk.w);
    vHeight = (float(chunk.y) + local.y) / uFieldHeight;
    vAlpha = float(alpha) / 255.0;
    vLight = float(light) / 255.0;
    vec3 position = vec3(chunk.xyz - uCameraBlock) - uCameraFraction + local;
    gl_Position = uProj * uView * vec4(position, 1.0);
}
