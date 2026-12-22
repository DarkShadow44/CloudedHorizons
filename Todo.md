# Todo

Planned and open work only. When a part is done, its description moves to `Architecture.md` (or is dropped) and its
entry here is removed.

## Follow the camera

The levels follow the player with snapped origins and wrap-around textures (see `Architecture.md`).

Steps:

- [ ] Update budget: not every chunk every tick. Per tick, regenerate and remesh at most N chunks: chunks entering a
  window first, then the ones with the oldest morph time near the camera; far levels less often. While morphing, each
  chunk then advances in larger, rarer steps; neighbours briefly at different morph times can show a small step at
  their border until both are updated.
- [ ] Meshing over several frames, if remeshing in one frame is too slow: double-buffer the face buffer and commands,
  draw the finished set while the other is built, swap when complete.

## Cloud types

Types are loaded by id and edited on the screen (see `Architecture.md`). Regions will refer to types by id; in the
GPU arrays a type is just its index in the loaded list.

- [ ] Base height per type: above the global `cloudHeight`, shifting all its layer bands together, per voxel the same
  as moving `cloudHeight` for that type only. The field is only `HEIGHT_UNITS` (32) voxels tall: base heights must fit
  into it, or the field must grow (see "Tall clouds" under Later).
- [ ] Built-in types shipped as files: tested in game first, then added to `assets/cloudedhorizons/cloudtypes/` and
  `CloudTypes.BUILT_IN_IDS`.

Open:

- Variance: part of the cloud regions rather than the types, so one type can be slightly varied per region (e.g. its
  height). What varies and how is still open.
- The type dropdown shows all types, since MUI2's dropdown list cannot scroll. With many types it runs off the
  screen; then it needs a scrolling list (or our own dropdown).
- How players add their own types beyond "New": dropping a JSON file into `cloudtypes/` works but needs a restart
  (a reload button?); "Import" could add the file as a new type instead of replacing the draft. On a server the types
  come from the server later (see "Server-authoritative clouds"), so a player's own types would only be local until
  then.

## Clouds and priorities

Decided design (2026-12-21). Several clouds can be in the world; they merge at generation, so meshing and drawing only
ever see one continuous grid per level and there are no seams between clouds.

- A cloud: a `CloudRegion` (X/Z rectangle in voxels) with a `CloudType` and a priority.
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
- Cloud types go to the shader as storage buffers (std430, only `vec4`/`ivec4` fields): one shared array of noise
  layers and one array of types, each type pointing at its range of layers (so no fixed `MAX_NOISE_LAYERS`). Written
  only when a type changes; morphing only changes `uTime`. The regions themselves only go to the resolve pass.
- Cost (estimated): only generation pays, a strip voxel costs the layers of both types; interpolation, meshing and
  drawing see only the noise. Columns in strips: one region 0 %, two 1024 x 1024 regions side by side ~1.6 %, a grid of
  256 x 256 regions ~25 %, 128 x 128 ~50 %, regions as small as the drop-off ~100 % (at most 2x generation, i.e.
  ~0.3 ms per tick while morphing; a full regeneration after a change twice as slow). Workgroups straddling a strip's
  edge widen it by up to 8 voxels in effect.
- Everything is per voxel, measured in level-0 voxels, so every LOD level evaluates the same function.

Steps:

- [ ] Cloud types in storage buffers (layers array + types array) instead of the uniforms in `CloudLodLevel.generate`.
- [ ] Region list (rectangle, type, priority); one default region.
- [ ] Resolve pass and type map per level; `generate.comp` reads it, one type inside regions, two in the strips.
- [ ] Per-chunk active masks: generate and mesh only the chunks some region touches (instead of one rectangle per
  level, which wastes work for regions far apart).
- [ ] Editing clouds (where they come from: config, world data, commands) is still open.
- [ ] Remove the temporary "Radius" slider once regions are edited another way.

## Server-authoritative clouds

The morph time is server owned and synced (see `Architecture.md`). For two players to see the same clouds, the rest
of the cloud state must come from the server too; today each client still uses its own config for it.

- [ ] Send the other settings that shape the clouds from the server: seed, cloud types, regions, drop-off, softness
  and `interpolationTicks` (it spaces the snapshot grid). Rendering settings (LOD size) stay per client.
- [ ] Changing them in game: on a server, the config screen and `/clouds morph`/`seed` only change the local config;
  decide who may change the server's settings (operators, a server command) and how.

## Performance

- [ ] Frustum culling in `order.comp`: per row the visible X interval (a row is a line, the frustum cuts it into one
  interval; the row offsets give the face sub-range), and per chunk a box test for the opaque commands (written into a
  per-frame copy of the commands).
- [ ] Skip empty translucent commands (~0.23 ms of the translucent draw), keeping the order: needs
  `glMultiDrawArraysIndirectCount` or a count readback.
- [ ] Face buffer sized by a budget instead of the worst case: today it holds 6 faces per voxel of all levels
  (about 190 MB with the default LOD size and distance; more with large LOD sizes or a stretched last level of up to 32
  chunks). Faces past the budget are dropped and reported.
- [ ] If high softness is too slow: fewer translucent layers, e.g. fewer faces between translucent voxels.

## Checks

- [ ] Distant Horizons: the far plane covers the clouds (`MixinEntityRenderer`), but DH draws its LOD terrain with its
  own projections and depth; check how clouds and DH terrain occlude each other. Shader packs that linearise depth
  with their own `far` uniform may also disagree with the moved far plane.

## Later

- [ ] Tall clouds (towers), up to 256 voxels (the face encoding's limit), step by step:
  - [x] Layers add nothing outside their bands, and below the lowest band and above the highest one there is no
    cloud (`CloudType.bottom()`/`top()`), so a type ends at its highest band top.
  - [ ] Face buffer by budget instead of the worst case (6 faces per voxel: about 190 MB at 32 voxels, 1.5 GB at
    256). Count faces with an atomic counter, drop the ones past the budget and report it.
  - [ ] The field height follows the type: its highest band top, rounded up to a multiple of 32 voxels, at most 256.
    A change recreates the levels. The light's depth stays measured in 32 voxels, not the field height, so taller
    fields do not shade lighter.
  - [ ] Per-chunk tops: generate and mesh each chunk only up to the top of the types in its columns, as one indirect
    dispatch over (chunk, layer slab) items. Pays off only with several types or regions. Textures stay dense
    (memory is not the problem); if it gets tight, vertical sections in a brick atlas.
  - Base height per type comes after the field height, as its own step.
- [ ] Rain and thunder from the type's storminess (it only darkens the clouds so far): how heavily the clouds rain and
  whether they thunder, weakening towards the cloud's edge; a region may vary it later. Wind per cloud as well (from
  the `rain` branch Todo).
- [ ] Storminess with several types: today one value (`uStorminess`) for all clouds. With the type map it must come
  per column, e.g. the draw shader reads the column's type (and the blend weight in the strips).
