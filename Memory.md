# Clouded Horizons Project Memory

## Project

The project is expected to run with:

- Angelica
- LWJGL3ify
- Modern OpenGL
- Mixins

Rendering code and mixins must be compatible with that environment.

## Working Rules

- Cloud dimensions are specified in cloud voxels, not Minecraft blocks.

- Do not access the web or make network requests.
- Do not stage files in Git unless the user explicitly requests it.
- Do not compile or build the Minecraft project unless the user explicitly requests it.
- Develop the cloud implementation as a clean-room design.
- Record the origin of important requirements, ideas, algorithms, and implementation decisions in `Sources.md`.

## Current Repository State

- The original starter-mod identity has been changed to Clouded Horizons.
- The Forge entrypoint is `com.cloudedhorizons.CloudedHorizons`.
- Common and client proxy classes are under `com.cloudedhorizons`.
- Forge configuration support exists in `Config.java` and is loaded during pre-initialization.
- The current configuration contains a general `enabled` option.
- Mixin support is enabled in `gradle.properties`.
- The configured mixin package is `com.cloudedhorizons.mixin`.
- Cloud replacement (GPU, needs OpenGL 4.3; the mesher version has not been built yet):
  `MixinRenderGlobal` cancels `RenderGlobal.renderClouds` at the HEAD in surface worlds when `Config.enabled` is on,
  and calls `client.CloudRenderer`. The field is `FIELD_SIZE` 2560 x fieldHeight x 2560 voxels of 8 blocks, centred
  on X/Z 0 and limited by `GL_MAX_3D_TEXTURE_SIZE` (rounded down to whole 32-voxel chunks).
  1. Generation: `generate.fsh` + `noise.fsh` write one layer per draw into an R8 3D texture laid out x,z,y. This is
     spread over frames (4 layers per frame), with a new pass at most every 2 ticks while morphing. Field changes queue
     a pass, and a height change reallocates and regenerates everything at once.
  2. Meshing (replaced the raymarcher on 2026-09-26, so LODs can be added later): after each complete pass,
     `mesh.comp` (compiled twice: count, and `EMIT`) and `mesh_scan.comp` build one face per solid voxel side next to
     empty space. There is no greedy merging yet. Faces are grouped per chunk of 32x32 voxel columns, and each chunk
     has a range in the face buffer (capacity `MAX_FACES` 2^26 at 8 bytes = 512 MB (raised from 2^24 after a 23.7M-face overflow at high softness); overflowing faces are dropped) and
     its own indirect draw command. The count pass does atomics per chunk (a workgroup of 8x8x4 lies in one chunk),
     the scan (one workgroup of 1024) does a prefix sum, writes the draw commands and resets the counters, and the
     emit pass writes the faces. Face = uvec2(x | z<<12 | y<<24, dir).
  3. Drawing: `mesh.vsh` (vertex pulling from the SSBO via gl_VertexID, 6 vertices per face) + `mesh.fsh`,
     two `glMultiDrawArraysIndirect` calls over all chunks with back-face culling, then a fullscreen resolve. `MixinEntityRenderer` raises the
     far plane of the world projection (the `gluPerspective` call in `setupCameraTransform`, argument only; `farPlaneDistance`
     and fog stay as they are) to `CloudRenderer.getFarPlane()` (the field diagonal, about 29000 blocks). Before this,
     depth clamp was used, and all faces beyond the far plane got the same depth: a visible line and wrong faces. A
     separate cloud framebuffer with logarithmic depth was considered as the fallback if far clouds z-fight.
  4. Translucency: the R8 texture holds opacity, 1 above the threshold and a translucent shell outside it,
     `max((sum - (threshold - softness)) / softness, 1/255)` for sums in (threshold - softness, threshold]
     (`Config.softness`, key `clouds.softness`, default 0.1, editor row after Cutoff, slider 0..0.5, field 0..10).
     Every non-empty voxel gets faces toward non-opaque neighbours, so translucent voxels are full cubes (user
     request after the shell-only version looked wrong). Opacity is
     stored in face.y bits 8..15. Opaque faces draw to the current destination with depth writes. Translucent faces
     use weighted blended order-independent transparency in one RGBA32F target: R accumulates `light * alpha * weight`,
     G accumulates `alpha * weight`, B accumulates `-log(1 - alpha)`, with `weight = 0.01 + alpha^2`.
     `cloud_composite.fsh` resolves `uColour * R/G` and `1 - exp(-B)` over the destination once. All channels use
     ordinary additive blending; no indexed blend or colour-mask operations and no use of lightmap texture unit 1. This is an approximation to sorted
     transparency; it removes dependence on arbitrary compute emission order, apart from floating-point rounding.
     The destination's world + opaque-cloud depth is copied to DEPTH_COMPONENT32F and tested in the translucent
     fragment shader. The screen targets are resized with the viewport (20 bytes/pixel total); the depth copy path
     assumes a single-sample source framebuffer. State protection encloses generation, allocation, meshing and drawing,
     restoring the actual read/draw framebuffer bindings, viewport, global blend/mask state, texture/sampler bindings
     on unit 0 and three SSBO bindings. The old hook's white fixed-function colour reset is preserved for hand/GUI
     rendering. Use global GL entry points consistently with Minecraft/Angelica's state tracking. Generation also restores the actual
     incoming framebuffer and viewport instead of assuming the vanilla target.
     Lighting is now one continuous height-based ambient ramp for both passes, `0.88 + 0.12 * smoothstep(0, 1, h)`,
     where h is interpolated voxel Y / field height. It multiplies Minecraft's cloud colour, preserving day/weather
     tint. There is no axis/sun-normal darkening, opacity-gradient normal, or shell-facing exemption/flag. It provides
     gentle layer-bottom shading, not local cloud self-shadowing. Both shader variants come from the same material;
     the translucent variant writes packed light/weight/optical depth instead of display RGB.
     The user's first in-game test of the initial two-target rewrite produced a green hand/GUI and reddish glowing
     clouds. The single-target/global-state correction removes the suspected cache-conflict paths and restores the
     omitted white colour reset; it has not been retested in game.
     Offline mathematical checks passed (all R8 alpha values, equal-colour stacking, shuffled layer order, light
     bounds, 5200-layer float32 sums). The single-target correction also passed algebraic equivalence checks for all
     255 translucent R8 values, stacks up to 5200 layers, and neutral/warm/cool tints. `git diff --check` passed.
     The agent has not built, compiled shaders or run the game.
     Pending in-game checks: softness 0 / 0.1 / 0.5, looking from below/above/inside, terrain intersections, moving
     across chunk boundaries, field heights 1 / 24 / 128, day/night, window resizing, and Angelica render-state recovery.
  5. Overflow check: `mesh_scan.comp` writes the total face count into `chunks[0].pad`; `CloudRenderer.checkFaceCount`
     reads it back after each meshing (a small sync), warns in the log (at most every 5 s) when it exceeds
     `MAX_FACES`, and `/clouds faces` shows the last count. Large softness overflowed the old 2^24 buffer (23.7M faces).
  The shaders are in `assets/cloudedhorizons/shaders`: GLSL 330, and 430 for compute and `mesh.vsh`.
- The mod compiles against the LWJGL3 API through lwjgl3ify, so use LWJGL3 method names (`glGetFloatv`,
  `glUniformMatrix4fv`).
- The clouds morph in place: `CloudRenderer` advances a noise time phase by game time multiplied by `morphSpeed`
  (default 0.02 per second) and regenerates the volume every 2 ticks. There is no wind or translation, per the user.
  The client command `/clouds morph [speed]` gets or sets the speed, and `/clouds height [y]` gets or sets the
  volume's base Y (default 160; placement only, no regeneration). The command is registered in
  `ClientProxy.init`.
- `/clouds flyspeed [speed]` gets or sets the local player's creative fly speed (vanilla default 0.05). In
  singleplayer it also sets the integrated server's player, so it is saved to the player's abilities in level.dat.
  On a remote server it is client-side only.
- Dev hack `MixinEntityPlayerSP`: scales the creative-flight rise/sink impulse (vanilla 0.15 per tick) by
  flySpeed / 0.05, so fly speed also affects vertical flight.
- Cloud height and morph speed are saved in the Forge config (category `clouds`, keys `height` and `morphSpeed`).
  `Config.saveClouds()` writes them whenever a `/clouds` command sets a value.
- `gradle.properties` `mixinsPackage` is relative to `modGroup` (`mixin`, not the full package).
  The mixin config is `src/main/resources/mixins.cloudedhorizons.json`.
- A first web demo exists at `webdemo/index.html` (single file, WebGL2, no dependencies). It has not yet been
  verified in a browser by the agent.

- ModularUI2 (`com.github.GTNewHorizons:ModularUI2:2.3.91-1.7.10:dev`) is an `api` dependency, and the mod requires
  `modularui2`. `client.CloudEditorScreen` (a `CustomModularScreen`) is the start of the cloud editor. Its first
  parameter is a Height text field (`LiveNumberField`), which applies every valid edit immediately. It sets the
  field height in voxels (`Config.fieldHeight`, config key `clouds.fieldHeight`, default 24, range 1..128), not the
  base Y. `CloudRenderer` reallocates and regenerates the 3D texture when it changes. Noise layers: the field value is the sum over up to 8 layers (`Config.noiseLayers`,
  `NoiseLayer`) of `snoise4(voxel / scale, time + shift_i) * multiplier + offset`, and the global cutoff is applied to
  the sum. Per layer: scale X/Y/Z (voxels), multiplier, offset. Global: height, cutoff, edge fade, morph speed, base Y.
  Each layer samples a different region of the noise (a fixed 4D shift per layer index). Config: `clouds.layerCount`
  plus categories `clouds.layer1..N` (scaleX/Y/Z, multiplier, offset); old single-layer keys (`noiseScaleX/Y/Z`,
  `noiseMultiplier`, `noiseOffset`) are migrated into layer 1 on load. In the editor, global rows come first, then a
  layer bar (number buttons select a layer, "+" adds one octave finer: half the scale and multiplier of the last
  layer, "-" removes the selected one; the screen is reopened to rebuild), then the selected layer's rows. The edge
  fade's ramp top is the sum of `0.97*|mul| + offset` over the layers. `CloudRenderer.fieldChanged()` is public so the
  editor can signal layer edits. Cutoff (`Config.cutoff`, key `clouds.cutoff`, default 0.3, slider -1..1, field -10..10) is a global editor row; a
  voxel is solid where the summed layers are above it. Edge fade (`Config.edgeFade`, key `clouds.edgeFade`, voxels, default 0, slider 0..32, field
  0..128) raises the threshold from the cutoff to at least 0.97 at the outermost voxel layers, which are forced empty.
  The effective fade width is limited to half the field height. The endpoint (0.6 before the noise was rescaled to [-1, 1], now 0.97) was chosen after a local sample of
  the shader's simplex noise peaked near 0.55; after rescaling, 30M samples (seeds 0, 1, 12345) show extremes of about ±0.97, std 0.278, |n| percentiles 50/90/99/99.9% = 0.16/0.48/0.75/0.86; the prior ramps to a bias of 2 and then a cutoff of 1.0 emptied most
  of the fade band. Each editor row has a label, a text field for exact values and a MUI2 `SliderWidget`
  for quick testing, and both edit the same value. Scale sliders round to 2 decimals. The height slider covers 1..128 and the scale sliders 1..256; the
  scale text field accepts 0.1..100000. `CloudRenderer` setters only mark the config dirty (`saveLater`), and
  `saveIfDue` writes it at most once per second from the render loop. The field is cut off below the base and above base + thickness. `client.KeyBindings` registers "Open Cloud Editor" (default K,
  rebindable in Controls) and opens the screen with `ClientGUI.open`. The MUI2 API usage was written from memory, not
  checked against the jar, and has not been compiled.
- Presets: `client.CloudPreset` imports/exports all editor settings as a `*.clouds.txt` text file (`key = value`
  lines for height, cutoff, softness, edgeFade, morphSpeed, baseY, plus one `layer = scaleX, scaleY, scaleZ,
  multiplier, offset` line per noise layer; `#` comments; invalid files apply nothing). The editor's title row has
  "Import" and "Export" buttons that open native LWJGL3 TinyFileDialogs in `.minecraft/cloudpresets`; the result
  message is shown in the editor's bottom row. Demo presets are in `run/client/cloudpresets/test`. The original
  button code was lost uncommitted on 2026-09-26 (hard reset) and re-added on 2026-09-28; not yet compiled or tested.
- Layer visibility (2026-09-28): `NoiseLayer.visible` (config key `clouds.layerN.visible`, default true; preset
  `layer = ..., hidden`). A hidden layer keeps its settings and index (so its noise region), but `CloudRenderer`
  uploads its multiplier and offset as 0, so it adds nothing to the sum or to the edge fade peak. The editor has a
  "Visible" On/Off row for the selected layer, after the layer bar; hidden layers are dark gray in the layer bar.

## Agreed Cloud Direction

The first major deliverable is an offline, dependency-free WebGL2 demo for experimenting with procedural voxel
cumulus clouds.

### Web demo design (webdemo/index.html)

- Rebuilt from scratch on 2026-09-26 as the start of the real cloud build. The old column field, height profile,
  presets, wind and minimap were removed.
- The world is a square field, 10000 blocks by default, and uses a voxel grid whose voxel edge is an integer number
  of blocks (8 by default). The GPU 3D texture size limit sets the smallest allowed voxel size.
- Field: one octave of 4D simplex noise, `snoise4(worldPos / NOISE_SCALE, morphPhase)`. A voxel is solid when the
  noise is above `cutout`. `NOISE_SCALE` (256 blocks) and the seed are fixed constants.
- Morphing: `morphPhase += dt * morphSpeed` (default 0.02/s, like the mod). No wind. The volume is rebuilt every
  `REGEN_MS` (120 ms) while morphing.
- The UI has only Grid sliders (world size, voxel size, base, thickness), Field sliders (cutout, morph speed), Render
  sliders, and debug toggles.
- Passes: voxel layers (R8 3D texture, laid out x,z,y), then coarse occupancy (8x4x8) for empty-space skipping.
- Rendering is a fullscreen DDA raycast with coarse skipping, face shading, traced sun shadows (also cast on the
  ground), and per-face voxel AO and fog.
- The mod uses the same field. The simplex noise is in its own shader, `shaders/noise.fsh`, which is compiled as a
  separate fragment shader object and linked into the generate program (`createProgram` takes several fragment
  shaders). `generate.fsh` only declares the `snoise4` prototype and takes the cutoff and noise scale as
  uniforms. The morph phase (`uEvolve`) is used at x1, as in the demo.

## Temporary Features

- Torch fog (2026-10-06, temporary). The user wants a fog effect that torches spawn (the torch is only a spawn point).
  History the same day: particles (rejected), analytic glow halos (rejected, "not really doing much"), raymarched
  dense fog balls ("very cool"), now low ground fog with jagged edges (user request). `client.TorchFogRenderer`,
  registered on the Forge event bus in `ClientProxy.init`, draws a fullscreen pass on `RenderWorldLastEvent` (after
  the world, before the hand) with `torch_fog.vsh`/`torch_fog.fsh`. Every 10 ticks it scans loaded chunk sections
  within 48 blocks horizontally and 24 vertically for `Blocks.torch` and keeps the 16 nearest flame positions (offsets
  from `BlockTorch.randomDisplayTick`), each with a ground height: the top of the first block that blocks movement at
  or below the torch block, up to 16 blocks down (else the torch's own level), uploaded as `uGround`. It copies the
  scene depth to its own DEPTH_COMPONENT32F texture. Per torch the fog is a flat disc on the ground: radius 20 with
  a noisy outline (+-8 blocks), top at 2.5 x (0.3..1.7) blocks with its own noise, 2 blocks below ground, narrow
  edge ramps (1.2 outline, 0.35 top) for crisp, jagged edges; the edge noise is 3-octave value noise over x/z, with
  time as the third coordinate so the edges creep. The ray is limited to the union of the patches' bounding boxes and the
  scene depth and raymarched in 48 jittered steps, extinction 0.25 per block times drifting billow noise. Lighting
  per step: ambient (desaturated `World.getFogColor`, scaled by daylight and the sky light at the camera, minimum 4%)
  plus each torch's 1/(d^2 + 0.5) light, flickering, attenuated by exp(-0.25 d). Output is premultiplied
  (scene * transmittance + light). No occlusion by walls. `CloudRenderer.createProgram` became package-private for it.
  Not built or tested in game. Remove the class, both shaders and the registration line to drop it.
