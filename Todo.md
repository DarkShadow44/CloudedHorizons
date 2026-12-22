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
  as moving `cloudHeight` for that type only. The field must then reach the base height plus the highest band top (see
  "Tall clouds" under Later).
- [ ] Built-in types shipped as files: tested in game first, then added to `assets/cloudedhorizons/cloudtypes/` and
  `CloudTypes.BUILT_IN_IDS`.

Open:

- Variance: part of the cloud regions rather than the types, so one type can be slightly varied per region (e.g. its
  height). What varies and how is still open.
- The type dropdown shows all types, since MUI2's dropdown list cannot scroll. With many types it runs off the
  screen; then it needs a scrolling list (or our own dropdown).
- How players add their own types beyond "New": dropping a JSON file into `cloudtypes/` works but needs a restart
  (a reload button?); "Import" could add the file as a new type instead of replacing the draft. On a server the types
  come from the server later (see "Cloud regions"), so a player's own types would only be local until
  then.

## Cloud regions

Decided design (2026-12-22). Clouds exist only inside regions: rectangles that are spawned on the server, move, grow
and expire. Outside all regions there are no clouds. Regions merge at generation, so meshing and drawing only ever
see one continuous grid per level and there are no seams between them.

A region:

- Type (by id), centre and size (X/Z, in world coordinates), start time, lifetime, grow time, direction (an angle in
  degrees, like yaw) and speed. The list order is the priority (done, see `Architecture.md`): a later spawned region
  lies on top.
- Its position and size at any time follow from these, so it is sent once (when spawned, and at login), not per tick.
- It moves along its direction at its speed. The noise moves with it: the region samples its type's noise in its
  own coordinates (the voxel position minus how far it has moved), so a cloud keeps its shape while it travels
  instead of the region being a window sliding over still clouds.
- Over its grow time it grows from its centre to full size, and shrinks back over the same time before its lifetime
  ends. A grow time of 0 appears and disappears at full size.

Clock:

- Each region stores its own age (ticks lived, scaled by `clouds.regionSpeed`, the global modifier). Its position
  follows from it: spawn centre + direction x speed x age; it expires when its age reaches its lifetime. The server
  advances every region's age by `regionSpeed` per tick and saves it with the regions.
- The state message carries each region's age as it is when sent; the client advances it from the tick it arrived
  on, as age + (tick - that tick) x regionSpeed, the same way it advances the morph time. No ages every tick: the
  state is only sent again on a spawn, a removal or a settings change.
- Done (see `Architecture.md`): `clouds.regionSpeed`, and the snapshot grid in the client's own ticks.

Generation:

- The region is decided per column first, then generated (not a loop over all regions per voxel):
  1. Resolve pass (2D, per snapshot, over the same rows as its generation): one invocation per column goes through
     the regions by priority, at their positions at the snapshot's time, and writes a region map (e.g. `RGBA8UI`,
     4 bytes per column, 4 MB per level at LOD size 32): primary region, secondary region and the blend weight; a
     "no cloud" value outside all regions. The region list and the priority logic live only here.
  2. `generate.comp` reads its column's entry and a small region buffer (type and the offset the region has moved by
     at the snapshot's time). Inside a region the weight is 1: exactly one type's noise. Only in the drop-off strip
     between two regions it evaluates both types, each at its own region's offset, and mixes their summed noise, so
     shapes reshape into each other instead of cross-fading. Where three regions meet, the resolve pass keeps the two
     strongest.
- Interpolating between two snapshots moves the regions' edges and noise smoothly. It only blends the noise at fixed
  voxels, though: it looks like motion while a region moves less than about one level-0 voxel per snapshot (8 world
  units per 40 ticks, 0.2 per tick). Vanilla's cloud drift (0.03 per tick) moves about 0.15 voxels per snapshot.
  Faster regions cross-fade between positions (ghosting). Open: cap the speed, or space the snapshots closer when the
  fastest region needs it (more generation).
- The field stays fixed to the world, so a moving cloud is resampled on fixed voxels: its surface voxels flip as it
  moves, faded by the interpolation and the shell.
- Spawning or removing a region regenerates the field (rare events). Movement does not: it is in the snapshots.
- Drop-off (built for the one region, see `Architecture.md`): a region blends into the next region below it,
  `w = clamp(distance to the edge / dropOff, 0, 1)`, `v = mix(below, value, w)`, and only into its own type's minimum
  when there is none. The weight comes from the region map instead of `uRegionUnits`. The mesher's `uRegion` test
  stays: it bounds the written part of the textures, not the cloud's edge.
- Cloud types are in storage buffers already (see `Architecture.md`); the region buffer adds each region's type index.
  An 8-bit index allows 255 regions in view plus "no cloud".
- Cost (estimated): only generation pays, a strip voxel costs the layers of both types; interpolation, meshing and
  drawing see only the noise. Columns in strips: one region 0 %, two 1024 x 1024 regions side by side ~1.6 %, a grid of
  256 x 256 regions ~25 %, 128 x 128 ~50 %, regions as small as the drop-off ~100 % (at most 2x generation). Workgroups
  straddling a strip's edge widen it by up to 8 voxels in effect.
- Everything is per voxel, measured in level-0 voxels, so every LOD level evaluates the same function.
- Each level generates the bounding box of the regions at both snapshot times, until per-chunk masks.

Server:

- The server owns the regions, per dimension (per-world storage), and drops expired ones. Types come from the
  server's `cloudtypes/` and are sent by content (JSON), since the client may not have the file. The seed is saved
  per world next to the morph time; the noise choice (`psrdNoise`), softness and drop-off come from the server's
  config. Rendering settings (LOD size, distance, `interpolationTicks`) stay per client. Open: the cloud height, a
  rendering setting for now, but it moves the clouds every player sees.
- One message sends the regions, the types they use and these settings: at login and on every change. The renderer
  reads them from one state object instead of `Config`. In singleplayer the integrated server reads the same
  `cloudtypes/` folder.
- Without the mod on the server, the client keeps today's behaviour: the region and type from its own config.

Commands: `/clouds` moves to the server.

- `spawn [type] [x z] [sizeX sizeZ] [lifetime] [growTime] [direction] [speed]`: x and z default to the player's
  position, the size to 1000 x 1000 world coordinates, the lifetime to one Minecraft day (24000 ticks), the grow time
  to 0, the direction to random and the speed to about vanilla's cloud drift.
- `info`: shows the regions above the player. `remove`: deletes them. `remove all`: deletes every region.
  `remove storms` (later): deletes the stormy ones.
- `morph` and `seed` as today, on the server.
- `profile` and `flyspeed` stay on the client (GPU, client player). A client command hides a server command of the
  same name in 1.7.10, so the client `/clouds` handles those two and passes every other line to the server
  (`EntityClientPlayerMP.sendChatMessage` goes straight to the server).

Steps:

- [ ] Region motion and lifetime (see Clock): each region's age, positions and noise offsets per snapshot (at its
  tick, like `morphTimeAt`), uploaded with the regions; each level's generated area
  covers the regions at all three snapshots, and grows without regenerating (like a level move); expired regions
  dropped.
- [ ] The server `/clouds` (spawn, info, remove, remove all, morph, seed) and the client forwarding. The server stores
  the regions per dimension and the seed per world, next to the morph time; `CloudState` is then built from them
  instead of the config, per dimension. Singleplayer and the LAN host then take the integrated server's regions and
  seed directly (same JVM) instead of `CloudState.fromConfig`. From here several moving regions can be tested.
- [ ] Grow time.
- [ ] Strips: blending into the region below.
- [ ] Per-chunk active masks: generate and mesh only the chunks some region touches (instead of one rectangle per
  level, which wastes work for regions far apart).
- [ ] Storminess per column (see Later), then `remove storms`.
- [ ] Remove the temporary "Radius" slider and the region size settings once regions come from the server.

Open:

- Global wind: shift the level origins to move all clouds together, at any speed and without resampling, with each
  region's own motion on top of it, relative to the wind. Then only the relative speed has the snapshot limit.
- Editing regions on the config screen, and who may change the server's settings (softness etc.) in game.
- Spawning regions automatically (weather).

## Performance

- [ ] Frustum culling in `order.comp`: per row the visible X interval (a row is a line, the frustum cuts it into one
  interval; the row offsets give the face sub-range), and per chunk a box test for the opaque commands (written into a
  per-frame copy of the commands).
- [ ] Skip empty translucent commands (~0.23 ms of the translucent draw), keeping the order: needs
  `glMultiDrawArraysIndirectCount` or a count readback.
- [ ] If high softness is too slow: fewer translucent layers, e.g. fewer faces between translucent voxels.

## Checks

- [ ] Distant Horizons: the far plane covers the clouds (`MixinEntityRenderer`), but DH draws its LOD terrain with its
  own projections and depth; check how clouds and DH terrain occlude each other. Shader packs that linearise depth
  with their own `far` uniform may also disagree with the moved far plane.

## Later

- [ ] Tall clouds (towers), up to 256 voxels (the face encoding's limit), step by step:
  - [x] Layers add nothing outside their bands, and below the lowest band and above the highest one there is no
    cloud (`CloudType.bottom()`/`top()`), so a type ends at its highest band top.
  - [x] Face buffer by budget instead of the worst case (6 faces per voxel: about 190 MB at 32 voxels, 1.5 GB at
    256): 128 MB for now, lists past it are cut and the overflow is logged. Set the default from real types.
  - [ ] Memory first, so a tall field fits (12 bytes per voxel today: voxel and light textures 2, three R16F
    snapshots 6, row offsets 4; level 0 at LOD size 32 and 256 voxels is 268 million voxels, about 3.2 GB):
    - [ ] Drop the row offsets (4 bytes): order.comp binary-searches the row's translucent faces for the camera's X
      and the ends of the visible interval (frustum culling) instead; they are sorted by X and hold it in their
      encoding.
    - [ ] Snapshots in 8 bits (3 bytes less): clamp the noise to the range that matters, from the shell's bottom to a
      bit above 0. Test whether interpolating clamped values moves the surface.
    - Two snapshots instead of three only saves 2 more bytes and brings back a whole snapshot in one tick.
  - [ ] The levels are allocated for the worst case once, not resized when a taller cloud comes in (that throws away
    the snapshots). The type's top only limits the work: generation, interpolation, meshing and ordering dispatch up
    to the tallest top in use. The light's depth must then be measured in 32 voxels, not the field height, or
    taller fields shade lighter. The worst case is bounded by a setting or by the LOD size, as the memory allows.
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
- [ ] Storminess with several types: today one value (`uStorminess`) for all clouds. With the region map it must come
  per column, e.g. the draw shader reads the column's type (and the blend weight in the strips).
