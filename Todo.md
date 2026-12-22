# Todo

Planned and open work only. When a part is done, its description moves to `Architecture.md` (or is dropped) and its
entry here is removed.

## Follow the camera

Today all levels are centred on the world origin, so far from it there are only coarse clouds or none, and the
translucent order across levels is only right while the camera is inside level 0 (the preview's camera usually is
not).

- The chunk grid is world-global: chunk (cx, cz) of a level always covers the same world area, so a chunk's voxels are
  a pure function of seed, morph time, world position and the clouds there. Only the window of chunks that exist
  follows the camera.
- Each level's origin snaps to 2 of its own chunks around the camera, so the finer level covers exactly the inner
  K/2 x K/2 chunks (K = `Config.lodSize`); those form the hole. The camera can be 1 chunk off centre, so the guaranteed
  reach is K/2 - 1 chunks of the outermost level.
- Toroidal addressing in the per-level textures (texel = world voxel mod size): moving the camera only generates the
  chunks that enter a level, the others stay in place. Neighbours across chunk borders are in the same texture; only
  the level's outer edge counts as empty. Faces already store a chunk index and the position inside the chunk, and the
  chunk buffer gives each chunk's world origin, so drawing never sees the wrap.
- A level and the region intersect differently as the level moves: the generated area becomes per chunk (see the
  per-chunk active masks under Clouds and priorities).
- Debug setting: keep the levels centred on 0/0, so the LOD windows stand still and their borders and seams can be
  looked at from anywhere.

Steps:

- [ ] Snapped origins with toroidal textures, generating only the chunks that enter a level; the 0/0 debug setting.
- [ ] Update budget: not every chunk every tick. Per tick, regenerate and remesh at most N chunks: chunks entering a
  window first, then the ones with the oldest morph time near the camera; far levels less often. While morphing, each
  chunk then advances in larger, rarer steps; neighbours briefly at different morph times can show a small step at
  their border until both are updated.
- [ ] Meshing over several frames, if remeshing in one frame is too slow: double-buffer the face buffer and commands,
  draw the finished set while the other is built, swap when complete.

## Clouds and priorities

Decided design (2026-12-21). Several clouds can be in the world; they merge at generation, so meshing and drawing only
ever see one continuous grid per level and there are no seams between clouds.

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
- Drop-off (built for the one region, see `Architecture.md`): with several regions, a region blends into the next
  region below it, `w = clamp(distance to the edge / dropOff, 0, 1)`, `v = mix(below, value, w)`, and only into its
  own type's minimum when there is none. The weight then comes from the type map instead of `uRegionUnits`. The
  mesher's `uRegion` test stays: it bounds the written part of the textures, not the cloud's edge.
- Cutoff in the noise: each type has its own cutoff, so `generate.comp` stores `noise - cutoff` and interpolate.comp
  compares against 0. Softness stays global.
- Cloud types go to the shader as storage buffers (std430, only `vec4`/`ivec4` fields): one shared array of noise
  layers and one array of types, each type pointing at its range of layers (so no fixed `MAX_NOISE_LAYERS`). Written
  only when a type changes; morphing only changes `uTime`. The regions themselves only go to the resolve pass.
- Cost (estimated): only generation pays, a strip voxel costs the layers of both types; interpolation, meshing and
  drawing see only the noise. Columns in strips: one region 0 %, two 1024 x 1024 regions side by side ~1.6 %, a grid of
  256 x 256 regions ~25 %, 128 x 128 ~50 %, regions as small as the drop-off ~100 % (at most 2x generation, i.e.
  ~0.3 ms per tick while morphing; a full regeneration after a change twice as slow). Workgroups straddling a strip's
  edge widen it by up to 8 voxels in effect.
- Everything is per voxel in units, so every LOD level evaluates the same function.

Steps:

- [ ] Cutoff into the noise (`noise - cutoff`, interpolate.comp against 0).
- [ ] Cloud types in storage buffers (layers array + types array) instead of the uniforms in `CloudLodLevel.generate`.
- [ ] Region list (rectangle, type, priority); one default region.
- [ ] Resolve pass and type map per level; `generate.comp` reads it, one type inside regions, two in the strips.
- [ ] Per-chunk active masks: generate and mesh only the chunks some region touches (instead of one rectangle per
  level, which wastes work for regions far apart).
- [ ] Editing clouds (where they come from: config, world data, commands) is still open.
- [ ] Remove the temporary "Radius" slider once regions are edited another way.

## Global morph time

Decided (2026-12-22): the morph time is global and saved, so two players in the same world see the same clouds (up to
float differences between GPUs). Today it is a client counter that starts at 0 each session (`CloudRenderer.tick`).

- Derive it from the world's total time: `morphTime = world.getTotalWorldTime() * morphSpeed * 0.00025` (0.005 per
  second at speed 1). Vanilla already saves the total time in level.dat and syncs it to every client (time update
  packets), and it keeps running with `doDaylightCycle` off, so this needs no saving or networking of our own and works
  with the mod on the client only.
- Snapshot times on a global grid: snapshots at multiples of the snapshot step, not at the moment a client started
  them. Otherwise two clients interpolate between different snapshots and the shapes differ slightly.
- Same clouds also need the same seed, cloud types, regions and morph speed on every client. Changing the morph speed
  makes the clouds jump (the same total time lands elsewhere in the noise); acceptable for a setting. Later, a server
  side could send these settings to its clients.

Steps:

- [ ] Morph time from the world's total time (plus the partial tick for smooth interpolation, or per tick as today).
- [ ] Snapshot times aligned to the global grid of snapshot steps.

## Performance

- [ ] Frustum culling in `order.comp`: per row the visible X interval (a row is a line, the frustum cuts it into one
  interval; the row offsets give the face sub-range), and per chunk a box test for the opaque commands (written into a
  per-frame copy of the commands).
- [ ] Skip the hole in generation and interpolation too (today only the mesher skips it).
- [ ] Skip empty translucent commands (~0.23 ms of the translucent draw), keeping the order: needs
  `glMultiDrawArraysIndirectCount` or a count readback.
- [ ] Face buffer sized by a budget instead of the worst case: today it holds 6 faces per voxel of all levels
  (176 MB at the default sizes, up to 16x that at 32 chunks per level). Faces past the budget are dropped and reported.
- [ ] If high softness is too slow: fewer translucent layers, e.g. fewer faces between translucent voxels.

## Checks

- [ ] Seams between LOD levels: the level's edge and its hole count as empty, so at a level border the face culling
  ignores the neighbouring level. Check for gaps, walls showing through, and translucent faces stacking up into a
  visible line along the border (looked fine from above on a first test).
- [ ] Distant Horizons: the far plane covers the clouds (`MixinEntityRenderer`), but DH draws its LOD terrain with its
  own projections and depth; check how clouds and DH terrain occlude each other. Shader packs that linearise depth
  with their own `far` uniform may also disagree with the moved far plane.

## Open questions

- Outside its height band a layer stays at its minimum (`offset - |multiplier|`); fade it to 0 instead? Upstream Simple
  Clouds probably does; its positive-offset types are solid with the minimum.

## Later

- [ ] Tall clouds (towers): each cloud field decides how tall it is. To keep tall fields cheap, give each chunk a
  vertical extent from the cloud model's 2D shape (coverage, base and top height), and generate and mesh only up to it,
  as one indirect dispatch over (chunk, layer slab) items. Textures stay dense (memory is not the problem: 128 layers at
  level 0 is 8 MB). If memory gets tight later: vertical sections in a brick atlas. Faces already hold up to 256
  layers.
- [ ] Wind and rain strength per cloud, weakening towards the cloud's edge (from the `rain` branch Todo).
