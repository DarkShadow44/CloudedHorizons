#version 430 core
// Builds the cloud quads directly from the face buffer written by mesh.comp, without vertex attributes: gl_VertexID
// selects the face and the corner. The face's chunk record gives its world position and voxel size.
//
// Opaque faces are 6 vertices (two triangles) each. gl_VertexID includes the draw command's first vertex, so it also
// selects the command's range of the buffer. Translucent faces (uListed) are drawn in the order of the face list
// (face_list.comp), with 4 vertices each: an index buffer makes the two triangles, and gl_VertexID includes the
// command's base vertex.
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
// Per level and region (level * 256 + region), written each frame (CloudLodLevel.writeFaceRegions). Region 255, none,
// is always 0.
struct Region {
    vec2 displacement; // (x, z) in blocks
    vec2 extent;       // its cloud type's lowest band bottom and highest band top, in level-0 voxels
    vec2 storm;        // its cloud type's storminess (x), 0 to 1
};
layout(std430, binding = 2) readonly buffer Regions { Region regions[]; };

// The visible translucent faces, back to front, as indices into the faces (face_list.comp or face_cull.comp).
layout(std430, binding = 3) readonly buffer FaceList { uint faceList[]; };

uniform bool uListed; // draw the faces of the list
uniform mat4 uProj;
uniform mat4 uView;
uniform ivec3 uCameraBlock;   // camera position in field coordinates, whole blocks (floor)
uniform vec3 uCameraFraction; // and the remainder, 0..1

flat out float vAlpha;
out float vHeight;     // height above the field bottom, in level-0 voxels
flat out vec3 vShade;  // the region's extent (x, y) and storminess (z)

// Per direction (+X, -X, +Y, -Y, +Z, -Z): normal and the two edge vectors of the face, ordered so that
// cross(U, W) = N, which makes the quad counter-clockwise when seen from outside.
const vec3 N[6] = vec3[6](vec3(1, 0, 0), vec3(-1, 0, 0), vec3(0, 1, 0), vec3(0, -1, 0), vec3(0, 0, 1), vec3(0, 0, -1));
const vec3 U[6] = vec3[6](vec3(0, 1, 0), vec3(0, 0, 1), vec3(0, 0, 1), vec3(1, 0, 0), vec3(1, 0, 0), vec3(0, 1, 0));
const vec3 W[6] = vec3[6](vec3(0, 0, 1), vec3(0, 1, 0), vec3(1, 0, 0), vec3(0, 0, 1), vec3(0, 1, 0), vec3(1, 0, 0));
// Corners as (u, w), and which of them the two triangles take; like CloudMesh.createIndices.
const vec2 CORNERS[4] = vec2[4](vec2(0, 0), vec2(1, 0), vec2(1, 1), vec2(0, 1));
const uint TRIANGLES[6] = uint[6](0u, 1u, 2u, 0u, 2u, 3u);

void main() {
    uint vertex = uint(gl_VertexID);
    uint index = uListed ? faceList[vertex / 4u] : vertex / 6u;
    uvec2 face = faces[index];
    vec3 voxel = vec3(float(face.x & 31u), float((face.x >> 10) & 255u), float((face.x >> 5) & 31u));
    ivec4 chunk = chunks[face.x >> 18];
    uint d = face.y & 7u;
    uint alpha = (face.y >> 8) & 0xffu;
    uint regionIndex = face.y >> 24;
    // The level from the voxel size: 8 << level blocks.
    int level = findLSB(chunk.w) - 3;
    Region region = regions[level * 256 + int(regionIndex)];
    vShade = vec3(region.extent, region.storm.x);

    vec2 corner = CORNERS[uListed ? vertex % 4u : TRIANGLES[vertex % 6u]];
    // Faces on the positive side lie on the voxel's far plane.
    vec3 p = voxel + max(N[d], vec3(0.0)) + U[d] * corner.x + W[d] * corner.y;

    vec3 local = p * float(chunk.w);
    // Level-0 voxels are 8 blocks.
    vHeight = (float(chunk.y) + local.y) / 8.0;
    vAlpha = float(alpha) / 255.0;
    vec3 position = vec3(chunk.xyz - uCameraBlock) - uCameraFraction + local;
    position.xz += region.displacement;
    gl_Position = uProj * uView * vec4(position, 1.0);
}
