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

Types are loaded by id and edited on the screen, regions refer to them by id, and the server sends the types its
regions use (see `Architecture.md`).

- [ ] Base height per type: above the global `cloudHeight`, shifting all its layer bands together, per voxel the same
  as moving `cloudHeight` for that type only. The field must then reach the base height plus the highest band top (see
  "Tall clouds" under Later).
- [ ] More built-in types shipped as files (`cumulus_cauliflower` and `cumulus_humilis` so far): tested in game first,
  then added to `assets/cloudedhorizons/cloudtypes/` and `CloudTypes.BUILT_IN_IDS`.

Open:

- Variance: part of the cloud regions rather than the types, so one type can be slightly varied per region (e.g. its
  height). What varies and how is still open.
- The type dropdown shows all types, since MUI2's dropdown list cannot scroll. With many types it runs off the
  screen; then it needs a scrolling list (or our own dropdown).
- How players add their own types beyond "New": dropping a JSON file into `cloudtypes/` works but needs a restart
  (a reload button?); "Import" could add the file as a new type instead of replacing the draft. On a server the
  regions use the server's types, so a player's own types only show in the preview and in singleplayer.

## Cloud regions

Decided design (2026-12-22). Clouds exist only inside regions: rectangles that are spawned on the server, move, grow
and expire. Outside all regions there are no clouds. Regions merge at generation, so meshing and drawing only ever
see one continuous grid per level and there are no seams between them.

Done (see `Architecture.md`): regions with type, priority, motion (up to 100 world units per second, smooth),
lifetime and grow time, on the server per dimension, the region map per snapshot and per tick, and the server's
`/clouds`.

Strips (the next step):

- Between two regions, a region blends into the next region below it instead of into its own type's minimum:
  `v = mix(below, value, w)`, with `w` the drop-off weight from the region map. `resolve.comp` writes the region below
  into the map's secondary slot (still 255); where three regions meet, it keeps the two strongest.
- `generate.comp` evaluates both types only in the strip, each at its own region's offset, and mixes their summed
  noise, so shapes reshape into each other instead of cross-fading.
- Moving regions: interpolation and the per-frame displacement take one region per column, so where two regions
  moving differently touch, the strip's voxels follow only one of them, and their faces are displaced differently
  (small gaps or overlaps). Until strips, a region's drop-off on top of another region thins that one out too.
- Cost (estimated): only generation pays, a strip voxel costs the layers of both types. Columns in strips: one region
  0 %, two 1024 x 1024 regions side by side ~1.6 %, a grid of 256 x 256 regions ~25 %, 128 x 128 ~50 %, regions as
  small as the drop-off ~100 % (at most 2x generation). Workgroups straddling a strip's edge widen it by up to 8
  voxels in effect.

Steps:

- [ ] Strips: blending into the region below.
- [ ] Per-chunk active masks: generate and mesh only the chunks some region touches (instead of one rectangle per
  level, which wastes work for regions far apart).
- [ ] Storminess per column: today one value (`uStorminess`, and the type's extent `uCloudExtent` for the darkening
  ramp) for all clouds, from the first region's type. With the region map it must come per column, e.g. the draw
  shader reads the column's type (and the blend weight in the strips). Then `/clouds remove storms` deletes the
  stormy regions.
- [ ] Remove the temporary "Radius" slider. The region size settings stay: they shape the preview's region (and the
  one region drawn on a server without the mod).

Open:

- Drop-off on small regions: it fades inside the edge, so a 1000-wide region (125 voxels) loses about half its width
  to the default 32 voxels. A smaller default, or a cap at a share of the region's smaller side? (Fading beyond the
  edge was tried and dropped: the region then reaches further than its size.)
- The cloud height: a rendering setting for now, but it moves the clouds every player sees.
- Empty worlds: a new world has no clouds until a region is spawned. A default region, or regions spawned
  automatically (weather).
- Global wind: shift the level origins to move all clouds together, with each region's own motion on top of it.
- Editing regions on the config screen, and who may change the server's settings (softness etc.) in game.

## Performance

Worst case from `/clouds benchmark` at b26fd9e: 12.4 ms per frame (translucent faces 10.9, opaque 0.8, order 0.7)
and 15.4 ms per tick (mesh write 9.0, count 3.4, interpolate 0.9), 85 million faces (78 million translucent). The
GPU no longer holds 60 frames per second there. Measure each step with the benchmark and note it by commit.

- [ ] The translucent draw (10.9 ms) is limited by its pixels in the worst case, not by its vertices: 4 vertices per
  face saved only 0.08 ms of it (Architecture.md, Design decisions, has how to rebuild that). Confirm with the
  benchmark at half its size (960 x 540): the draw should fall to about a quarter. Then:
  - Fewer translucent layers (below) means less overdraw.
  - Draw the translucent faces into a smaller buffer and scale it up when compositing: softer edges.
- [ ] Occlusion: drop the translucent row stretches hidden behind opaque faces and terrain before the draw.
  - A depth pyramid (Hi-Z, the farthest depth of 2 x 2 texels per level) after the opaque draw, from a sampleable
    copy of the scene's depth (the half-resolution pass already blits it).
  - `order.comp` tests row stretches against it: whole rows and the far end of a row can go, a hole in the middle
    cannot (two contiguous commands per row).
  - Depends on the scene: much with a large opaque core, little for thin translucent clouds.
- [ ] Count and write share their neighbour tests (mesh write 9.0 + count 3.4 ms per tick, every tick while the
  clouds morph). The write pass repeats the count pass's voxel and neighbour reads.
  - The count pass stores each voxel's face mask (1 byte per voxel), the write pass reads it instead.
  - Or the write pass visits only the voxels with faces.
- [ ] If high softness is too slow: fewer translucent layers, e.g. fewer faces between translucent voxels. 78 of the
  85 million faces in the benchmark are translucent; this changes the look.

## Checks

- [ ] Distant Horizons: the far plane covers the clouds (`MixinEntityRenderer`), but DH draws its LOD terrain with its
  own projections and depth; check how clouds and DH terrain occlude each other. Shader packs that linearise depth
  with their own `far` uniform may also disagree with the moved far plane.

## Later

- [ ] Tall clouds (towers), up to 256 voxels (the face encoding's limit), step by step:
  - [x] Fit the field to the active types' highest band top, rounded to 32 voxels and capped at 256. Short types keep
    smaller allocations.
  - [x] Layers add nothing outside their bands, and below the lowest band and above the highest one there is no
    cloud (`CloudType.bottom()`/`top()`), so a type ends at its highest band top.
  - [x] Face buffer by budget instead of the worst case (6 faces per voxel: about 190 MB at 32 voxels, 1.5 GB at
    256): 1 GB for now (the benchmark asked for 85 million faces), lists past it are cut and the overflow is logged.
    Set the default from real types.
  - [ ] Reduce memory for tall fields (7 bytes per voxel today: voxel texture 1, three R16F snapshots 6; level 0 at
    LOD size 32 and 256 voxels is 268 million voxels, about 1.9 GB):
    - [ ] Coefficients instead of snapshots (2 bytes less): psrdnoise is linear in its rotated gradients, so the summed
      noise is `A * cos(t) + B * sin(t) + bias`. Store A and B (RG16F); the bias (layer offsets and fades, edge
      thinning, cutoff) is per type, height and region weight. Morphing then generates nothing and is exact instead of
      piecewise linear. Moving regions need their coefficients shifted and the new strip generated, like a level move.
    - [ ] Snapshots or coefficients in 8 bits: do not clamp the noise to the range that matters before interpolating,
      that moves the surface; keep a wide enough range.
    - Two snapshots instead of three only saves 2 more bytes and brings back a whole snapshot in one tick.
  - [ ] Avoid reallocating when a taller cloud comes in (that throws away the snapshots): reserve a height budget,
    with generation, interpolation, meshing and ordering dispatching only up to the tallest top in use. Bound that
    budget by a setting or by the LOD size, as the memory allows.
  - [ ] Per-chunk tops: generate and mesh each chunk only up to the top of the types in its columns, as one indirect
    dispatch over (chunk, layer slab) items. Pays off only with several types or regions. Together with sparse
    sections (bricks of 32 x 32 x 32 in a pool, a table per chunk and section), so short columns also save memory.
    Sparse by actual cloud content does not work: the clouds morph, so the sections would be allocated and freed all
    the time; only the type (its top) says a section stays empty.
  - Base height per type comes after the field height, as its own step.

  Observations, keeping only the faces (not decided, needs profiling first):
  - The dense voxel data is kept only for morphing: every tick interpolates two snapshots and remeshes the whole
    field. Keeping only the faces, a chunk column would be generated into a small scratch texture (32 x 32 x 256 with
    a border, about 2 MB), meshed and thrown away. Memory would be the face budget alone, whatever the height and LOD
    size, and still clouds would cost nothing after the first mesh.
  - Without snapshots, every update generates noise, the expensive part. So chunks update round-robin, near ones
    more often; the noise changes slowly (about 20 s to reshape at speed 1), but surface voxels may pop at each
    update where interpolation changes them by less than a step per tick.
  - Neighbouring chunks meshed at different morph times do not match at their borders (gaps or double faces) until
    both have updated.
  - The translucent order is the hard part: rows span the whole level in X order. Faces per chunk split each row
    into a piece per chunk, 8.4 million commands at 1024 x 256; the rows would have to be joined another way.
  - Deciding needs the cost of generating against interpolating per voxel (`/clouds profile` while morphing): a few
    times more makes faces-only affordable; 20 to 40 times keeps the snapshots.
  - Measured 2026-12-22 (LOD size 16, render distance about 1024): generating takes about 0.2 ms per tick for 1/40 of
    a snapshot, so about 8 ms for a whole one; interpolating the whole field about 1.1 ms. About 8 times more per
    voxel: possible with round-robin updates, but not cheap.
- [ ] Rain and thunder from the type's storminess (it only darkens the clouds so far; vanilla's global weather is
  off): how heavily the clouds rain and whether they thunder, weakening towards the cloud's edge; a region may vary it
  later. Wind per cloud as well (from the `rain` branch Todo).
