# Cloud mesh performance

Ideas to cut down the cloud face count and GPU memory, with measurements. Nothing here is implemented yet.

All numbers come from `tools/mesh_harness.py` (the mod's real generate/mesh shaders, run headless on Mesa
llvmpipe) with `run/client/config/cloudedhorizons.cfg` as of 2026-12-08: field height 85, cutoff 0.42,
softness 0.1, edgeFade 6, 3 layers (64/32/64 x1, 28/16/28 x0.45, 12/8/12 x0.2). llvmpipe limits the field to
2048 x 2048 voxels (in game 2560 x 2560 where the GPU allows it, about 1.56x the faces). Option prototypes were
simulated on the real voxel field in numpy or with a scratch copy of `generate.fsh`; the mod is unchanged.

## Where the faces come from

| Setting | Faces | Note |
|---|---|---|
| Current cfg | 106.4M | over the 67.1M face buffer (`MAX_FACES` 2^26); the excess is dropped |
| Same, softness 0 | 14.3M | |
| cumulusupstream preset (height 32) | 22.4M | 79% translucent |

- 87% of the faces are translucent shell faces. Height is not the main problem, the shell is.
- Opaque voxels only get faces toward non-opaque neighbours, so cloud interiors are already culled: 0.54 faces per
  opaque voxel. Shell voxels are full cubes: 5.23 faces per shell voxel (512^2 sample).
- The shell is a band in noise value (`cutoff - softness` .. `cutoff`), so its volume, not the cloud surface,
  sets the face count. Shell volume is 0.64x the opaque volume; only 47% of shell voxels touch an opaque voxel
  (the rest are halos and loose blobs where the noise came close to the cutoff). Average shell thickness is only
  about 1.5 voxels.
- Faces by distance from the field centre (variant "within 2 + shared faces", 55.1M total):

  | Distance (blocks) | Opaque | Shell | Share |
  |---|---|---|---|
  | 0-512 | 0.0M | 0.1M | 0.2% |
  | 512-1024 | 0.1M | 0.4M | 0.9% |
  | 1024-2048 | 0.6M | 1.6M | 3.9% |
  | 2048-4096 | 2.1M | 6.1M | 14.9% |
  | 4096-8192 | 8.4M | 24.0M | 58.7% |
  | 8192-edge | 3.1M | 8.7M | 21.4% |

  95% of the faces are more than 2 km away, where a voxel (8 blocks) is a few pixels.

## Ideas

### 1. Shared shell faces (no visual change)

Two neighbouring shell voxels A|B each emit a face on their common boundary; back-face culling discards one per
view, but both are stored and processed. Instead:

- `mesh.comp`: for a shell/shell pair only the face in the positive direction (+X/+Y/+Z) is emitted; the other
  voxel skips its face. Same rule in the count and EMIT passes, so the scan and chunk ranges are unchanged.
- The neighbour's opacity goes into the free bits 16..23 of `face.y` (0 for a shell face toward empty space).
- Translucent pass without back-face culling (opaque pass keeps it). `mesh.fsh` picks the opacity with
  `gl_FrontFacing`: front = ray enters the owning voxel (bits 8..15), back = ray enters the neighbour
  (bits 16..23); 0 means `discard` (looking from inside the shell into empty space, today culled).
- Same fragments with the same opacities, and the weighted blended transparency is order-independent, so the
  image is the same. Lighting uses only height; if it ever uses normals, back faces need a flipped normal.
- Cost: no extra texture reads, one branch in the fragment shader, some extra discarded fragments for outer
  shell faces seen from behind.
- Saving: 106.4M -> 70.5M (-34%); with idea 2: 78.1M -> 55.1M.

### 2. Shell only near a core

Drop shell voxels that are not within 2 voxels of an opaque voxel. Removes loose translucent blobs (the faint
"checkerboard" puffs) and thick halos; soft edges stay.

| Variant | Faces | + shared faces | Extra reads in `mesh.comp` |
|---|---|---|---|
| Directly next to a core (6 neighbours) | 50.4M | 40.4M | none (already read), but edges turn hard and pixelated |
| Within 2, along the axes | 78.1M | 55.1M | 6 |
| Within 2, diamond | 80.7M | 56.4M | 18 |

The distance could become a setting. Comparison: `clouds_shell_options.png` (top left today, top right next to
core, bottom left within 2 diamond, bottom right gradient shell W=1).

### 3. No shell beyond a distance

About 2/3 of the far faces are shell. Without shell beyond 2 km about 16M faces remain, beyond 1 km about 15M
(with ideas 1 and 2). One distance check per chunk in `mesh.comp`. Far shell edges turn hard; needs a far
screenshot to judge. Depends on the player position (see "Field follows the player").

### 4. Distance LOD

Coarser voxels per distance ring: each doubling of the voxel size quarters the faces per area. Estimates
(faces / 4 per level, not meshed):

- 2x/4x/8x from 1/2/4 km: about 2.4M faces.
- 2x/4x/8x from 512/1024/2048 blocks: about 1.2M faces.
- 2x/4x/8x from 1/2/4 km plus no shell beyond 1 km: about 1.1M faces.

The mesher reads the texture at coarser steps; generation stays. Needs seam handling between levels and
remeshing of chunks that change ring when the player moves. Largest change, largest saving.

### 5. Frustum culling of chunks

Not done yet: `drawClouds` draws all chunks with one `glMultiDrawArraysIndirect` per pass, with no visibility test.
The per-chunk draw commands make it cheap to add: a tiny compute pass per frame (one invocation per chunk, 4096 at
2048^2) tests each chunk's box (32 x 32 voxels x field height) against the view frustum and sets that chunk's
`instanceCount` to 0 or 1. Counts and offsets stay on the GPU, so no readback. Saves vertex and raster work for
chunks off screen (how much depends on the view; not measured), not memory or meshing.

### Field follows the player

The field is fixed around world 0,0 (about 8 km to each side) and meshed once per generation. Ideas 3 and 4 need
distances to the player, so chunks must be remeshed when they change ring, and the field should eventually follow
the player; today a player 8 km from the origin is at the edge of the clouds.

## GPU memory

Today the clouds hold about 1.07 GB of VRAM at 2560 x 2560 x 85 (not measured, computed from the allocations):

| Allocation | Size | Note |
|---|---|---|
| Face buffer | 512 MB | fixed `MAX_FACES` 2^26 (67.1M faces) x 8 bytes, independent of the actual face count |
| Voxel texture | 557 MB | R8 3D texture, 1 byte opacity per voxel: 2560 x 2560 x field height 85 |
| Screen targets, chunk records, draw commands | small | 20 bytes/pixel; 16 bytes per chunk each |

The voxel texture is the cloud volume itself, not an image: `generate.fsh` writes the opacities, `mesh.comp`
reads them (with the 6 neighbours) to build the faces. Drawing only uses the face buffer.

### Face buffer

- **4-byte faces (halves the buffer).** Faces are grouped per chunk of 32 x 32 columns, so a face only needs its
  position inside the chunk: x 5 + z 5 + y 7 (height <= 128) + dir 3 + opacity 8 = 28 bits. The vertex shader gets
  the chunk from the draw command: `mesh_scan.comp` writes the chunk index into `baseInstance`, read through a
  per-instance vertex attribute with divisor 1 (core GL, no `gl_DrawID`/`ARB_shader_draw_parameters` needed).
  With shared shell faces (idea 1) a second opacity is needed: 6 bits each (rounding to 4 levels barely changes the
  look, see "Rounded opacity") gives 5 + 5 + 7 + 3 + 6 + 6 = 32 bits. 512 MB -> 256 MB at the same capacity.
- **Size the buffer to the face count.** The count and scan passes know the total before the emit pass. Read it back
  between scan and emit (today `checkFaceCount` reads it after emit) and grow the buffer when needed, with
  headroom. Saves nothing at 106M faces, but turns every face reduction above into freed memory: 16M faces at 4 bytes
  = 64 MB, distance LOD = under 10 MB.

### Voxel texture

Already 1 byte per voxel, so packing does not help. Options:

- Lower field height: the texture scales with it, and the shell is only about 1.5 voxels thick.
- Coarser storage in the distance, together with distance LOD (idea 4): each doubling of the voxel size quarters
  the voxels per area.
- Generate and mesh per chunk with a small scratch volume instead of the whole field. Conflicts with generation
  spread over frames while morphing; the alternative, noise evaluated inside `mesh.comp`, costs about 7 noise
  evaluations per voxel instead of 1. Largest change.

## Measured and ruled out

### Gradient-scaled shell

Shell width in voxels instead of noise units: distance to the surface `d = (threshold - n) / |grad(n - threshold)|`
(including the edge-fade threshold change in y), `alpha = 1 - d / W`. Prototype with central differences:

| W (voxels) | Faces | + shared faces | Generation |
|---|---|---|---|
| 1 | 69.8M | 51.3M | 6.5x slower |
| 2 | 169.5M | 105.4M | 6.5x slower |
| 3 | 305.9M | 180.3M | 6.5x slower |

The shell is already only about 1.5 voxels thick on average, so a fixed width barely helps; the cost comes from
every shell voxel being a full cube. Forward differences would be about 4x, analytic simplex derivatives about 2x,
still not worth it. W=1 looks close to today.

### Rounded opacity + merging

Round the shell opacity to a few levels so neighbouring faces with the same direction and opacity merge into runs
(side faces vertically, top/bottom faces along X, the variant a GPU mesher can do cheaply):

| Shell | Rounding | Faces after merging |
|---|---|---|
| Today (106.4M) | none | 100.1M (-6%) |
| | 16 levels | 95.5M (-10%) |
| | 8 levels | 90.7M (-15%) |
| | 4 levels | 81.6M (-23%) |
| Within 2 (78.1M) | none | 71.9M |
| | 4 levels | 62.9M |

The look barely changes even at 4 levels (`clouds_opacity_rounding.png`: top left today, top right 8 levels,
bottom left 4 levels), but runs stay short: the shell is thin and curved, and opaque faces are only about 9-14M.
Merging also conflicts with shared faces (both opacities would have to match). It adds mesher complexity and
T-junctions (possible pixel cracks). Could pay off later for the opaque surface with much larger, flatter clouds.
Full 2D greedy merging was not measured; it is hard to do on the GPU.

## Suggested order

Each step on its own, checked with harness screenshots against today's images:

1. Shared shell faces: no visual change, 106M -> 70M.
2. Shell within 2 voxels of a core (axis variant): about 55M.
3. No shell beyond about 2 km: about 16M.
4. Distance LOD, together with deciding how the field follows the player: about 1-2M.
