# Render comparison against the reference clouds

Runs the mod's real shaders offscreen on Mesa (surfaceless EGL, GL 4.6; on the GPU, or on llvmpipe without one),
without Minecraft, and compares the result with the reference mod's screenshots in the repository root (`*_theirs.png`,
`*_their.png`, `their_above.png`). The cloud types are the same JSONs as the reference's, from `run/client/cloudtypes/`.

- `run.py <out> [key=value ...]`: one LOD level centred on the camera. Fills the region map itself (one square
  region, weights as `resolve.comp`), runs `generate.comp` + `noise.glsl` for its noise tiles and `combine.comp`,
  and saves the opaque voxels as `<out>.npy`. Keys: `type`, `units` (voxel size in level-0 voxels, default 2), `size`
  (columns, default 768), `radius` (render distance, 700), `fade` (distanceFade, 350), `thin` (1.5), `drop`, `region`,
  `seed`, `time`, `shaders`.
- `draw.py <dump> <size> <units> <out.png> [key=value ...]`: builds the faces from the dump as `mesh.comp` does
  (opaque only, no translucent fade) and draws them with `mesh.vsh`/`mesh.fsh` into an offscreen framebuffer. Keys:
  `eye` (blocks, x/z from the field centre, y from the field bottom), `pitch` (degrees, > 0 looks up), `yaw`, `fov`,
  `type`, `storm` (overrides the type's storminess), `shaders`.
- `compare.py [fade=280]`: nimbostratus, stratus and cumulonimbus (below and above) next to the reference shots,
  into `compare.png`; dumps and views go to `out/`.
- `gl.py`: the minimal EGL/GL bindings through ctypes.

Needs Python 3 with numpy and Pillow, and Mesa's libEGL. A run takes about 10 s per type.

Limits:

- Only the shaders are the mod's. Uniform setup, region map and face building are copies in Python; keep them in
  step when the shaders' inputs change.
- No translucent faces, LOD blending, morphing or moving regions; one level only.
- Timings only say something about the GPU when it runs on one (the renderer is in `run.py`'s output), not llvmpipe.
- The reference shots are perspective views from arbitrary cameras and seeds; compare looks, not shapes.
