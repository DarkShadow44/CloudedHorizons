# Todo

## Chunks and LOD

Decided design, to be built in the steps below. Move each part to `Architecture.md` when it exists.

- `CloudChunk`: 32 x 32 voxel columns of one level. The chunk is the unit of meshing and drawing.
- Clipmap LOD around the camera: level L is a window of K x K chunks with cubic voxels of `8 * 2^L` blocks, so a
  chunk has `16 / 2^L` layers (for today's 128 block field). The field's thickness limits the levels: a level needs
  at least one layer. Each level's origin snaps to 2 of its own chunks, so the finer level covers exactly the inner
  K/2 x K/2 chunks; those form the hole and are not meshed.
- Default reach: 256 Minecraft chunks = 4096 blocks from the camera, with K = 16 and 3 levels. Because origins
  snap to 2 chunks, the camera can be 1 chunk off centre, so the guaranteed reach is (K/2 - 1) chunks of the
  outermost level: 1792 / 3584 / 7168 blocks for levels 0 / 1 / 2. Fade the clouds out at the render distance, not
  at the window edge. K and the level count are variables, so they can become settings.
- Debug setting: centre the levels on world 0/0 instead of the camera, so the LOD windows stand still and their
  borders and seams can be looked at from anywhere.
- Voxels: one R8 3D texture per level, sized exactly for the level, with toroidal addressing (texel = world voxel
  mod size). Moving the camera only generates the chunks that enter a level; the others stay in place. Neighbours
  across chunk borders are in the same texture; only the level's outer edge counts as empty. Chosen over a brick
  atlas because the clipmap is regular: no allocator, no chunk-to-brick table, no border cells.
- Faces stay stored 8 byte records, now with a chunk index and the position inside the chunk. The chunk buffer
  (one record per `CloudChunk`) gives each chunk's world origin and voxel size, so drawing never sees the wrap.
- One global face buffer for both lists and all levels, sized by a budget (not the worst case). Meshing is count,
  scan, write: the scan places all opaque chunk ranges first, then all translucent ones, so both lists share the
  budget. Faces past the budget are dropped and reported.
- Commands: one array of opaque and one of translucent `DrawArraysIndirectCommand`s, one record per chunk in each;
  drawing stays two `glMultiDrawArraysIndirect` calls.

Steps:

- [ ] Chunks on the current single field (level 0 only): chunk-local faces, chunk buffer, per-chunk commands,
  count/scan/write into the one face buffer with a budget and overflow report, two multi-draws.
- [ ] Levels: per-level textures with cubic voxels, snapped origins, hole chunks skipped, centred on 0/0 (the
  debug mode is the first version).
- [ ] Render distance: fade out at the render distance (default 4096 blocks).
- [ ] Follow the camera: toroidal addressing, generate only the chunks entering a level. Keep centring on 0/0 as
  a debug setting.
- [ ] Meshing over several frames, if remeshing in one frame is too slow: double-buffer the face buffer and
  commands, draw the finished set while the other is built, swap when complete.
- [ ] Frustum culling: a compute pass sets `instanceCount` to 0 for chunks outside the view.

## Later

- [ ] Tall clouds (towers): each cloud field decides how tall it is. To keep tall fields cheap, give each chunk a
  vertical extent from the cloud model's 2D shape (coverage, base and top height), and generate and mesh only up to
  it, as one indirect dispatch over (chunk, layer slab) items. Textures stay dense (memory is not the problem: 128
  layers at level 0 is 8 MB). If memory gets tight later: vertical sections in a brick atlas. Faces already hold
  up to 256 layers.
- [ ] Weighted blended order-independent transparency for the translucent cloud faces (needed, but later), as on
  `origin/main`: RGBA32F accumulation target, depth copy, composite pass. The plain unsorted alpha blending used now
  does not depend on the order because all clouds have one colour, but the 8-bit framebuffer may band the faintest
  edges.
- [ ] Test the seams between LOD levels once there are levels. The level's edge and its hole count as empty, so at a
  level border the face culling ignores the neighbouring level: check for gaps, walls showing through, and
  translucent faces stacking up into a visible line along the border.
