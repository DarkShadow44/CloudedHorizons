# Architecture

High-level overview of Clouded Horizons. Keep this file up to date: when a change adds, removes or reshapes a part
described here (classes, shaders, passes, buffers, data flow, design decisions), update the matching section in the
same change. Details that only matter inside one file belong in that file's comments, not here. Planned work is in
`Todo.md`.

## Environment

- Minecraft 1.7.10 (Forge), client side only for now.
- Runs with Angelica, LWJGL3ify and modern OpenGL; the clouds need OpenGL 4.3 (compute shaders, storage buffers,
  indirect draws). Without it the renderer logs an error and stays off.
- Angelica redirects every GL call of the mod through its `GLStateManager`. Getters are answered from its cache, and
  the attribute stack (`glPushAttrib`/`glPopAttrib`) is emulated there; the mod relies on that instead of saving and
  restoring state by hand. The mod's own programs never use fixed-function state.
- ModularUI2 for the config screen.

## Entry points

- `CloudedHorizons`: the Forge mod; `CommonProxy` loads `Config`, `ClientProxy` registers the key bindings and the
  `/clouds` command.
- `mixin/MixinRenderGlobal`: cancels `RenderGlobal.renderClouds` in surface worlds when `Config.enabled` is on and
  calls `CloudRenderer.render` instead.
- `mixin/MixinEntityRenderer`: moves the world projection's far plane (vanilla: twice the render distance) out to
  `CloudRenderer.getRequiredFarPlane()`, the distance to the field's farthest corner, so no cloud is clipped. It
  must be the world's projection: the far plane is part of the depth mapping, so only the same one keeps the clouds'
  depths matching the terrain's (precision comes almost entirely from the near plane). Angelica's NotFine raises it
  the same way for its clouds; both take the maximum. Shader packs that linearise depth with their own `far`
  uniform may disagree with the moved plane.
- `mixin/MixinGuiOptions`: adds a 20x20 "CH" button to the vanilla options screen, right of the first row
  (`width / 2 + 160`). Distant Horizons puts its button left of that row (`width / 2 - 180`, id 99), so both fit.
- `client/KeyBindings`: "Open Config" key, unbound by default.
- `client/CloudTicker`: FML client tick handler for the per-tick cloud updates (morphing, see Rendering).
- `client/CloudsCommand`: client-side `/clouds` dev helpers. `flyspeed [speed]` sets the creative fly speed on the
  client and, in singleplayer, on the integrated server's player so it is saved in level.dat. `morph [speed]` shows or
  sets `Config.morphSpeed` and saves it, `seed [seed]` likewise `Config.seed`. `profile` toggles `client/GpuTimer`:
  `GL_TIME_ELAPSED` queries around the noise generation, the interpolation, the four mesh steps (clear, count, scan,
  write), the opaque draw, the translucent order pass and the translucent draw, read back a few frames later from a ring
  of queries (no stall), average and maximum logged every 2 seconds. Off by default.
- `mixin/MixinEntityPlayerSP`: dev hack, scales the creative-flight rise/sink impulse (vanilla 0.15 per tick) by
  flySpeed / 0.05, so fly speed also affects vertical flight.

## Config

- `Config`: Forge configuration. `general.enabled`, and the global cloud settings `clouds.height` (world Y of the cloud
  field's bottom), `clouds.softness` (width of the translucent shell), `clouds.morphSpeed` (1 = 0.005 noise time units
  per second of game time, default 1, 0 = still; set with `/clouds morph`), `clouds.interpolationTicks` (ticks between
  two noise snapshots, 1..1200, default 40; see Rendering; restarts the snapshots when changed), `clouds.lodSize`
  (chunks per side of each LOD level, 4..32, default 8; see Rendering), `clouds.regionSizeX`/`regionSizeZ` (size of the
  cloud region in units, 32..8192, default 1024 = 8192 blocks; see Rendering), `clouds.dropOff` (fade width inside the
  region's edge in units, 0..1024, default 32, 0 = hard cut; see Rendering), `clouds.psrdNoise` (the noise of all
  layers, see Rendering; default true) and `clouds.seed` (default 0; set with `/clouds seed`). `Config.save()` writes
  them back, together with the cloud type.
- `CloudType` (`Config.cloudType`): the settings of one type of cloud, what its clouds look like; there is one type for
  now. Stored with Gson as `cloudtypes/default.json` in the game directory (`.minecraft`), written with the defaults if
  missing; a file that does not parse is logged and the defaults are used. Holds `cutoff` (threshold for the summed
  noise, -1 to 1, default 0) and the noise layers (`NoiseLayer`, 1 to `MAX_NOISE_LAYERS` 8: `scaleX/Y/Z` feature size in
  units, `multiplier`, `offset`, `bottom`/`height` height band in units above the global cloud height,
  `fadeBottom`/`fadeTop` fall-off distance inside the band in units). The limits of each setting are constants in
  `CloudType` and `NoiseLayer`. Keys missing in the JSON keep their defaults; `CloudType.fromJson` rejects invalid types
  as a whole.
- `client/CloudConfigScreen` (ModularUI2): fullscreen, the settings in a column on the left, the preview on the right.
  One row per setting, a text field and a slider that edit the same value.
  Changes apply right away (softness and the cloud type's settings regenerate the field through
  `CloudRenderer.fieldChanged()`, height only moves it) and are saved at most once per second and when the screen
  closes. Rows: softness, height ("Cloud Y"), the noise button, the interpolation ticks ("Interp.") and the LOD size
  (global; it recreates all levels, so it is applied at most twice a second, also while the slider is held, and when the
  screen closes), the region size ("Size X", "Size Z", applied right away; "Radius", temporary for testing, sets
  both to twice its value), the drop-off ("Drop-off", regenerates the field), cutoff (cloud type). Below them, a
  layer bar (a button per layer selects it, "+" adds one octave finer: half the scale and multiplier of the last
  layer, "-" removes the selected one; the screen is reopened after each) and the selected layer's rows. "Import" and
  "Export" in the title row (`client/CloudTypeFiles`) read or write the cloud type as the same JSON through native
  LWJGL3 TinyFileDialogs starting in `.minecraft/cloudtypes`, next to `default.json`; the result shows in the bottom
  row.
- `client/CloudPreviewWidget`: the preview, a view of the clouds drawn by `CloudRenderer.renderPreview` into the
  widget's rectangle (viewport and scissor from the GUI transform): Minecraft's plains sky at noon (0x78A7FF), white
  clouds, a camera orbiting the centre of the cloud region (the part the coarsest level covers) in field coordinates.
  Only the cloud settings affect it: no world colours, and the global cloud height does not move it. Drag to orbit,
  scroll to zoom (64 to 65536 blocks); the camera is kept when the screen reopens. It draws the same mesh as the world
  (`CloudRenderer.prepare` brings both up to date; also without a world, from the main menu), so it shows the current
  morph time. The translucent order across levels is only right while the camera is inside level 0, which the
  preview's camera usually is not, so the shell may blend wrongly there until the levels follow the camera.

## Rendering

`client/CloudRenderer` is the entry from the mixin and owns what all LOD levels share: the programs (compiled by
`client/Shaders`), the morph time and the GPU timers. `client/CloudLodLevel` is one LOD level: a grid of voxels of one
size, made of chunks, with its snapshot and voxel textures; its chunks share them, so faces are culled across chunk
borders. `client/CloudMesh` is the mesh of all levels: one face buffer, one array of draw commands and one translucent
order, so all levels are drawn with two draws (opaque, translucent). The levels are meshed and ordered level by level
into the shared buffers (each into its own ranges), and the translucent order puts the coarsest level first. On the
first frame `CloudRenderer` checks for OpenGL 4.3, compiles the programs and creates the levels and the mesh; any
failure disables the clouds for the session. Every frame it pushes the GL state, brings the levels up to the morph time
(`CloudLodLevel.update`), rebuilds the mesh if any level's voxels changed (`CloudMesh.build`), and draws it
(`CloudMesh.draw`) with the camera position (interpolated from `mc.renderViewEntity`, because `RenderManager.renderPos*`
is not set yet when the clouds are drawn below Y 128) and Minecraft's matrices and cloud colour. Afterwards it restores
the state (program and vertex array by hand, they are not in the attribute stack) and leaves the current colour white
like vanilla.

Cloud settings and positions are in units of 8 blocks, so they do not depend on the field's size or resolution.

`CloudRegion` is the area that has clouds: a rectangle in X and Z in units. There is one for now, centred on the world
origin with the size from the config (`CloudRegion.centred`, built by `CloudRenderer` every frame). Towards its edge
the clouds fade out over the global drop-off (`Config.dropOff`, in units, see Generation); nothing is drawn past the
edge: a voxel is inside when its centre is. Each level keeps the voxels the region covers
(`CloudLodLevel` region rectangle, given on `update`; a changed region regenerates the level), and only those are
generated, interpolated and meshed: generation and interpolation run over that rectangle rounded out to whole 8 x 8
workgroups (`uOffset`), the mesher only over the rows that cross it, and it counts everything outside as empty
(`uRegion`). The rest of the textures is never written. The far plane only reaches the region.

A LOD level L (`new CloudLodLevel(L, size)`) has voxels of 2^L units (`VOXEL_SIZE * 2^L` blocks): size x size voxel
columns, `Config.lodSize` chunks per side (`clouds.lodSize`, 4..32, default 8: 256 x 256 columns), and `HEIGHT_UNITS /
2^L` layers, so every level is 32 units (256 blocks) thick; the layers must be a multiple of 4, so levels 0 to 3. Each
level is twice as wide as the one before; `CloudRenderer` creates as many as are needed for the coarsest to cover the
region from its centre, at most 4 (a larger region is cut off at the coarsest level's edge): with the default sizes
levels 0 to 2, 2048 / 4096 / 8192 blocks wide. When `Config.lodSize` changes, or the region needs a different number of
levels, it frees the levels and the mesh and creates them again on the next frame. For now all levels are centred on
the world origin, their bottom at `Config.cloudHeight`. The size reaches `mesh.comp` and `order.comp` as `#define SIZE`
(`Shaders.createComputeProgramWithDefines`, recompiled with the levels), since the mesher's workgroup is one row (so at
most 1024 columns, 32 chunks); the layers, origin and voxel size are uniforms (`uLayers`, `uOriginUnits`,
`uVoxelUnits`). A level's hole is the area of the next finer level: its voxels
count as empty for meshing (`uHole` in `mesh.comp`), so every place is drawn by exactly one level, and the finer level
draws it.

1. Generation, in two steps. Noise snapshots (`generate.comp` + `noise.glsl`): one invocation per voxel writes the
   summed noise at a morph time into an R16F 3D texture laid out (x, z, y), for a range of Z rows of the region's
   columns. There are two snapshots in use, and `interpolate.comp` interpolates the noise linearly between them to the
   current morph time (see Updates), then writes the voxel's opacity into an R8 3D texture: 1 where the noise is above
   the cutoff (opaque), a linear fade to 0 over `uSoftness` below it (translucent shell), 0 elsewhere. The noise, not
   the opacity, is interpolated, so the clouds reshape instead of cross-fading. The noise is the sum of the noise
   layers, each `snoise(position / scale + seedOffset, time) * multiplier + offset` with the voxel centre in units; each
   layer has its own height band (`uLayerBand`, in units above the field's bottom, which is the global
   `Config.cloudHeight`, so that height moves all layers together); within the layer's fade distances inside the band's
   bottom and top its value falls linearly to its minimum `offset - |multiplier|`, reached at the edge and kept outside
   the band. Parts of a band outside the field are cut off. Towards the region's edge the summed noise falls the same
   way to the sum of the layers' minimums, linearly over `uDropOff` from the edge (`uRegionUnits`, the region in units;
   a drop-off of 0 is a hard cut), so the clouds thin out instead of being sliced. A type whose minimum is above the
   cutoff stays solid up to the edge. `snoise` is one of two noises in `noise.glsl`, the same for
   all layers (`Config.psrdNoise`, a uniform branch): psrdnoise (Gustavson and McEwan, MIT, kept unchanged), 3D simplex
   noise whose gradients rotate by the time (`uTime`, see Updates) in radians, which swirls the clouds in place; or 4D
   simplex noise from webgl-noise (MIT, header kept) with the time as its fourth axis, its spatial frequency and output
   contrast calibrated to 3D noise so scales and cutoffs give similar feature sizes and coverage. `seedOffset`
   (`uSeedOffset`) is the same for all layers: three values in 0..289 (the noises' period) from
   `java.util.Random(Config.seed)`, whose sequence the Java specification fixes. So the same seed, morph time and
   position always give the same clouds (up to float differences between GPUs).
2. Meshing (`mesh.comp`, `mesh_scan.comp`): one face per voxel side that is not covered by an opaque neighbour (outside
   the level and the region counts as empty). Opaque voxels show through translucent neighbours, and translucent voxels
   are full cubes, so the opacity adds up through the shell. Faces are 8 bytes (`uvec2`): chunk index, voxel position
   inside the chunk, direction and the opacity byte. Faces are stored, not rebuilt per frame: drawing then costs per
   visible face instead of per voxel, and meshing only runs when the field changes.
   - The field is split into chunks of 32 x 32 voxel columns (`CHUNK_SIZE`). Opaque faces go into one list per
     chunk, in any order. Translucent faces go into one list per row of voxels along X (one per layer and Z, 16384),
     in X order, so they can be drawn back to front (step 3). Each list has its own
     `DrawArraysIndirectCommand`; the draw buffer holds all chunks' opaque commands, then all rows' translucent
     ones. The face buffer holds the lists back to back in that order, each contiguous. It is sized for 6 faces per
     voxel; a voxel is in only one list, so it can never overflow.
   - Meshing is count, scan, write, with no readback, one workgroup per row (the workgroup size in `mesh.comp` must
     equal X, 512): `mesh.comp` with `uCount` adds each list's vertex count to its command, `mesh_scan.comp` sets the
     commands' first vertices so the lists follow each other (an exclusive prefix sum in one workgroup of 1024: each
     invocation sums a block of commands, the block sums are scanned in shared memory, then each invocation sets its
     block's first vertices) and resets the write cursors, and `mesh.comp` without `uCount` writes the faces into the
     lists' ranges: opaque voxels reserve their faces with one `atomicAdd` on their list's cursor, translucent voxels
     take their place in the row from a prefix sum over the row in shared memory. The write pass also stores, per voxel,
     the translucent faces before it in its row (row offsets, to split rows for the back-to-front order).
3. Drawing (`mesh.vsh`, `mesh.fsh`): vertex pulling. `gl_VertexID` (which includes the command's first vertex)
   selects the face and the corner of its two triangles. The only vertex attribute, `aMirror`, is instanced and read
   at the command's `baseInstance`, so it is a value per command: 0 draws the range forward, otherwise face f is
   drawn as `aMirror - 1 - f` (reversed ranges for the back-to-front order; GL 4.2, no draw parameters
   extension). Entry 0 of the mirror buffer is always 0, so the commands with `baseInstance` 0 (the opaque ones)
   are drawn forward. A chunk buffer (one `ivec4` per `CloudChunk`, written once by `CloudMesh`) gives each
   chunk's origin in blocks and its voxel size. Positions are computed relative to the camera in field coordinates
   (Y from the field bottom, so moving the field only changes the camera uniforms): chunk origin minus the camera's
   whole blocks in integers, then the camera's fraction in floats, so they stay exact far from the world origin. Two
   `glMultiDrawArraysIndirect` calls: the opaque faces of all chunks with depth writes, then the translucent faces
   back to front with alpha blending and no depth writes. Back-face culling; inside a cloud its faces are culled, so
   it is invisible from within.
   - Back to front without sorting (`order.comp`, every frame before the translucent draw): along each axis, a ray
     from the camera moves in one direction, so a voxel can only cover voxels at least as far from the camera's
     voxel along every axis. Ranking each axis towards the camera (indices below the camera's rising, above it
     falling, the camera's own index last) and drawing by layer rank, then Z rank, then X rank is back to front, so
     plain alpha blending is exact with any light per face. One invocation per row writes two commands at the
     row's rank into the ordered command buffer: the faces before the camera's X forward, then the rest reversed
     (the split comes from the row offsets, clamped to the row's count, since rows outside the region are not
     meshed and their offsets never written; the reversed command gets its mirror value). 32768 commands, many
     empty; command i has `baseInstance` i + 1, past the reserved mirror entry.
4. Updates: `CloudRenderer.fieldChanged()` regenerates both snapshots completely (from the current morph time and one
   step later) and remeshes the whole field on the next frame; also when the morph speed changes. Morphing:
   `client/CloudTicker` (FML client tick, registered by `ClientProxy`) calls `CloudRenderer.tick()` once per tick while
   a world is loaded and the game is not paused; it advances the morph time by `Config.morphSpeed * 0.005` per second of
   game time (0.00025 per tick at the default speed 1). The time goes to `generate.comp` as the noise's gradient
   rotation in radians, folded into 0..1000 for float precision as a triangle wave (up, then down), so it never jumps;
   every 1000 units (56 hours of play at the default speed) the clouds just morph backwards for a while. With psrdnoise
   the rotation repeats every 2 pi, so the clouds return to the same shape every 21 minutes at the default speed.
   Snapshots are `Config.interpolationTicks` ticks apart (default 40). While the speed is not 0, the voxels are
   interpolated and the whole field remeshed once per tick (20 per second, independent of the frame rate; the change per
   tick is far below one opacity step), and a third snapshot, one step after the second, is generated as far as the
   interval has progressed, in whole workgroups of 8 rows, so its cost is spread over the interval's ticks. When the
   morph time reaches the second snapshot, the three move on by one (the textures rotate; the old first one becomes the
   new third), so the interpolation only ever uses complete snapshots.

Lighting is a height ramp only: `0.88 + 0.12 * smoothstep(height)` times Minecraft's cloud colour.

## Code conventions

- Shaders: GLSL 330 for vertex/fragment, 430 for compute and `mesh.vsh`. Shared shader code is linked in as a
  separate shader object with a prototype in the main file (e.g. `noise.glsl`, see `Shaders.createComputeProgram`).
- Javadoc `/** */` comments with `{@link}` / `{@code}`; comments explain the why.
