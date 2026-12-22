# Todo

## Chunks and LOD

Decided design, to be built in the steps below. Move each part to `Architecture.md` when it exists.

- `CloudChunk`: 32 x 32 voxel columns of one level. The chunk is the unit of meshing and drawing.
- Clipmap LOD around the camera: level L is a window of K x K chunks with cubic voxels of `8 * 2^L` blocks, so a
  chunk has `32 / 2^L` layers (for today's 256 block field). The field's thickness limits the levels: a level needs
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
- Commands: one array of opaque `DrawArraysIndirectCommand`s, one record per chunk; the translucent ones become one
  per row (see Transparency); drawing stays two `glMultiDrawArraysIndirect` calls.

Steps:

- [ ] Chunks on the current single field (level 0 only): chunk-local faces, chunk buffer, per-chunk commands,
  count/scan/write into the one face buffer with a budget and overflow report, two multi-draws.
- [x] Levels, first version: per-level textures with cubic voxels, centred on 0/0, the hole skipped per voxel
  (`uHole`), all levels in one mesh, the coarsest drawn first. K = 8 chunks per level (256 x 256 columns), 3 levels
  for a 4096-block reach. The translucent order across levels only holds while the camera is inside level 0.
- [x] Level size (chunks per level, K) as a setting with a slider (`clouds.lodSize`, 4..32); the shaders get the size
  as a define.
- [ ] Snapped origins (follow the camera, see below).
- [x] Cloud region (`CloudRegion`, X/Z rectangle in units, size in the config): hard cut at its edge, only the voxels
  inside are generated, interpolated and meshed, the level count follows from it.
- [x] Fade out towards the region's edge (`clouds.dropOff`, global, in units), instead of the hard cut.
- [ ] Skip the hole in generation and interpolation too (today only the mesher skips it).
- [ ] Update budget: not every chunk every tick. Per tick, regenerate and remesh at most N chunks: chunks entering a
  window first, then the ones with the oldest morph time near the camera; far levels less often. While morphing,
  each chunk then advances in larger, rarer steps; neighbours briefly at different morph times can show a small
  step at their border until both are updated.
- [ ] Follow the camera: toroidal addressing, generate only the chunks entering a level. Keep centring on 0/0 as
  a debug setting.
- [ ] Meshing over several frames, if remeshing in one frame is too slow: double-buffer the face buffer and
  commands, draw the finished set while the other is built, swap when complete.
- [ ] Frustum culling: a compute pass sets `instanceCount` to 0 for chunks outside the view.

## Clouds and priorities

Decided design (2026-12-21). Several clouds can be in the world; they merge at generation, so meshing and drawing
only ever see one continuous grid per level and there are no seams between clouds.

- The chunk grid is world-global: chunk (cx, cz) of a level always covers the same world area, so a chunk's voxels
  are a pure function of seed, morph time, world position and the clouds there. Only the window of chunks that exist
  follows the camera (see Chunks and LOD).
- A cloud: a `CloudRegion` (X/Z rectangle in units) with a `CloudType` and a priority.
- The type is decided per column first, then generated (not a loop over all regions per voxel). Regions are X/Z
  rectangles, so the type only depends on the column:
  1. Resolve pass (2D, per level, only when regions change): one invocation per column goes through the regions by
     priority and writes a type map (e.g. `RGBA8UI`, 256 KB per level at the default size): primary type, secondary
     type and the blend weight; a "no cloud" value outside all regions. The region list and the priority logic live
     only here.
  2. `generate.comp` reads its column's entry. Inside a region the weight is 1: exactly one type's noise, as today.
     Only in the drop-off strip between two regions it evaluates both types and mixes their summed noise, so shapes
     reshape into each other instead of cross-fading. Where three regions meet, the resolve pass keeps the two
     strongest.
- Drop-off: a global distance (config, in units, default 32) inside a region's edge, over which it blends linearly
  into what is below it: `w = clamp(distance to the edge / dropOff, 0, 1)`, `v = mix(below, value, w)`. Below is the
  next region, or, if there is none, the type's own minimum (sum of `offset - |multiplier|` over its layers), so a
  region alone fades out to empty sky at its edge: mixing with a constant, no second type. This replaces today's hard
  cut at the region's edge. The mesher's `uRegion` test stays: the textures are only written inside the generated
  area, so it bounds the valid data (later the per-chunk active mask), no longer the cloud's edge. Until the resolve
  pass exists, the fade gets the region's rectangle in units as a uniform in `generate.comp`.
- Cutoff in the noise: each type has its own cutoff, so `generate.comp` stores `noise - cutoff` and interpolate.comp
  compares against 0. Softness stays global.
- Cloud types go to the shader as storage buffers (std430, only `vec4`/`ivec4` fields): one shared array of noise
  layers and one array of types, each type pointing at its range of layers (so no fixed `MAX_NOISE_LAYERS`). Written
  only when a type changes; morphing only changes `uTime`. The regions themselves only go to the resolve pass.
- Cost (estimated): only generation pays, a strip voxel costs the layers of both types; interpolation, meshing and
  drawing see only the noise. Columns in strips: one region 0 %, two 1024 x 1024 regions side by side ~1.6 %, a grid
  of 256 x 256 regions ~25 %, 128 x 128 ~50 %, regions as small as the drop-off ~100 % (at most 2x generation, i.e.
  ~0.3 ms per tick while morphing; a full regeneration after a change twice as slow). Workgroups straddling a strip's
  edge widen it by up to 8 voxels in effect.
- Everything is per voxel in units, so every LOD level evaluates the same function.
- Later, from the `rain` branch Todo: wind and rain strength per cloud, weakening towards the cloud's edge.

Steps:

- [x] Fade at the edge of the one region (drop-off setting) instead of the hard cut.
- [ ] Cutoff into the noise (`noise - cutoff`, interpolate.comp against 0).
- [ ] Cloud types in storage buffers (layers array + types array) instead of the uniforms in `CloudLodLevel.generate`.
- [ ] Region list (rectangle, type, priority); one default region.
- [ ] Resolve pass and type map per level; `generate.comp` reads it, one type inside regions, two in the strips.
- [ ] Per-chunk active masks: generate and mesh only the chunks some region touches (instead of one rectangle per
  level, which wastes work for regions far apart).
- [ ] Editing clouds (where they come from: config, world data, commands) is still open.

## Transparency: back-to-front grid order

Decided: draw the translucent faces exactly back to front, with plain alpha blending, so the height light can stay
on every face. WBOIT (any weight: dark faces bleed through or faint near faces take over), one light for the shell
(the core shows through as patches) and accumulating the opaque faces too were tried and dropped. Ray traversal of
the grid (branch `test`) is exact but costs per pixel and cell (1.4 ms at 4K on a fast GPU) and gets hard with LOD
levels; older GPUs must be supported.

- Order without sorting: along each axis a ray from the camera moves one way, so a voxel can only cover voxels at
  least as far from the camera's voxel along every axis. Rank each axis towards the camera (indices below the
  camera's rising, above it falling, the camera's own index last) and draw by layer rank, then Z rank, then X rank.
- Translucent faces in one list per row of voxels along X (layer and Z), stored in X order. Each row gets two
  commands at its rank: the faces before the camera's X forward, the rest reversed.
- Reversed ranges in the vertex shader: each command's `baseInstance` is its own index, and an instanced vertex
  attribute reads a per-command mirror value (0 = forward, else face f is drawn as mirror - 1 - f). GL 4.2, no
  draw parameters extension.
- LOD levels: the levels are nested windows around the camera and a ray never re-enters an inner window, so draw the
  outer levels first, each in grid order.
- A first version is on the commit `5cfc000 test22` (not on main); rebuild it in small steps.

Steps, one commit each:

- [x] Mesher: one workgroup per row along X (needs X = 256), translucent faces in one list per row in X order via a
  prefix sum in shared memory, and per voxel the translucent faces before it in its row (row offsets). Still drawn
  unordered with the row commands.
- [x] Vertex shader: the mirror attribute and its vertex array, all forward for now. Entry 0 of the mirror buffer
  is reserved as 0 for the commands with baseInstance 0, so `order.comp` writes from entry 1.
- [x] `order.comp` and the ordered translucent draw: two commands per row at its rank, from the camera's voxel and
  the row offsets.
- [ ] Measure with `/clouds profile` against the unordered draw; the translucent cost is mostly fill (2.5 ms at
  softness 0.31, 0.44 ms at 0.1 at 4K), the order should add little.
- [x] Parallelise `mesh_scan.comp`: as one invocation over all commands it took 3.5 ms of the 3.9 ms of meshing; now
  a prefix sum in one workgroup of 1024.
- [ ] If the command count hurts (32768 now, ~28k with 3 levels, ~140k with tall clouds): skip empty rows while
  keeping the order.
- [ ] If high softness is too slow: fewer translucent layers, e.g. fewer faces between translucent voxels.

## Later

- [ ] Tall clouds (towers): each cloud field decides how tall it is. To keep tall fields cheap, give each chunk a
  vertical extent from the cloud model's 2D shape (coverage, base and top height), and generate and mesh only up to
  it, as one indirect dispatch over (chunk, layer slab) items. Textures stay dense (memory is not the problem: 128
  layers at level 0 is 8 MB). If memory gets tight later: vertical sections in a brick atlas. Faces already hold
  up to 256 layers.
- [ ] Distant Horizons: the far plane now covers the cloud field (`MixinEntityRenderer`), but DH draws its LOD terrain
  with its own projections and depth; check how clouds and DH terrain occlude each other. Shader packs that
  linearise depth with their own `far` uniform may also disagree with the moved far plane.
- [ ] Test the seams between LOD levels once there are levels. The level's edge and its hole count as empty, so at a
  level border the face culling ignores the neighbouring level: check for gaps, walls showing through, and
  translucent faces stacking up into a visible line along the border.
