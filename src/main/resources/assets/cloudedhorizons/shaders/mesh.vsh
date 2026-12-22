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
//
// Moving regions: a region's field lies at whole voxels of each level (CloudRegionBuffer), and the voxels are remeshed
// once per tick. Each face is shifted by its region's displacement for its level, how far the region has moved
// beyond where its field lies (under a voxel, plus the motion since the last remesh), so it glides smoothly.

layout(std430, binding = 0) readonly buffer Faces { uvec2 faces[]; };
// Per chunk: origin in blocks (x, y, z; y from the bottom of the cloud field) and voxel size in blocks.
layout(std430, binding = 1) readonly buffer Chunks { ivec4 chunks[]; };
// Per level and region (level * 256 + region): the displacement (x, z) in blocks, written each frame
// (CloudMesh.writeDisplacements). Region 255, none, is always 0.
layout(std430, binding = 2) readonly buffer Displacements { vec2 displacements[]; };

layout(location = 0) in uint aMirror;

uniform mat4 uProj;
uniform mat4 uView;
uniform ivec3 uCameraBlock;   // camera position in field coordinates, whole blocks (floor)
uniform vec3 uCameraFraction; // and the remainder, 0..1

flat out float vAlpha;
flat out float vDepth; // opacity above the face, in units of 256 level-0 voxels (see mesh.comp)
out float vHeight;     // height above the field bottom, in level-0 voxels
flat out float vFaceDarkness; // share of the darkening the face gets, by its direction (see FACE_DARKNESS)

// Per direction (+X, -X, +Y, -Y, +Z, -Z): normal and the two edge vectors of the face, ordered so that
// cross(U, W) = N, which makes the quad counter-clockwise when seen from outside.
const vec3 N[6] = vec3[6](vec3(1, 0, 0), vec3(-1, 0, 0), vec3(0, 1, 0), vec3(0, -1, 0), vec3(0, 0, 1), vec3(0, 0, -1));
const vec3 U[6] = vec3[6](vec3(0, 1, 0), vec3(0, 0, 1), vec3(0, 0, 1), vec3(1, 0, 0), vec3(1, 0, 0), vec3(0, 1, 0));
const vec3 W[6] = vec3[6](vec3(0, 0, 1), vec3(0, 1, 0), vec3(1, 0, 0), vec3(0, 0, 1), vec3(0, 1, 0), vec3(1, 0, 0));
// Share of the darkening (mesh.fsh) each direction gets: tops and bottoms fully, sides less, so the voxel steps
// of an uneven underside show as lighter edges instead of one flat tone.
const float FACE_DARKNESS[6] = float[6](0.7, 0.7, 1.0, 1.0, 0.7, 0.7);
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
    uint depth = (face.y >> 16) & 0xffu;
    uint region = face.y >> 24;
    // The level from the voxel size: 8 << level blocks.
    int level = findLSB(chunk.w) - 3;
    vec2 displacement = displacements[level * 256 + int(region)];

    vec2 corner = CORNERS[vertex % 6u];
    // Faces on the positive side lie on the voxel's far plane.
    vec3 p = voxel + max(N[d], vec3(0.0)) + U[d] * corner.x + W[d] * corner.y;

    vec3 local = p * float(chunk.w);
    // Level-0 voxels are 8 blocks.
    vHeight = (float(chunk.y) + local.y) / 8.0;
    vFaceDarkness = FACE_DARKNESS[d];
    vAlpha = float(alpha) / 255.0;
    vDepth = float(depth) / 255.0;
    vec3 position = vec3(chunk.xyz - uCameraBlock) - uCameraFraction + local;
    position.xz += displacement;
    gl_Position = uProj * uView * vec4(position, 1.0);
}
