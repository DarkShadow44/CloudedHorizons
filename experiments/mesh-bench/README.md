# Mesher benchmark without Minecraft

Runs the mod's real shaders offscreen on the GPU (surfaceless EGL, bindings from `../render-compare/gl.py`) in the
scene of `/clouds benchmark`: all LOD levels of the benchmark's region with translucent shells, then
`mesh_select.comp`, `mesh.comp` and `mesh_scan.comp` as `CloudMesh.build` runs them, with a timer around each pass
and around `combine.comp`. Takes a few seconds, so mesher ideas can
be tried without building the mod. At 1d341f0 it was within 2 % of the game's times (camera `centre`).

`python3 bench.py [key=value ...]`:

- `lod` (32), `reps` (15).
- `type` (`cumulonimbus`): a built-in cloud type or one from `run/client/cloudtypes/`, such as `cumulus_cauliflower`.
- `camx`, `camy`: the camera in level-0 voxels, from the region's centre and above the field bottom. The default is
  `centre`; `camx=-3385 camy=-1.25` is `edge`, `camx=-4860` is `outside-12000`.
- `wrap` (0): the texel of each level's voxel 0, a multiple of 64, as after the level moved. The faces stay the same.
- `shaders`: a folder with other versions of the mesher's shaders and `combine.comp`, with the same inputs.
- `save=file.npz` and `compare=file.npz`: keep the faces and commands, and check that another version gives the same.
  Opaque faces are in any order inside their lists, so they are compared as a set.

`python3 draw.py [key=value ...]` then also draws the clouds as `CloudMesh.draw` does and times each
step. It takes the options above, and:

- `pitch` (0): the camera's, looking east; negative looks up. `under-up-35` is `camx=-2735 camy=-7.5 pitch=-35`.
- `width` (3840), `height` (2160), and `half` (1): the translucent faces at half resolution, or 0 for full.
- `cull` (1): 0 draws the whole list, without `face_cull.comp`.
- `near` (1) and `depth` (`0x81A6`, 24 bits; `0x88F0` has a stencil buffer): the depth buffer's precision.
- `maxfaces`: a smaller face list, to see what happens when it is full.
- `image=file.npy` and `reference=file.npy`: keep the image, and compare it with that of another version.

Now and then a run measures one section at twice its time: repeat it.

Fix the GPU clock first (`Architecture.md`, Measurements) and close other programs that use the GPU. Needs Python 3
with numpy, Mesa's libEGL and `run/client/cloudtypes/cumulonimbus.json`.

Limits: the uniform setup is a copy of the Java code in Python, keep it in step. No drawing, no morphing, and other
noise seeds than in the game, so the face counts differ by a few percent.
