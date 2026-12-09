# Clouded Horizons Sources and Provenance

This file records where project requirements, ideas, and implementation decisions came from. Add an entry whenever a
new external fact, user requirement, algorithm, visual reference, or substantial design decision enters the project.

## Source Labels

- **User requirement:** Directly specified by the user.
- **Agent proposal, user approved:** Independently proposed by the agent and subsequently approved by the user.
- **Local repository:** Observed in files already present in this repository.
- **Experiment:** Learned from an original experiment performed for this project.
- **Web source:** Learned from a specific web page. Record the page title, site, URL, access date, and the exact idea or
  fact used. Web sources must not be consulted while the project's no-web rule is active.

## Provenance Ledger

### Project identity and environment

- **User requirement — 2026-09-26:** Rework the starter mod into a mod named Clouded Horizons.
- **User requirement — 2026-09-26:** The runtime environment uses Angelica, modern OpenGL, and LWJGL3ify.
- **User requirement — 2026-09-26:** Enable mixins and include Forge configuration support.
- **Local repository — 2026-09-26:** The starter project targets Minecraft 1.7.10 and Forge 10.13.4.1614, as recorded
  in `gradle.properties`.
- **Agent proposal, user approved — 2026-09-26:** Use `cloudedhorizons` as the mod ID and
  `com.cloudedhorizons` as the root Java package.

### Process and clean-room requirements

- **User requirement — 2026-09-26:** Do not use web access at all.
- **User requirement — 2026-09-26:** Reproduce the desired general visual result without access to screenshots, code,
  or other materials from the mod that inspired it; reach the result through original experimentation.
- **User requirement — 2026-09-26:** Maintain `Memory.md` for project state and this file for idea provenance.
- **User requirement — 2026-09-26:** Provenance descriptions should distinguish ideas suggested by the user, ideas
  proposed by the agent and approved by the user, and facts obtained from named web sources.

### Voxel cloud web demo

- **User requirement — 2026-09-26:** Build a web demo for experimenting with 3D voxel clouds. The clouds are derived
  from a field, and the field morphs over time, which morphs the clouds. Noise is sampled and turned into voxel or no
  voxel. The field covers about 10000 blocks on X/Z, each cloud voxel is a multiple of a Minecraft block, and the
  field can be shaped with parameters.
- **Agent proposal — 2026-09-26 (not yet approved):** A split into a 2D column field and a 3D voxel field, a
  `clamp(cov*tower) - h^roundness` height profile, a flat base achieved by preventing detail from adding volume near
  h = 0, and time evolution through wind translation plus a noise time axis. Also a coarse occupancy grid for
  DDA empty-space skipping, and PCG-style integer hashing for gradient noise. All of these come from the agent's
  general graphics knowledge; no web sources were used.

### Minecraft cloud smoke test

- **User requirement — 2026-09-26:** Add a simple static cloud render in Minecraft as a smoke test for custom clouds,
  and disable vanilla clouds.
- **Local repository — 2026-09-26:** The hook point `RenderGlobal.renderClouds(float)` and its caller
  `EntityRenderer.renderCloudsCheck` were taken from the decompiled sources in `build/rfg/minecraft-src`.
- **Agent proposal — 2026-09-26:** A HEAD-cancel mixin, and a static blob field drawn with the Tessellator.
- **User requirement — 2026-09-26:** Next step: the GPU generates the voxels and the mod just renders them.
- **Agent proposal — 2026-09-26:** Generate a 3D texture with a fragment shader per layer, and render it by
  raymarching inside a bounding-box proxy mesh that writes fragment depth. Both come from the agent's general graphics
  knowledge.
- **Experiment — 2026-09-26:** The GTNH convention plugin resolves `mixinsPackage` relative to `modGroup`; this was
  learned from the user's build error.
- **User requirement — 2026-09-26:** The field morphs the clouds slowly, with no movement or wind. A command
  `/clouds morph` reports the morph speed, and `/clouds morph <float>` sets it.
- **Agent proposal — 2026-09-26:** Advance the morph phase from game-time deltas so it pauses with the game and speed
  changes don't make it jump, and throttle regeneration to every 2 ticks.
- **User requirement — 2026-09-26:** Add `/clouds height [y]`, which works the same way as `/clouds morph` but for the cloud height.
- **User requirement — 2026-09-26:** A hack so fly speed also affects rising and sinking. The hook point (the 0.15
  constant in `EntityPlayerSP.onLivingUpdate`) comes from the local decompiled sources.
- **Experiment — 2026-09-26:** The user saw the clouds drifting in one direction. The cause was that the detail noise's
  time offset was added to its world-Z axis, which translated it. The fix uses 4D gradient noise with time as the
  fourth axis (agent proposal), in both the webdemo and `generate.fsh`.
- **User requirement — 2026-09-26:** Make the cloud settings persistent: mainly height, but also morph speed.

### Simplex cloud field (web demo rebuild)

- **User requirement — 2026-09-26:** Start building the clouds in the web demo from simplex noise. Keep only the
  grid, the render sliders and a cutout slider. Morphing stays, and so does the morph speed.
- **Agent proposal — 2026-09-26:** 4D simplex noise (skewed simplex lattice, corner order by component ranking,
  radial falloff `(0.6 - r^2)^4`) with time as the fourth axis, PCG-hashed unit gradients, a fixed 256-block feature
  size, and a 120 ms rebuild interval. All of these come from the agent's general graphics knowledge; no web sources
  were used.
- **User requirement — 2026-09-26:** Use the same noise in the mod, and put the noise in a separate shader.
- **Agent proposal — 2026-09-26:** Link `noise.fsh` into the program as a second fragment shader object instead of
  pasting the source in with an include preprocessor.
- **User requirement — 2026-09-26:** Add `/clouds flyspeed` to set the player's fly speed.
- **User requirement — 2026-09-26:** The fly speed should persist through the `flySpeed` in level.dat. The agent
  proposed setting it on the integrated server's `EntityPlayerMP`, which saves it.

### Cloud editor UI

- **User requirement — 2026-09-26:** Add GTNH ModularUI2 2.3.91-1.7.10 as an API dependency, and build a small UI
  bound to a configurable key. It will later become the cloud editor.
- **Agent proposal — 2026-09-26:** A vanilla `KeyBinding` (default K) so it is rebindable in Controls, and a
  `CustomModularScreen` opened via `ClientGUI.open`. The MUI2 API names come from the agent's memory of the library.
- **User requirement — 2026-09-26:** The first editor parameter is height (the cloud field's height), as a text
  field that updates the clouds immediately.
- **User requirement — 2026-09-26 (correction):** The editor's height means the vertical extent of the active cloud
  field, which cuts the clouds off below and above, not its base Y.
- **User requirement — 2026-09-26:** Cloud parameters such as height are in cloud voxels, not Minecraft blocks.
- **User requirement — 2026-09-26:** Add noise scale X / Y / Z parameters to the editor.
- **User requirement — 2026-09-26:** Editor parameters have both a text field (for exact values) and a slider (for
  quick testing).
- **Agent proposal — 2026-09-26:** Throttle config saves to once per second so dragging a slider does not rewrite the
  file every frame.
- **User requirement — 2026-09-26:** Make the in-game cloud field 10 times the radius (256 -> 2560 voxels).
- **Agent proposal — 2026-09-26:** Port the webdemo's coarse occupancy skipping (8x4x8 cells) to the mod, spread
  regeneration over frames one 4-layer slab at a time, and clamp the size to `GL_MAX_3D_TEXTURE_SIZE`.
- **User requirement — 2026-09-26:** Make the noise cutoff configurable.
- **User requirement — 2026-09-26:** A setting to smooth the top and bottom of the cloud field.
- **Agent proposal — 2026-09-26:** One edge-fade distance in voxels, implemented as a smoothstep bias subtracted
  from the noise near both boundaries.
- **Experiment — 2026-09-26:** The user saw the smoothstep bias edge fade as still flat and rounding very slowly. It
  was replaced with a linear threshold ramp from the cutoff to 1.0 (agent proposal).
- **User observation — 2026-09-26:** The staged linear ramp to 1.0 still barely improved the top and bottom edges.
- **Experiment — 2026-09-26:** A local Python port of the shader's 4D simplex function sampled 20,000 points with
  seed 1; its maximum was about 0.55 and none exceeded 0.6. The 1.0 endpoint was far outside the observed range,
  so most of the requested fade width was empty. The replacement ramps to at least 0.6, measures from outer voxel
  centers, forces the outermost layers empty, and limits the fade to half the field height (agent proposal).
- **User requirement — 2026-09-26:** Add a multiplier and an offset for the noise to tweak it further.
- **User change — 2026-09-26:** The user edited `generate.fsh` so the edge-fade ramp ends at 0.6 (the measured noise
  peak, about 0.55) and the outermost layers are empty.
- **User requirement — 2026-09-26:** Multiple noise layers. Each layer gets all the noise settings except the cutoff,
  which is global. The layers are summed, then the cutoff decides.
- **Agent proposal — 2026-09-26:** Keep height, edge fade and morph speed global. Give each layer a fixed 4D domain
  shift so layers differ. A new layer is one octave finer (half the scale and multiplier). Layer tabs rebuild the
  screen by reopening it. Old single-layer config keys migrate into layer 1.
- **User requirement — 2026-09-26:** Make the simplex noise span -1..1.
- **Agent analysis — 2026-09-26:** With unit-length gradients, `snoise4` scaled by 27 peaks at about ±0.618 (numerical
  maximisation of `27 * sum t^4 |x|` over the simplex cell, gradients aligned). The scale is now 27 / 0.61823 = 43.674
  in `noise.fsh` and the web demo, and the edge-fade ramp top per layer went from 0.6 to 0.97 (same ratio).
- **Agent measurement — 2026-09-26:** Sampled the rescaled `snoise4` (numpy port, 10M points each for seeds 0, 1,
  12345): extremes about ±0.97, std 0.278, |n| percentiles 50/90/99/99.9/99.99% = 0.16/0.48/0.75/0.86/0.90, about
  0.23% above 0.8. The bell-shaped distribution is expected for simplex noise. The 0.97 fade top matches the sampled peak.

### GPU mesher

- **User requirement — 2026-09-26:** Replace the raymarching with a custom mesher, so LODs can be used later. Do it
  all on the GPU, and render the mesh (the user chose this over CPU-meshing options).
- **Agent proposal — 2026-09-26:** Compute-shader face culling mesher (count, prefix sum, emit), per-chunk ranges and
  indirect draw commands for 32x32 column chunks, vertex pulling from an SSBO, and glMultiDrawArraysIndirect.
  Requires OpenGL 4.3. All of this comes from the agent's general graphics knowledge.
- **Experiment — 2026-09-26:** The user saw a line across the screen, with the shading changing beyond a distance. Cause: depth clamp gave every face beyond Minecraft's far plane the same depth.
- **User decision — 2026-09-26:** Fix it by extending the far plane through a mixin (chosen over the agent's proposal of a separate cloud buffer with log depth).
- **User requirement — 2026-09-26:** Make voxels translucent depending on how close they are to the cutoff, to round
  off the clouds.
- **User decision — 2026-09-26:** Put the translucent voxels outside the opaque shape: opacity ramps from 0 at
  threshold - softness to 1 at the threshold (replacing the first version, which ramped above the threshold).
- **Agent proposal — 2026-09-26:** Translucent voxels only get faces toward empty
  space, opaque voxels toward any non-opaque neighbour. The faces are drawn in two passes, with unsorted alpha blending
  for the translucent pass. This comes from the agent's general graphics knowledge.
- **User decision — 2026-09-26:** The shell-only translucent faces looked wrong (screenshot 2026-09-26_22.47.00).
  Translucent voxels must be full translucent cubes: faces are hidden only by opaque neighbours.
- **User observation — 2026-09-26:** Screenshot `run/client/screenshots/2026-09-26_22.57.34.png` shows large,
  rectangular grey shading patches after the transparency commit; the user confirmed that commit introduced the issue.
- **Agent analysis — 2026-09-26:** The opaque pass used axis-aligned face shading while the translucent pass used
  unshaded white, exposing dark opaque quads through the shell. This comes from the local screenshot and shader code.
- **User observation — 2026-09-26:** Shading translucent cubes by the opacity gradient made them grey. Keep the
  translucent cubes unshaded. The revised agent fix also leaves opaque faces unshaded where they directly border the
  shell, so their lighting cannot show through it as dark rectangles; other opaque faces retain their original
  axis-based lighting.


### Unified cloud lighting and transparency rewrite

- **User requirement — 2026-09-26:** Inspect the last commit and unstaged attempts; rewrite shading because solid
  or translucent cubes still become grey and clouds develop large grey streaks. Reliable rendering takes priority
  over sophisticated shading. This supersedes the earlier workaround of exempting translucent/shell-facing cubes.
- **Local repository / agent analysis — 2026-09-26:** Commit `a479f80` shaded opaque faces by cube axis and sun
  direction (down to 0.595 of the cloud colour), but made translucent faces unshaded. The unstaged shell-facing
  flag added another neighbour-dependent switch. These produce discontinuous lighting at material boundaries.
  Compute atomics also make face order arbitrary; ordinary alpha blending is order-dependent for differently lit
  layers. These are code-level failure mechanisms, not an in-game verification of the reported streaks.
- **Agent design — 2026-09-26:** Replace face lighting with a shared continuous ambient ramp over the field's height,
  0.88 at the base through 1.0 at the top. Evaluate it from perspective-correct interpolated position, independently
  of face direction, opacity and neighbour class. This is intentionally restrained layer shading, not physical
  self-shadowing. Keep Minecraft's day/weather cloud colour and the requested full translucent cubes.
- **Agent design, general graphics knowledge — 2026-09-26:** Weighted blended order-independent transparency:
  additive weighted colour/alpha and multiplicative revealage, followed by one fullscreen resolve. Use bounded
  opacity weights `0.01 + alpha^2` and RGBA32F sums to avoid depth-weight instability with the extended far plane
  and half-float precision loss with thousands of voxel layers. Opaque depth is retained; translucent fragments
  compare against a copy of the actual destination depth. This approximates sorted colour blending while giving
  order-independent equations. No web, external implementation or external assets were consulted.
- **Experiment — 2026-09-26:** Offline Python reference arithmetic: three differently lit layers had a 0.051 colour
  spread across six ordinary blend orders and zero across the new resolve orders. All 256 R8 opacities passed
  single-layer and equal-colour-stack equivalence and same-light opaque-backing checks. Lighting stayed monotonic
  in [0.88, 1]. Twenty shuffled 5200-layer float32 accumulations had maximum colour error 2.5e-6 against the
  double-precision weighted mean. These validate the math, not GPU execution; no project/shader build or game run.


### Transparency render-state regression correction

- **User observation — 2026-09-26:** The first shading rewrite made the hand and GUI green and clouds glow reddish.
- **Local repository / agent analysis — 2026-09-26:** The rewrite removed the previous renderer's final
  `glColor4f(1, 1, 1, 1)` and protected only drawing, leaving generation/meshing outside the state guard. Both are
  corrected. Indexed blend/mask operations and temporary use of lightmap texture unit 1 are suspected additional
  cache-interaction paths under Angelica; there is no local Angelica implementation/runtime trace to confirm the
  exact mechanism. Do not treat this diagnosis as an in-game verified fix.
- **Agent design — 2026-09-26:** Pack weighted scalar lighting, total weight and optical depth into one additive
  RGBA32F attachment. All voxels share the same RGB tint, so factoring tint out until resolve preserves the previous
  weighted-colour result. `sum(-log(1-alpha))` replaces the revealage product, resolved with `1-exp(-sum)`.
  This removes per-attachment blending/masks and the second sampler/lightmap-unit interaction while retaining OIT.
  Use ordinary global GL calls throughout and guard the whole render operation. No external sources were used.
- **Experiment — 2026-09-26:** Offline Python equivalence checks passed for all 255 translucent R8 alpha values,
  empty/single/10/100/5200-layer stacks, neutral/warm/cool tints, and all six permutations of three layers (tolerance
  1e-12). Source checks found no remaining indexed blend/mask calls or lightmap-unit use and confirmed the outer
  state guard and white colour reset. `git diff --check` passed; no build or in-game test was run by the agent.


### Cloud preset import/export

- **User request — 2026-09-28:** Bring back the editor's import/export buttons, which were lost uncommitted in a
  hard reset on 2026-09-26; demo presets are in `run/client/cloudpresets/test`. The surviving untracked
  `CloudPreset.java` (text format, TinyFileDialogs via LWJGL3) was reused; softness export/import was re-enabled
  because the renderer and demo presets use it. No external sources were used.
- **User request — 2026-09-28:** A per-layer visibility toggle that just leaves the layer out of the final sum.
  **Agent design:** upload multiplier/offset 0 for hidden layers instead of skipping them, so the remaining layers
  keep their per-index noise shift and look unchanged; no shader change. No external sources were used.

### Mesh performance (2026-12-08)

- **User requirement — 2026-12-08:** Too many faces; tall clouds are needed; optimisations must be cheap on GPU/CPU
  and should cut translucent faces without changing the look too much.
- **Experiment — 2026-12-08:** `tools/mesh_harness.py` runs the real shaders headless; face counts, the distance
  distribution and the option prototypes in `performance.md` were measured with it.
- **Agent proposal — 2026-12-08:** Shared shell faces, shell near a core, no far shell, distance LOD, chunk frustum
  culling, gradient-scaled shell and rounded-opacity merging (the last two ruled out by measurement). Not yet
  approved for implementation.
- **User question — 2026-12-08:** How to shrink the cloud memory (the 67.1M-face capacity). **Agent proposal:**
  4-byte faces with the chunk index from `baseInstance`, face buffer sized to the count, and options for the voxel
  texture (`performance.md`, "GPU memory"). Not yet approved for implementation. No external sources were used.

### Rain (2026-12-08)

- **User requirement — 2026-12-08:** Work on branch `rain`. Replace the cloud rendering with one big box, 1000 x
  1000 blocks for now, centred at the origin, just for show. It only rains under the cloud. Seeing the rain in the
  distance is wanted later; focus on local rain first. New, shader-based rain that looks much better than vanilla.
- **Local repository — 2026-12-08:** Minecraft 1.7.10 `EntityRenderer.renderRainSnow` calls the world provider's
  `IRenderHandler` weather renderer when one is set; Angelica's `WeatherRenderer` (in `/workspace/Angelica`) returns
  control to vanilla for such handlers.
- **Agent proposal, pending user review — 2026-12-08:** GPU-instanced streak drops in a camera-centred box that
  wraps in world space, screen-space minimum width with coverage-scaled opacity, cyclic ripple splashes, a
  precipitation-height texture for roof occlusion, and clipping to the cloud's footprint and base. Design is the
  agent's own; no external sources were used.
- **User feedback — 2026-12-08:** First in-game rain looked "too slow and uniform". **Agent proposal:** faster,
  size-dependent fall speed, a skewed drop-size distribution, wind gusts, and drifting density patches.
- **User requirement — 2026-12-08:** After the agent outlined common rain techniques (textured/refracting near
  particles, screen-space layers, haze, surface wetness), the user chose to improve the drops first.
- **User information — 2026-12-08:** Angelica has an API for the fog colour (`GLState.getFogColor`).
- **Agent proposal, pending user review — 2026-12-08:** Capsule drops with shimmer and edge glint, fog-coloured
  shading as an approximation of a drop's wide-angle view, mirrored screen-copy refraction for wide drops, and
  camera-relative motion blur. Own design from general knowledge; no external sources were used.


### Rain rework: scale, motion and impacts (2026-12-08)

- **User request:** Review uncommitted changes and rework the rain; vanilla Minecraft rain feels bland, and the
  desired result is immersive shader-based rain. The user also asks what artistic direction to pursue.
- **Local inspection:** The existing prototype already uses instanced capsules, periodic streak shimmer, screen
  refraction, density noise, gusts and flat ripple rings. The cloud box and local-rain-first scope come from the
  earlier user requirements recorded above. No external sources or assets were consulted.
- **Agent design, pending in-game visual review:** Use layered wind-driven storm rain: fine field streaks and a
  separately wrapped foreground volume sharing the same world-space density/gust field. Shorten and vary exposure,
  narrow and taper the cross-section, replace periodic shimmer with broad highlights, gently defocus close drops,
  and soften refraction without constant emission. Replace broad rings with small broken impact crowns and five
  ballistic droplets per impact. Distant curtains and environmental wetness remain proposed follow-up work.
- **Agent correctness changes:** Include spatial advection in the gust's velocity derivative; use noperspective
  screen-shape interpolation with one width for the whole quad; conservatively cull cloud-boundary intersections
  and defer roof clipping to fragments. Restore samplers, blend equations and other changed GL state in finally.
  Gaussian profiles use explicit squaring, avoiding GLSL pow on negative inputs; evaluate shape derivatives before
  divergent discard. These choices follow local code analysis and general graphics knowledge.
- **Validation:** Source-only shader varying/uniform audit; 1790 visible wrap-seam samples at positive and negative
  boundaries; finite-difference trajectory/velocity checks; map coverage and ballistic bounds passed. Vertex
  submission falls from 804,864 to 688,128 per frame; this is arithmetic, not measured GPU performance. No compile,
  build, network request, or in-game/headless rendering was performed for this rework, per workspace instructions.


### Rain visibility regression and intensity control (2026-12-08)

- **User feedback:** First rework feels slightly worse; specifically too faint/sparse and lacking storm atmosphere.
  All tested rain felt very light. **User requirement:** A variable spanning slight drizzle through heavy storm.
- **Local numerical diagnosis:** Integrating the old and new cross-sections over normalized streak coordinates,
  with 250,000 size/speed/exposure samples, estimated the first rework's far-field alpha contribution at 13.2% of
  the original. This excludes caps, derivative AA, colour, fog and clipping and is not an image comparison. Width,
  exposure, population and profile reductions compounded; the extra derivative fade suppressed narrow streaks too.
- **Agent correction:** Restore fuller profiles, 1.5 px minimum width, stronger population/opacity and complementary
  6..10-block spherical layer fades, with per-volume normalization. Preserve roof clipping and GL-state fixes.
- **Intensity implementation:** Persistent `rain.intensity` / `Config.rainIntensity`, default 1, range 0..1;
  `/clouds rain [value]` reads/sets/saves it live. Suggested points: 0 dry, 0.1 drizzle, 0.5 steady rain, 1 heavy storm.
  Population fraction `I*(0.15+0.85*I)` scales actual instance counts up to 262144 field drops, 8192 near drops and
  4096 impact emitters. A fractional final instance prevents count-rounding discontinuity. Width, exposure, drop
  opacity and patch-density floor also increase with intensity. Speed/wind stay fixed so adjustment does not retime
  trajectories. Storm remains an artistic target awaiting in-game confirmation, not an observed result.
- **Validation:** Source-only shader interface/uniform checks; 1001 intensities checked for bounded/monotonic
  populations, fractional-instance coverage and conserved expected layer density through the transition. Config
  range/non-finite handling and command persistence were source-reviewed. No build, shader compilation, runtime
  config round-trip, game test, network access or GPU benchmark was performed. No external sources were used.
- **User requirement — 2026-12-08:** Do haze/curtains, screen-space rain layers and near drops together; only the
  rain drop effect matters for now (no ripples or other effects). One clear intensity scale from 0 (no rain) to 1
  (the most over-the-top rain).
- **Agent proposal, pending user review — 2026-12-08:** `rain_screen` pass: streak layers on camera-centred
  cylinders with wind-sheared world-fixed columns, haze integrated through the rain column with a drifting density,
  darkened as the cloud's shadow so curtains read against the sky; extinction 0.025 I^2. Own design from general
  knowledge; no external sources were used.
- **User feedback — 2026-12-08:** Intensity 1 is too weak, it should be really intense; 0.5 is normal rain and was
  too weak. **Agent change:** doubled maximum drops, steeper population curve, wider/longer/more opaque drops,
  haze 0.05 I^1.5, denser and more opaque distant streaks.
- **Experiment — 2026-12-08:** Headless Mesa preview showed black streaks from NaN in the `noperspective`
  streak-coordinate interpolant on long thin triangles; computing the coordinates from `gl_FragCoord` removed them.
- **User requirement — 2026-12-08:** Vanilla rain particles (water sprinkles) appear even at rain intensity 0;
  replace them with our own. **Local repository:** they come from vanilla `EntityRenderer.addRainParticles`, which
  also plays the rain sound. **Agent decision:** cancel it under our renderer, keep vanilla's sound logic driven by
  the intensity and cloud, and make the GPU splashes visible (larger droplets, more impacts).

### Pretty Rain (explicit inspiration, 2026-12-08)

- **User requirement — 2026-12-08:** Clone Pretty Rain (https://github.com/Leclowndu93150/Pretty-Rain.git) and
  record it as explicit inspiration; it is MIT licensed. The user explicitly asked for this clone, an exception to
  the no-network rule for this one request. Cloned to `/workspace/Pretty-Rain` (outside this repo) at commit
  `5278acbcc2ed55a4058b1bee80dee6357d17c626` (2025-07-08). The licence is declared as `mod_license=MIT` in its
  `gradle.properties`; the repository has no LICENSE text file. Its package is `particlerain` (apparently a port of
  the Particle Rain mod).
- **User requirement — 2026-12-08:** Biome tint matching for rain, using Pretty Rain's colour ("their color is good").
- **Web source (cloned repository) — Pretty Rain, `ParticleRainClient.applyWaterTint` and `ParticleRainConfig`:**
  rain is tinted per particle with `lerp(biome average water colour, biome fog colour, tintMix)`, `tintMix`
  default 50 %, on a desaturated copy of vanilla `rain.png` (grey = max channel). Ours: the same mix with the modern
  defaults `#3F76E4` (water, multiplied by the 1.7.10 biome water colour multiplier) and `#C0D8FF` (biome fog),
  because 1.7.10 has neither per-biome water nor fog colours; looked up per column from a 128^2 linearly filtered
  tint map, times the sky brightness.
- **User requirement — 2026-12-08:** Intensity also affects rain fall speed and splash size; the rain looked too
  white. **Agent change:** fall speed x (0.45 + 0.75 I) through an accumulated fall phase (no jumps when the
  intensity changes), splash size x (0.6 + 0.7 I), brightness boosts on drops, layers and splashes reduced.

### Wind (2026-12-08)

- **User requirement — 2026-12-08:** Wind gusts on heavy rain; a wind speed that throws the rain towards you,
  makes tall 1-2 block grass sway, and blows gusts at and past you. **User decisions:** wind is its own setting plus
  extra gustiness from the rain intensity; grass sway via a mixin from this mod (not an Angelica API).
- **Local repository — 2026-12-08:** Angelica (`/workspace/Angelica`, HEAD) builds chunk quads in
  `AngelicaChunkBuildContext.copyRawBuffer` and loads Celeritas' `sodium:blocks/block_layer_opaque.vsh`; Celeritas
  2.5.4's shaders were read from the local Gradle cache. Vertex material bits 0..2 are used; plant vertices are cutout.
- **Agent proposal, pending user review — 2026-12-08:** Gust fronts as tiled noise in the wind's frame, accumulated
  wind drift, vertex-alpha sway weights, and a source patch of the terrain vertex shader. Own design; no external
  sources were used.
- **User feedback — 2026-12-08:** Gusts that distort the rain look weird; wanted noise-textured gust stuff flying
  at you instead. Splash droplets in high wind fly too much: being blown is fine, but they were too big and too
  strongly affected. The rain looked weird with so many tiny streaks. **Agent change:** spray wisps instead of drop
  distortion, smaller wind-accelerated droplets, fewer but bolder drops and sparser distant streaks.
- **User requirement — 2026-12-08:** Gusts only form above rain 0.4 and wind 0.4. The spray looked better but too
  regular: the texture itself was visible and repeated too obviously. **Agent change:** gust gate, non-tiling
  domain-warped evolving filament noise for the spray.
- **User feedback — 2026-12-08:** The gust spray still looked like noise textures wobbling through the screen.
  **Agent change:** no screen-space noise for gusts; spray as motion-blurred particles flying with the gust fronts.
- **User feedback — 2026-12-08:** The particle spray is not it; the texture approach was better, but it must hide
  better that it is a texture. **User suggestion:** make it diagonal and interleave the layers. **Agent change:**
  six rings with per-ring tilt, scale, seed, speed and slow fades; wide cells across the wind; fade when looking
  along the wind.
- **User feedback — 2026-12-08:** The interleaved spray still shows the noise texture; it passes too fast and
  appears suddenly. **Local source diagnosis:** `Wind` carried gust fronts at up to about 32 blocks/s through
  20-block cells, and `rain_screen.fsh` applied that travel to spray cells only 4 x 1.5 x 3 blocks, then added
  per-ring drift, three animated octaves, thresholded ridges and per-ring fades. **Agent decision:** broaden and
  slow the gust envelope, give visible spray a slower accumulated phase, and replace the six fixed cylinders with
  a short 3D integration through world-anchored, softly shaped diagonal patches. Eight depth samples are slightly
  jittered to avoid aligned slices; haze attenuates distant spray. The simpler field has no competing temporal
  animations. Own design from source analysis and the user's in-game feedback; no external source.
- **User feedback — 2026-12-08:** The world-space volume produced no visible gusts, only fog approaching and
  retracting. **Local source diagnosis:** eight soft density samples averaged the detail, and multiplying every
  sample by the broad gust field made the whole effect breathe together. **Agent correction:** six sparser samples
  of a long, narrow, diagonal noise field, with a thresholded wisp shape and a persistent low baseline whenever
  the rain/wind gust gate is active. The front increases wisp strength; the detail moves more slowly and has a
  brighter tint to separate it from the dark haze. **Local game config:** `run/client/config/cloudedhorizons.cfg`
  has rain and wind at 1.0, confirming the user's test is above the gust gate. The default 0.25 wind is preserved
  as the low-wind preset. This uses the user's runtime observation and local source analysis, with no external source.
- **User request — 2026-12-08:** Temporarily disable rain so the gusts are visible by themselves. **Agent
  implementation:** a local `GUSTS_ONLY` switch retains rain intensity as the gust control while silencing rain
  sound, setting screen-space haze and distant streak opacity to zero, and skipping instanced drops and splashes.
  The existing vanilla-particle mixin still cancels vanilla weather particles. The setting is source-only and
  reversible without changing the saved rain intensity or wind settings.
- **User feedback — 2026-12-08:** The current gust rework looks like fog falling down. **Experiment:** optical flow
  of the spray in the headless preview pointed 86 deg downward for the tilted 18-block streamers (aperture problem);
  level 4-block streamers measured horizontal. **Agent change:** level, shorter streamers.
- **User requirement — 2026-12-08:** Gust spray faster, more stretched and less blobby: stretch it about 2x and
  blur it massively. **Agent change:** spray carried at near wind speed, 8-block cells, 4-tap blur over 6 blocks
  downwind, contrast and opacity compensated (measured against the previous strength in the preview).
- **User feedback — 2026-12-08:** The spray still looks obviously blobby and the noise behind it shows.
  **Agent change (compared in preview variants):** no patch mask, gust as a smooth gate only, thinner streamers,
  denser jittered ray march, lower opacity. Unjittered fixed steps were tried and rejected (hard shell edges).
- **User feedback — 2026-12-08:** The gusts still look like blobs; the intended effect is textures flying at the
  player. **Agent correction:** replace the volume ray march with two approaching textured depth sheets around the
  camera. Each sheet samples a seeded 2D procedural filament pattern, keeps its seed across phase wraps, and fades
  near the camera and far limit. This deliberately makes the texture itself the moving object while using 2D
  variation to avoid the blobby 3D density. The initial local CPU mask preview had broad bands; narrowing vertical
  cells to 0.35 blocks produced thin diagonal wisps. Spray travel is lowered from ~23 to ~8 blocks/s at full storm,
  so each sheet takes several seconds to pass. Seed identity is preserved across the local and global phase wraps.
  Based on the user's visual feedback and local shader design; no external source or in-game validation yet.
- **Web source / user material — 2026-12-08 (user explicitly asked to search for screenshots, no code):** Weather2
  visuals from the user's recording `2026-12-08 22-18-41.mp4` (Weather2 on 1.7.10) and the Weather2 Remastered
  banner (https://media.forgecdn.net/attachments/962/751/weather2remastered_banner.jpg, accessed 2026-12-08):
  gust/rain mist is shown as discrete grey translucent billboard puffs drifting in the world; heavy rain relies on
  bright haze, rain curtains with vertical striation and sparse bold drops. Feature text from the Modrinth/CurseForge
  pages. No code was looked at. Not adopted yet.
- **User feedback — 2026-12-08:** Another agent made the gusts worse; rework without the weird noise, and blur the
  edges so it is less obvious. **Agent change:** world-space streamer spray restored with along/height blur and soft
  low-contrast edges; spray speed restored.
- **User requirement — 2026-12-08:** The gust spray was still a repeating fullscreen effect; gusts should be random
  and unanticipated like in Weather2, something that suddenly hits you, not blobs all over the screen. **Agent
  change:** discrete gust events (Poisson-timed clusters of soft textured puffs blown at and past the camera),
  after the Weather2 puff look observed in the user's recording (Sources entry above); own implementation.
- **User feedback — 2026-12-08:** Gust events better, but too rare at high wind and too obviously a texture; blur
  it properly. **Agent change:** wind-dependent event rate up to 1.5/s, more puffs, heavily blurred low-contrast
  puff texture, stronger motion stretch, rim-free falloff.

### HTML gust study (2026-12-08)

- **User feedback/request:** Current gusts are "fat fog walls that move at you from time to time";
  use `2026-12-08 22-18-41.mp4` as reference and prototype in HTML.
- **Local visual reference:** Sampled the user's recording at 2 fps and inspected an 8.5-second frame.
  Interpretation: translucent irregular spray patches with open space and readable landscape.
- **Agent prototype, pending user review:** `webdemo/gusts.html`, offline perspective canvas scene with unique
  soft multi-lobe density sprites, grouped random arrivals, stable textures, motion-aligned stretch and
  adjustable opacity/scale/blur/speed/rate. This is a visual experiment, not a verified reproduction of Weather2.
- **User correction — HTML prototype:** Speed limit too low, opacity should be very low, gusts should be short
  pulses; asked why streaky. **Agent adjustment:** raised speed ceiling to 150/default 45, opacity default .06,
  narrowed packet depth and emission delay, reduced velocity dispersion, distance-based fade/removal. Streakiness
  came from elongated density lobes, sprite aspect ratio and motion-axis stretch; all three reduced by default.
- **User request — HTML controls/presets:** "just let me adjust everything. but let me save / load" and
  "also need more gusts per minute". Exposed effect parameters using sliders/exact numbers and added versioned
  JSON file export/import, including view and rain toggle. Rate ceiling raised to 600/min and default to 60/min.
  These defaults and the 1,000 active-patch cap are agent choices pending visual review.
- **User requirement — built-in gust presets:** Current defaults "look reasonable"; add about 20 presets aimed
  at extra storm impact and harsher-feeling rain. **Agent design:** 20 variants based on accepted defaults,
  opacity .025..09, speeds 45..145 blocks/s, brief emission windows .01..06 seconds, varied rate/placement and
  texture. Included Current defaults and quick Previous/Next comparison, preserving view direction/rain toggle.
  Names and parameter choices are agent proposals pending the user's visual comparison; no external sources.

### Port HTML preset 12 to Minecraft (2026-12-08)

- **User instruction:** "can you implement 12 in the game". Preset 12 is **Broken gusts** in
  `webdemo/gusts.html`, based on the defaults the user said looked reasonable.
- **Local source:** HTML schema and built-in preset entry supply speed 68, opacity .075, count 10, rate 80/min,
  depth 2, delay .06, spread 16, size variation .55, speed variation .06, six lobes and lobe variation .5;
  remaining values inherit the HTML defaults. The game shader reproduces its 20 LCG texture seeds.
- **Agent implementation:** world-space CPU patches and instanced billboards, analytic Gaussian blur instead
  of Canvas filter, terrain/roof/depth/cloud clipping, skylight-scaled colour. Removed the old dark volume veil.
  World wind direction and existing gating adapt the prototype to the game; rain/grass extra wind retains
  physical gust strength separately from rapid visual travel. Existing gust-only preview retained.
- **Validation:** source-interface and mathematical checks only; no compilation/build or in-game validation.
- **User correction — wind scaling:** "make sure it scales with speed ... seems right for 0.4, for 1.0 we need
  way more". **Agent implementation:** use baseline preset at severity zero near .4, ramp speed to 2x, event
  frequency to 4x and patches/burst to 2x at wind 1.0; retain the existing >.4 rain/wind activation gate and
  low individual opacity. At full storm: 136 blocks/s, 320 bursts/minute, 20 patches/burst. Exact multipliers
  are agent tuning choices; runtime visual review remains pending.
- **User correction — density over speed:** Max travel too fast; wants more and thicker gusts, and nearly
  nothing is visible at .5. **Source diagnosis:** physical strength included a product of broad rain/wind
  gates and then reduced both event rate and opacity. **Agent adjustment:** a single visual event-rate gate
  over .4..5, full per-patch visibility at .5; speed 60..72, rate 120..360/min, count 16..32, size 1.1..1.4,
  depth 3..5, opacity .075..09 from wind .5 to 1. Event/patch caps expanded to support the new density.
  These numerical curves are agent tuning choices; require user's in-game visual review.
- **User instruction — gust preview:** Disable gust-only mode. Set `RainRenderer.GUSTS_ONLY` to false so the
  regular rain passes and sound render with the gust spray.
- **User requirement — gust travel:** Gust speed should be directly affected by wind speed. **Agent choice:**
  calculate travel as 36 + 3.2 times `Wind.speed` (blocks/s), giving 60 at wind setting 0.5 and 84 at 1.0;
  recalculate each frame for live wind changes and advance lifetime/fade by distance. Apply the same speed to
  the packet envelope and spray patches, preserving each patch's small speed variation. The maximum stays below
  the earlier 136 blocks/s that the user found too fast. Visual tuning remains subject to in-game review.
- **User requirement — plant sway (2026-12-09):** plants moved with the gust events and then snapped back "like
  tightly pulled rubber"; user: "they don't have to be aligned with gusts, just make them sway hard, in sync, in a
  nice pattern with wind strength". **Agent choice:** travelling waves (16 blocks, 1.6 s) rolling downwind, lean and
  swing amplitude scaled by steady wind strength, constant frequencies (a wind-dependent frequency caused vibration).

### Snow and weather test world (2026-12-09)

- **User requirement — 2026-12-09:** Add snow next to the working rain; plan first.
- **Local repository — 2026-12-09:** Vanilla 1.7.10 `EntityRenderer.renderRainSnow` picks snow where the biome can
  precipitate and `getFloatTemperature` at the precipitation height is below 0.15; temperature drops above y64.
  Desert, savanna and mesa disable rain (`setDisableRain`).
- **Agent proposal, user approved — 2026-12-09:** Snow fraction per column in the tint texture, separate flake
  program; blended rain/snow band at borders, no ground snow, implemented directly in the mod, distant snow layers
  deferred.
- **User requirement — 2026-12-09:** A test world with arid land, forest, desert, swamp and snow forest.
  **Agent proposal, user approved:** a 3 x 3 grid of 256-block cells (adding ice plains, extreme hills for snow by
  altitude, taiga, plains and a river), straight borders, no mesa.
- **User requirement — 2026-12-09:** A precipitation enum per column: NONE (default), SNOW, SAND (desert only),
  RAIN. Sand by an explicit biome list hardcoded in code. **Agent proposal, user approved:** no separate sleet
  (comes from the blend), hail or red sand values.
- **User requirement — 2026-12-09:** First only the enum, no rain in non-rain biomes, and the same for the
  rain-related effects (splashes, streaks, haze, sounds, gusts); the storm look comes later.

### Storm look (2026-12-09)

- **Agent 2 proposal, reviewed:** Beer-Lambert precipitation fog with localized volumes; per-type extinction. Already
  matched by the existing haze pass; analytic-only volumes rejected (lose curtains and biome borders).
- **User requirement — 2026-12-09:** Rain only for now, start with a value and tweak, must look good from a distance.
  Darker, stormy light depending only on rain (target rain 1); clouds darker with heavier rain; fog follows the clouds;
  a "storm veil" of fog hanging under the clouds from a storm mask (cloud shadow map, currently the rectangle),
  downscaled, tilted by the wind, ray-marched.
- **Agent proposal, user approved:** vanilla rain/thunder strength hook for the light (camera-based, eased), storm
  mask in the far map's alpha with a 3 x 3 blur, veil traced back to the cloud base along the wind slant.
- **User requirement — 2026-12-09 (rework):** Veil under every cloud, not only where it rains; visible from far away,
  not from within; blurred more; never past the cloud's rectangle; straight down (no wind lean); cloud-coloured fog.
  Implemented as an own storm mask texture (two box blurs, inset footprint) instead of the far map's alpha.
- **User requirement — 2026-12-09:** After the precipitation step, take over only the storm fog that is visible from
  outside (the veil and its mask), across all biomes; not the stormy light, fog changes or other storm look parts.
- **User requirement — 2026-12-09:** Gusts also spawn higher, cut out where they hit blocks (full blocks only; glass
  counts, leaves not), and only spawn where they can see the sky. **Agent proposal:** lift r^2 x 24 blocks, sky check
  at the spawn point, solid heightfield (not a 3D map) for the cut.
- **User requirement — 2026-12-09 (screenshot):** Fog turned white and water was unaffected by the veil; darken the
  fog as soon as we are under a cloud. **Agent proposal, user approved:** fog colour towards the veil colour by the
  blurred storm mask at the camera (smooth edge, multi-cloud ready); weather pass moved after the water.
- **User requirement — 2026-12-09:** Put the gusts back on the floor (lift removed; sky check and block cut stay).
- **User requirement — 2026-12-09:** Keep the rain colour undarkened by the storm fog.
- **User report — 2026-12-09:** Vanilla turns the fog red in sunlight (sunrise colour towards the sun), which messes
  up the rain. **Agent fix:** rain colour from vanilla's fog formula without the sunrise term.
- **User requirement — 2026-12-09:** Where the fog is darkened under a cloud, also darken the sky colour and the
  lighting value, so the sky and everything under the cloud look darker; sky first.
- **User requirement — 2026-12-09:** Make the light darker so blocks under a cloud look darker. **Agent proposal:**
  sun brightness darkened to vanilla's full rain + thunder level (sun part x 0.47) under full cloud cover.
- **User requirement — 2026-12-09:** Pull the fog in up to 50 % at most, then linear falloff; calculate where the
  camera is, on an edge it counts half under the cloud, so the effect is 50 % there.
- **User requirement — 2026-12-09:** Light darkness and fog depend linearly on the rain strength.
- **User report — 2026-12-09 (screenshot):** Tree silhouettes inside the fog. **Agent proposal, user approved:** under
  a cloud the veil takes the fog colour (blend by the storm mask at the camera); draw order was not the cause.
- **User requirement — 2026-12-09:** Do snow next. **Agent design (from the approved plan above):** own flake
  program next to the rain, per-column snow weight, slow fall with wind drift and flutter, no accumulation.
- **User requirement — 2026-12-09:** Snow strength at 1.0 suits 0.5; bring back the (vanilla) snowflakes. GLSL 4.0 may
  be used. **Agent design:** vanilla snow.png's 3 x 3 flake shapes drawn procedurally on the flake particles.
- **User requirement — 2026-12-09:** Double the snowflakes (vanilla fancy snow is ~9x denser near the player).
- **User requirement — 2026-12-09:** Gusts also with snow. **Agent design:** spawn in RAIN or SNOW camera columns;
  flakes denser and carried downwind inside a gust; sound stays rain only.
- **User feedback — 2026-12-09:** Gusts with snow don't feel right; reverted. Wants another way to make the snowfall
  feel wilder.
- **User requirement — 2026-12-09:** Wilder snowfall: swirling eddies, sideways blizzard and restless flakes (agent
  options 1-3, user picked all three; motion-blur streaks not wanted).
- **User feedback — 2026-12-09:** Wilder snow was too crazy; toned down (eddies ~1/3, flutter and wind gain halved
  or less).
- **User requirement — 2026-12-09:** See each snow wildness effect on its own (dev command `/clouds snowwild`).
- **User requirement — 2026-12-09:** Eddies twice as strong.
- **User requirement — 2026-12-09:** Current eddy strength is the one at maximum wind, scaled by the wind (not the
  rain intensity); eddies only as the default; the flakes' normal wind effect 30 % weaker.
- **User requirement — 2026-12-09:** Back to the blizzard idea: flake (wind) speed and eddies scale with the wind at
  half strength, and the intensity doubles them back to their normal value.
- **User requirement — 2026-12-09:** Drop all the snow preview switches (keep the default: eddies on, no restless
  flutter).
- **User requirement — 2026-12-09:** Just for fun, a command that sets rain and wind to 0 and creeps them up over
  about 30 seconds.
- **User requirement — 2026-12-09:** Note for the future: make all the parameters we just tuned configurable.
- **User requirement — 2026-12-09:** Allow rain and wind up to 2.0.
- **User requirement — 2026-12-09:** Like a modern mod: sand causes blowing particles when the wind is above 0.4,
  number and speed scaled with the wind, so dry areas like savanna and desert spray particles. **Agent design:** by
  sand block (not biome), vanilla block-dust particles carried by the wind with saltation hops; wet sand under our
  rain/snow does not blow.
- **User requirement — 2026-12-09:** Blowing sand only in non-rain, non-snow columns.
- **User clarification — 2026-12-09:** Clouds matter: sand only stays put where it actually rains or snows.
- **User clarification — 2026-12-09:** Blowing sand only happens under clouds (clouds are the storms), in non-rain,
  non-snow columns.
- **User requirement — 2026-12-09:** Add sand and dust like Particle Rain (https://github.com/PigCart/particle-rain,
  MIT, cloned to /workspace/particle-rain) does, and credit it in the README. **Source:** its particles.json
  `dust`, `skittering_dust` and `dust_haze` (block list, NONE precipitation, gravity/wind/bounce/size/lifetime, MAP
  tint, IN_AND_OUT fading).
- **User requirement — 2026-12-09:** Make the blowing sand look like Pretty Rain (Pretty Rain-1.21.1-NeoForge-1.1.4.jar
  and prettyrain-client.toml in the repo root; MIT, NeoForge port of Particle Rain by Leclowndu93150 and PigCart).
  **Source:** its DustParticle (size 2, dust.png, 1.5 + sin(age / 20) float, gravity 0.1), DustMoteParticle (size
  0.1, gravity 0.2, hop 0.1), WeatherParticle fade-in (20 ticks), map-colour tint, `[sand]` config.
- **User report — 2026-12-09 (screenshot):** Particle fountains that stand still. **Agent fix:** step height 1 and a
  quick fade-out when a wall stops a particle (vanilla collision zeroes its motion).

