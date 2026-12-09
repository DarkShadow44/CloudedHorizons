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
     `tools/mesh_harness.py` (2026-12-08) runs the real generate/mesh shaders headless (PyOpenGL + EGL, works on
     Mesa llvmpipe in the container, ~10 s for the full field) on a preset or the .cfg and prints the face count and
     an opaque/translucent/direction breakdown. It mirrors CloudRenderer's uniforms by hand, so keep it in sync.
     First result: current cfg (height 85, softness 0.1) = 106M faces at 2048^2, 87% translucent shell faces;
     softness 0 = 14.3M.
     Face-count ideas, measurements and the suggested order are in `performance.md` (shared shell faces, shell near a
     core, no far shell, LOD; gradient shell and rounded-opacity merging measured and ruled out).
  The shaders are in `assets/cloudedhorizons/shaders`: GLSL 330, and 430 for compute and `mesh.vsh`. GLSL 4.0 is
  fine to use (user, 2026-12-09); `snow.vsh/.fsh` are 400 (bitCount).
- Rain (branch `rain`, started 2026-12-08; latest rework has not been compiled or run in game):
  - `MixinRenderGlobal` draws `client.RainCloud` instead of `CloudRenderer`: one solid storm-coloured box,
    1000 x 1000 blocks centred on X/Z 0, from `Config.cloudHeight` up 64 blocks (`rain_cloud.vsh/.fsh`). Placeholder
    for show; `CloudRenderer` is unchanged apart from `createProgram` becoming package-private, and the far-plane
    mixin still uses its size.
  - `client.RainRenderer` is an `IRenderHandler` set as the surface world provider's weather renderer on client
    `WorldEvent.Load` (registered in `ClientProxy`). This replaces vanilla rain/snow; Angelica's instanced weather
    hands custom handlers back to vanilla, which calls them. Rain falls always, only below the cloud base and inside
    its footprint, independent of world weather (so no vanilla rain sound, splash particles or sky darkening).
  - Latest user feedback: the first rework felt slightly worse, specifically too faint/sparse and lacking storm
    atmosphere. All tested versions felt like very light rain. User explicitly requires one variable spanning slight
    drizzle through heavy storm. Wet surfaces remain future work; distant curtains and haze are in `rain_screen` (below).
  - Intensity: `Config.rainIntensity`, persisted as `rain.intensity`, range 0..1, default 1 (heavy storm). Live command
    `/clouds rain [0..1]` reads/sets/saves it, with tab completion: 0 dry, 0.1 drizzle, 0.5 steady rain, 1 storm.
    Config loading clamps out-of-range values and replaces non-finite values with 1; commands reject invalid input.
    Intensity 0 skips the rain renderer before any GL work. Rain is independent of cloud-shape presets.
  - Drops (`rain.vsh/.fsh`): maximum 524,288 drops in an 80 x 64 x 80 box plus 8192 in a 24-block cube.
    Population fraction is `I * (0.5 + 0.5 * I)`: at 0.1 submit 5.5% of the maximum, at 0.5 submit 37.5%.
    Instance count uses ceil, with fractional alpha on the last instance. Existing IDs keep their trajectories;
    layers reserve separate seed-ID ranges. Field/near rain use complementary spherical fades over 6..10 blocks,
    with near opacity normalized by the population/volume ratio (1.08) to avoid a thin transition band.
    The close sphere ends inside its cube and needs no additional box-edge fade. Each layer wraps independently
    in world space with double-precision camera modulo; a separate camera modulo 80 keeps the shared density/gust
    field continuous across both layers. Two-octave patches drift with the wind; their density floor rises from
    0.35 at dry to 0.7 at storm intensity (maximum 1), retaining variation without large gaps during heavy rain.
    Size is random^3 (mostly small); speed is 22..34 blocks/s with +/-10% variation. Width is
    `(0.012 + 0.02 * I) * mix(0.65, 1.9, size)` blocks, exposure `(0.035 + 0.04 * I) * random(0.65..1.35)` s,
    opacity `0.7 + 0.3 * I`. Wind and speed do not change with intensity, avoiding trajectory jumps when adjusting it.
    Wind (3.2, 1.2), with small coherent gust displacements (0.9, 0.65 blocks);
    streak velocity includes the derivative of advection through the gust wave, minus camera velocity.
  - Drop shading: fuller tapered cross-section `(1-d2) * (0.65 + 0.35 * exp(-2.2*d2))`, exposure tail at 55%,
    one broad highlight and restrained edge glint. Removed the additional derivative edge fade that suppressed
    narrow streaks. Screen coordinates use noperspective interpolation and a consistent width at both endpoints.
    Minimum width 1.5 px, with coverage-scaled alpha; close drops widen gently for defocus, also coverage-scaled.
    Fog tint comes from Angelica `GLState.getFogColor` (dependency 2.2.51). Wide drops subtly refract a bilinearly
    filtered screen copy (unit 2; unit 1 remains the lightmap). Removed the constant brightness offset and periodic
    shimmer. No block-light illumination yet. Screen copying still assumes a single-sample framebuffer.
  - Intensity scale strengthened 2026-12-08 (user: top end "too weak, we want it real intense"; 0.5 is normal
    rain and was too weak): numbers below are the strengthened values.
  - Streak coordinates: `rain.fsh` computes across/along per fragment from `gl_FragCoord` and flat values
    (`vScreenTail`, `vDirection`, `vSide`, `vHalfPixels`, `vLengthRatio`). The previous `noperspective vQuad`
    interpolant was NaN on some long thin streaks in the Mesa preview (black streaks, more frequent at intensity 1);
    perspective interpolation had no NaN but distorts the screen-space caps. The alpha discard is NaN-safe.
  - Distant rain and haze (`rain_screen.vsh/.fsh`, 2026-12-08, user chose haze/curtains + screen-space layers +
    near drops, drops effect only, no ripples/other effects; one 0..1 intensity scale for everything): one
    fullscreen pass before the drops, over a DEPTH_COMPONENT32F copy of the scene depth (texture unit 3; copied from
    the current draw framebuffer like the cloud renderer does). Runs whenever intensity > 0, also far from the rain
    column (drops only when their volume reaches below the cloud), so curtains show from outside.
    - Streak layers: 4 vertical cylinders around the camera at 28/44/68/104 blocks; world-oriented columns every 0.25
      blocks, sheared by the wind so (s + slant*y, y + speed*t) is constant along a drop; per column random centre,
      speed 26 +/-15%, repeat 3..9 blocks, length 0.8..1.6; min 1.5 px width with coverage-scaled alpha; active
      column fraction 0.3 + 0.7 I; opacity 1.5 I; brightness 1.4 x fog colour (drops catch light, otherwise they
      vanish in fog-coloured haze); roof test inside 48 blocks; attenuated by exp(-haze * t).
    - Haze: ray vs rain column (cloud footprint, below the base, unbounded below) clipped to the scene depth, 12
      jittered steps of a drifting 2D density (64/21-block value noise tiled over 1024 blocks, camera modulo 1024 in
      double, range 0.3..1.4). Extinction 0.05 I^1.5 per block (about 60 blocks of visibility at 1, ~170 at 0.5,
      ~1900 at 0.1). Colour = fog colour x 0.72: the column is in the cloud's shadow, which is what makes the curtains
      visible against the sky (at fog colour they were invisible from outside in the preview).
    - Composited front to back, premultiplied (ONE, ONE_MINUS_SRC_ALPHA). Particle drops get exp(-haze * distance)
      and the screen copy for refraction is now taken after this pass.
    - Previewed headless (Mesa) at intensities 0.3/0.6/1 inside and 0.5/1 from 900 blocks outside; not in game.
  - Colour (2026-12-08, after Pretty Rain, explicit MIT inspiration cloned to `/workspace/Pretty-Rain`, see
    Sources.md): rain tint = lerp(water #3F76E4 x biome `getWaterColorMultiplier()`, biome fog #C0D8FF, 0.5),
    about (0.50, 0.65, 0.95); swamp (0.49, 0.65, 0.80). Stored per column in a 128^2 RGBA8 tint texture (unit 4,
    linear filtering for biome borders) rebuilt with the height map. Drops and splashes multiply it by
    `uLight` = clamp(world.getSunBrightness, 0.15, 1); distant layers use the camera tint (`uRainColour`); haze stays
    fog colour x 0.72. Extra brightness reduced (drops 0.75 + 0.25 rand, glint 0.1..0.5, layers 1.0, splashes
    0.85..1.1).
  - Intensity also scales fall speed x (0.45 + 0.75 I) and splash size x (0.6 + 0.7 I) (crown, droplet size and
    horizontal throw; throw height via sqrt; splash lifetime 0.45 s). The vertical fall uses `uFall`, a CPU-
    accumulated fall phase (game time x speed scale, paused with the game, wrapped hourly), so intensity changes
    do not make drops jump; wind and gusts still use `uTime`. The distant layers use the same phase.
  - Wind (2026-12-08, user: gusts on heavy rain, wind speed that throws rain at you, sways tall grass, gusts blowing
    at and past you; chose "both" = own setting plus intensity gustiness, grass "mixin from our mod"):
    `Config.windSpeed` 0..1 (`rain.windSpeed`, default 0.25, 15 blocks/s at 1) and `Config.windDirection` (yaw the
    wind blows towards, 0 = south, default 290), commands `/clouds wind [0..1]`, `/clouds winddir [deg]`.
    `client.Wind` holds the shared state, updated by `RainRenderer.render` every frame (also at rain 0): gust strength
    = speed (0.4 + 0.8 I) + 4 I^2 blocks/s; gust field = tiled value noise in the wind's frame (20 x 50 block cells,
    16-cell tiles = 320 x 800 blocks), fronts moving downwind at speed + 0.6 gust + 3, offset wrapped in double.
    Rain: gusts push drops downwind (0.5 s of gust speed), tilt streaks, add density (+0.3 x g, scaled by gust
    strength / 10); distant layers slant with local gust; haze density x (1 + 0.6 g); splash droplets get 25 % of the
    local wind. Wind drift is accumulated on the CPU (`uWindDrift`, wrapped at 15360 = multiple of 24/80/1024) like
    the fall phase, so wind changes do not make rain jump. The old small sine gusts were removed.
  - Gust/streak rework (2026-12-08, user: gusts distorting the rain looked weird, wanted noise-textured stuff
    flying at you; splash droplets flew like crazy in high wind but being blown is right, just too big and too much;
    too many tiny streaks): gusts no longer push/tilt/thicken the drops or slant the distant layers; instead
    `rain_screen.fsh` draws spray wisps on cylinders at 3/6/10/16 blocks: 2-octave tiled 3D value noise in the gust
    frame (4 x 1.5 x 1.25 block cells, along/height/across, tiles 80/640 cells match the gust tile), sinking with
    2 x the fall phase, gated by the gust field, opacity 0.35 x I x gust strength / 10 (max 0.6 per layer), colour
    between fog and rain tint, front-to-back before the streak layers. Haze still thickens in gusts. Splash droplets
    0.02..0.04 blocks, wind as acceleration after launch (0.6 x local wind incl. gust). Drops: max 262,144 (was
    524,288), size random^1.5 (was ^3), width (0.016 + 0.02 I); distant layers every 0.5 blocks, opacity 0.9 I.
  - Gust gate and spray look (2026-12-08, user: gusts only above 0.4 rain and 0.4 wind; spray looked too regular,
    texture visible and repeating): `Wind.gustStrength` x smoothstep(0.4, 0.7, I) x smoothstep(0.4, 0.7, wind)
    (affects spray, haze thickening, splash droplets and plant gusts). Gust front travel is accumulated on the CPU
    (no jump when wind/intensity change), wrapped at 64000 (multiple of the 320/800 gust tiles). Spray uses its own
    offset `uSprayOffset` wrapped at 64000, so its noise is non-tiling: quintic 3D value noise, domain-warped, 3
    octaves drifting at different speeds with time, per-ring seed and scale (1, 1.31, 0.83, 1.17), ridged filaments
    smoothstep(0.7, 0.95, 1 - |2n - 1|) masked by coarse patches.
  - Gust spray as particles (2026-12-08, user: the noise wisps still read as noise textures wobbling over the
    screen): screen-space noise for gusts was dropped entirely (spray wisps and haze thickening removed from
    `rain_screen.fsh`; `Wind.sprayAlong/Across` removed). Spray is now `rain.vsh` compiled with `SPRAY`
    (`CloudRenderer.createDefinedProgram`, now package-private): 32768 droplets in a 32 x 16 x 32 box around the
    camera, moving with the gust fronts (`uFrontTravel` = `Wind.frontTravel`, `uFrontSpeed`), sinking 1.5 blocks/s
    and bobbing 0.35 blocks; shown where gust(head) exceeds the droplet's threshold (the gust field moves with them),
    width 0.012 x (0.5..1.2), exposure 0.05 s, no hand-over to the close drop layer, opacity 0.6 x min(gust / 10, 1);
    drawn only while `Wind.gustStrength` > 0. Shares rain.fsh shading, haze, roof clipping.
  - Spray back to the texture approach, disguised (2026-12-08, user: particles were "not it", the texture approach
    was better but must hide that it is a texture; suggested diagonal and interleaved): particle spray and the SPRAY
    variant of rain.vsh removed again (`createDefinedProgram` private again). `rain_screen.fsh` spray: 6 rings
    (2.5/4/6/8.5/12/17 blocks), per ring seed, scale (1..1.43), filament tilt in the wind/height plane
    (+0.35/-0.5/+0.6/-0.3/+0.45/-0.6 rad), extra speed along the wind (+2/-1.5/+3.5/-3/+1/-2.5 blocks/s) so rings
    slide through each other, and an independent slow fade (1D noise of time x 0.12); static domain warp, octaves
    drift slowly (0.15/0.4/0.25 blocks/s); cells 4 along (tilted) x 1.5 x 3 across (wide across so end-on views show
    bands, not a crack network); halved when looking straight along the wind; max alpha 0.5 per ring. Offset
    `uSprayOffset` = Wind.sprayAlong/Across wrapped at 64000 (= front travel period). Haze gust thickening stays off.
  - Gust spray timing/visibility correction (2026-12-08, user: the texture is still obvious, too fast and sudden):
    broad gust cells are now 40 x 50 blocks, with front speed `1 + 0.3*wind + 0.2*gust` blocks/s; rain and plant
    spray, splash and plant shaders use the same 0.3..0.8 smooth gust envelope. The visible spray has its own
    accumulated travel at `0.5 + 0.2*wind + 0.1*gust` blocks/s, so fine details no longer inherit the gust-front
    speed. The six fixed spray cylinders were replaced by eight slightly jittered 2-block samples through nearby
    air. The 3D field is world anchored, with diagonal 8 x 3 x 5-block cells, two soft octaves, no temporal fades
    or octave drift,
    and sample opacity 0.12 with haze attenuation. This source-only visual correction awaits in-game evaluation.
  - Gust visibility correction (2026-12-08, user tested the above and saw no gusts, only fog coming closer and
    retracting): the volume now uses 6 samples 2.5 blocks apart, with sparse anisotropic streamers 18 blocks along
    the wind, 1.5 high and 3 across, tilted upward 0.22 blocks per downwind block. A soft threshold isolates
    individual wisps; 30% of their strength persists during windy rain so a passing broad gust increases them
    rather than making the entire volume appear/disappear. The spray travels more slowly
    (`0.5 + 0.1*wind + 0.05*gust` blocks/s); sample opacity is 0.38, and spray tint is brighter than the haze.
    The local game config already has rain and wind both at 1.0, so the user's observation is a rendering issue,
    not a gust-gate issue; the independent wind setting retains its prior default of 0.25.
    This is awaiting another in-game look; source checks alone cannot confirm the visual result.
  - Gust-only preview (2026-12-08, user asked to disable rain temporarily to see the gusts):
    `RainRenderer.GUSTS_ONLY = true` keeps `Config.rainIntensity` and `Wind.update` driving the spray, but uploads
    zero haze and distant-streak opacity, skips the drop/splash draws after the screen pass, and suppresses rain
    sounds. Vanilla rain particles remain cancelled by the existing mixin. The rain config is not changed; switch
    the constant to false to restore all rain rendering and sound. No compile or game check was performed.
  - Texture-sheet gusts (2026-12-08, user: gusts are still blobby; wants textures flying at the player): the 3D
    spray density and 10-step ray march are replaced by two camera-centred near sheets. Their radii are based on
    `Wind.sprayAlong` modulo 16 blocks, so they approach and pass the camera every ~2 seconds at full storm; each
    retains an integer identity through the 16-block phase wrap and 64000-block global wrap. Each samples a seeded
    2D procedural texture of thin, broken, slightly diagonal filaments (8-block horizontal x 0.35-block vertical
    cells), with soft near/far fades and depth/ground clipping. Spray travel is
    now `2 + 0.25*wind + 0.1*gust` blocks/s (~8 at full storm), slower than the prior ~23. Gust-only preview stays
    enabled. A local CPU preview of the 2D mask showed wisps after narrowing an initially broad band pattern;
    this has not been built or seen in game, so the visual result still needs user evaluation.
  - Spray "fog falling down" (2026-12-08): the reworked spray found on disk (world-space ray march, 6 steps from 2 to
    17 blocks, gust tile now 40 x 50 cells = 640 x 800, consistent in Wind/rain_screen/splash/plant_sway) used
    streamers 18 blocks long and tilted (height - 0.22 x along). The field moves along the wind; on long featureless
    slanted streamers only motion across them is visible (aperture problem), so they appeared to slide down.
    Optical flow in the Mesa preview: 86 deg below horizontal. Now level, 4-block cells along the wind
    (`q = (along / 4, height / 1.5, across / 3)`): measured flow horizontal (slightly upward). 7-block cells showed
    almost no motion, 2.5 got grainy.
  - Spray faster, stretched, blurred (2026-12-08, user: faster, more stretchy, less blobby, stretch ~2x and blur
    massively): `Wind` spray speed 2 + 0.8 wind + 0.4 gust blocks/s (was 0.5 + 0.1 wind + 0.05 gust, ~3 blocks/s in
    a storm; now ~23), still accumulated. `rain_screen.fsh` spray: cells 8 blocks along the wind (was 4), main noise
    averaged over SPRAY_BLUR = 6 blocks downwind with 4 taps, contrast restored as 0.5 + 2.5 (avg - 0.5), fine
    octave 0.15, edges smoothstep(0.4, 0.7), SPRAY_OPACITY 0.65 (was 0.38). Mean spray signal in the preview over 5
    moments: 38 vs 41 before (blur alone halved it to 19).
  - Spray less blobby (2026-12-08, user: still obviously blobby, the noise behind it shows): the large `patches`
    mask and the (0.3 + 0.7 gust) envelope were the visible background noise; spray now uses the gust only as a
    smooth gate smoothstep(0.2, 0.6, gust). Streamers thinner: cells 8 along x 0.5 high x 1.0 across (was
    8 x 1.5 x 3), motion blur 3 taps over 6 blocks, contrast 2.5, edges smoothstep(0.4, 0.7). Ray march 10 steps of
    1.5 blocks (was 6 of 2.5) with the per-pixel jitter kept (without jitter the fixed step distances showed as
    hard-edged shells); SPRAY_OPACITY 0.3. Very gust-dependent: preview frames ranged from ~1 to ~118 mean signal.
    A fine dither grain from the jitter is visible in close-ups.
  - Spray rework after another agent (2026-12-08, user: the other agent made the gusts worse; no weird noise, blur
    the edges so it is less obvious): the other agent's version had replaced the ray march with 2 flat textured
    sheets (camera-centred spheres shrinking over time, hard thresholds) and slowed the spray to
    2 + 0.25 wind + 0.1 gust. Restored the world-space ray march (10 jittered steps of 1.5 from 2 blocks, fade 2..5
    and 14..18) with level streamers (cells 8 along x 0.5 high x 1.0 across), gust as smooth gate only; edges
    softened: 3 along-wind taps over 6 blocks x 2 height taps (+-0.5 cells), contrast 1.6 (was 2.5), threshold
    smoothstep(0.3, 0.85) (was 0.4..0.7). Spray speed 2 + 0.8 wind + 0.4 gust again. Preview mean signal 26 (prev 30).
  - Gusts as random events (2026-12-08, user: the spray was still a repeating fullscreen effect, too obvious; wants
    random, unanticipated gusts like Weather2, something that suddenly hits you, not blobs all over the screen):
    the fullscreen spray is removed from `rain_screen.fsh` (also its gust uniforms) and `Wind` (spray travel/offset).
    `client.GustPuffs`: up to 48 puffs simulated on the CPU (world-space double positions, paused with the game);
    gust events as a Poisson process, rate 0.25/s x min(gustStrength / 10, 1), only under the cloud and when not
    under a roof (precipitation height > camera Y); each event spawns 3..7 puffs 12..22 blocks upwind, lateral
    +-6, height -0.5..2.5 around the camera, speed wind + gust x (0.6..1), size 1.5..4 blocks, life = travel past the
    camera and as far again, fade in 0.3 s / out over the last 30 %. Drawn by `gust_puff.vsh/.fsh` (uniform arrays
    uPuffPos/uPuffVel/uPuffSeed, glUniform4fv/1fv, not redirected by Angelica): camera-facing quads stretched along
    screen-space motion (1 + 0.08 x speed, max 2.5), faded within 0.4..1.2 x size of the camera and by haze; fragment:
    gaussian falloff exp(-4 d^2)(1 - d^2), 3-octave value noise streaked along the motion, seeded per puff, churning
    with time; colour 0.75 x fog colour, PUFF_OPACITY 0.7. Drawn right after the screen pass (also in the GUSTS_ONLY
    preview mode). The gust field itself still drives plant sway and splash drift.
  - Gust events tuned (2026-12-08, user: better, but too rare in high wind and too obviously a texture, blur it
    properly): rate 1.5/s x gust factor x (wind / 15)^2 (full storm 1.5 events/s, was 0.25/s); MAX_PUFFS 96 (must
    match gust_puff.vsh; 96 x 9 floats stays within GL 3.3's 1024 vertex uniform components). Puff stretch
    1 + 0.15 x screen speed, max 4. Fragment: noise at 0.8 x 1.6 frequency, 4 taps blurred over 1.2 quad units along
    the motion (and +-0.12 across), only modulating opacity 45..100 %; falloff exp(-4 d^2)(1 - d^2)^2 (no rim).
  - Gusts as local events (2026-12-08, agreed experience: a sudden dark veil that hits you, rain/grit in the face,
    and visible gusts passing by): `client.Gusts` replaces GustPuffs (deleted with gust_puff shaders). Up to 8
    gusts, Poisson rate 0.6/s x gust factor x wind/15, spawn 40..60 blocks upwind, lateral +-40, dir wind +-15 deg,
    speed wind + 0.7..1 gust, half depth 2..4, half width 5..15, height 8..16 from ground-2, extinction
    (0.15..0.5) x gust factor, envelope fade in 15 % / out 25 %. Uniform arrays uGustA/B/C + uGustCount (rain.vsh:
    density +0.6 g, velocity += gustWind, drops fade by uVeilAtCamera; splash.vsh: more splashes, droplets pushed by
    gustWind; rain_screen.fsh: veil = exact-profile integration over the clipped gust box, 12 midpoints, colour
    fog x 0.55; plant_sway.glsl: lean along steady + gust wind; PlantSway uploads them). Rain sound swells with
    Gusts.atCamera (also in GUSTS_ONLY). Shaders compile on Mesa; previews: inside = world closes in, approaching =
    dark wall, passing = narrow dark column. Not built/run in game. Open: grass sway reported not working in game
    (all 4 mixins applied per log, no "Plant sway disabled" warning; shader patch unverified: Celeritas 2.6 jar not
    available here).
  - `RainRenderer.GUSTS_ONLY` (added by another agent/user, currently true) is a temporary preview that hides drops,
    haze, layers and the rain sound, leaving only the gust effect.
  - Plant sway (`client.PlantSway`, `plant_sway.glsl`): tall grass, ferns and double plants, Angelica Celeritas
    terrain path only, not with shader packs. `MixinRenderBlocks` (HEAD of renderBlockByRenderType) records the plant
    per thread; `MixinAngelicaChunkBuildContext` (copyRawBuffer, before each quad `push`) writes sway weight into
    vertex alpha 255 - 15 w (w = height in block, double plants 0..0.5 / 0.5..1); `MixinGlShader` (ModifyArg of
    `glShaderSourceSafe` in the constructor) inserts plant_sway.glsl before main() of the `block_layer_opaque` vertex
    shader and calls it after `_vert_init();` if the Celeritas identifiers are present (else logs once, no sway);
    `MixinDefaultChunkShaderInterface` (setupState RETURN) sets the uniforms by cached location per program. Motion:
    lean 0.018 x wind (max 0.5), waves running with the gust fronts (16/40 block wavelengths), flutter; tip offset
    ~0.17 blocks at default wind, ~0.8 max. All injectors require = 0. Designed against Angelica HEAD source
    (2.2.49+2, Celeritas 2.6.2) because the mod's 2.2.51 jar and Celeritas 2.6 are not on this machine; the patch was
    compile-tested on Celeritas 2.5.4's terrain shader only. Shadowed fields (`vertices`, `blockRenderContext`,
    GlShader `name`) would fail hard if renamed.
  - Vanilla rain particles (2026-12-08, user: they appeared even at rain 0, "we need to make our own ones"):
    they come from `EntityRenderer.addRainParticles`, driven by the world's weather (Angelica only replaces it
    when no custom weather renderer is set). `MixinEntityRenderer` cancels it at HEAD whenever the world's weather
    renderer is `RainRenderer.INSTANCE`, and calls `RainRenderer.playRainSound`: vanilla's sound sampling and
    volumes (100 I^2 column samples within 10 blocks, roof sound 0.1/0.5 else 0.2/1.0), with intensity instead of
    world rain strength and only columns under the cloud. Vanilla's lava smoke while raining is gone too.
  - Splashes reworked as the visible replacement for vanilla's particles: 12288 instances (was 4096; about
    7.7 impacts per block^2 per second at 1, 2.9 at 0.5; vanilla ~5), opacity 0.85, lifetime 0.4 s. Five droplets
    0.03..0.06 blocks thrown 0.6..1.6 out / 1.8..3.2 up blocks/s under gravity 18, drawn as screen-space
    motion-blurred ellipses (0.03 s, min 1.5 px), 1.3x brighter; crown radius 0.04..0.25, ring 0.45, impact 0.7.
    Before this the splashes were too small to see (droplets 0.008..0.016 blocks).
  - Older splash notes (below) describe the previous version:
  - Splashes (`splash.vsh/.fsh`): up to 4096 impact emitters in a 40-block box, using the same population fraction
    and density field as drops, so intensity changes impact frequency. Lifetime 0.28 s, independent 0.55..1.4 s
    cycles; opacity stays 0.65. Each instance draws 36 vertices: one small ground crown and five ballistic spray beads.
    Beads use gravity, terminate on landing, have coverage-scaled minimum size, and are clipped against adjacent
    precipitation heights. No separate water/hard-surface material behavior yet.
  - Occlusion: a 128^2 R32F texture of `World.getPrecipitationHeight` around the camera, rebuilt when the camera is
    16 blocks from its centre or every 20 ticks; fragments clip to roofs/ground and the cloud bounds. Removed the
    tail-only ground cull; cloud bounds now conservatively test both streak endpoints. Render state (including
    sampler bindings and blend equations) restores in finally; screen read-framebuffer binding has its own guard.
  - Validation: the first rework passed source/math checks but was rejected by the user's in-game test as too faint.
    Offline integration subsequently estimated only 13.2% of the original far-field alpha contribution (ignoring
    caps, AA, fog, colour and clipping); reduced width/exposure/count/profile compounded each other.
    Latest intensity correction: source-only varying/uniform checks; 1001 intensities checked for monotonic bounded
    populations, fractional-instance coverage, and constant expected density through the near/field transition.
    Heavy storm submits 1,769,472 vertices; lighter settings reduce draw counts. No GPU timing or visual validation
    of the correction, and no build/shader compilation by the agent. Original wrap/velocity/roof checks still apply.
    Next in-game checks: `/clouds rain 0`, `0.1`, `0.5`, `1`; setting persistence; sky/terrain contrast; near/field
    transition; camera wrapping; roofs/ledges; night; resizing; Angelica state recovery.
- Snow flakes (2026-12-09, user: do snow next; not built/run, snow.vsh/.fsh pass glslangValidator): `snow.vsh/.fsh`,
  `RainRenderer.snowProgram`, drawn after the splashes with the drop/splash uniforms (same loop). FLAKES 174762 x the
  rain population curve (user: the first 32768 at 1.0 looked right for 0.5, so 32768 / 0.375; then doubled) in a 48 x 32 x 48 box wrapping around the camera (divides DRIFT_PERIOD); fall 1..2 blocks/s
  on `time` (jumps once an hour like the rain), carried fully by the wind drift, flutter on a circle (period
  1.5..3 s, radius 0.15..0.4); vanilla flake shapes (user: missed the snowflakes): 3 x 3 pixel masks from
  snow.png (dot 40 %, ring 25 %, plus 20 %, cross 15 %), flake pixel 1/64..1/36 block, below 3..6 px on screen
  blended to a soft dot carrying the shape's lit share; min 1.5 px (alpha scaled by the coverage); the rain's
  density patches; hidden where a per-instance hash >= the snow weight (G of the precipitation map, so rain and snow
  overlap over the border blend); cloud bounds and height-map clipping like rain.fsh. Colour min(1.6 x fog + 0.1, 1)
  x mix(0.85, 1, light), opacity 0.8. Gusts with snow were tried (spawn in SNOW columns, flakes
  denser and carried 0.5 s of gust wind) and reverted the same day (user: gusts don't feel right).
  Wilder snow instead (2026-12-09, user picked eddies, blizzard and restless flakes; not built/run, snow.vsh passes
  glslangValidator), all linear in intensity: eddies = four travelling waves periodic over uBox (wavelengths
  ~25/19/15/13 blocks, 0.35..0.8 rad/s, tilted in height), XZ displacement from their curl (EDDY_SWIRL 4 blocks) and
  a vertical sway (EDDY_RISE 2.5), sampled at the flake's wrapped position minus the wind drift and world Y;
  blizzard = flakes carried by wind x (1 + SNOW_WIND_GAIN 1.5 x I), own accumulator `snowDriftX/Z` -> `uSnowDrift`;
  restless flutter = circle radius x (1 + 2 I) plus off-beat swings and a bob (0.5 x radius x 2 I). Amplitudes jump
  when the intensity is set (frequencies do not). Toned down the same day (user: too crazy): EDDY_SWIRL 4 -> 1.5,
  EDDY_RISE 2.5 -> 0.8, FLUTTER_GROWTH 2 -> 1, SNOW_WIND_GAIN 1.5 -> 0.5; then eddies doubled (user): EDDY_SWIRL
  3, EDDY_RISE 1.6, which is now the strength at full wind: eddies scale linearly with `Config.windSpeed`
  (`uWindStrength`), not the intensity (user). Default preview mode is eddies only (blizzard, flutter off). Base snow
  wind carry SNOW_WIND 0.7 (user: 30 % weaker), times the blizzard gain when on.
  Blizzard reworked (user: flake speed and eddies scaled by wind, half as strong, intensity doubles it back):
  `RainRenderer.blizzard(I)` = 0.5 + 0.5 I; snow drift = wind x SNOW_WIND 0.7 x blizzard (accumulated, no jumps);
  eddies = EDDY_SWIRL 3 / EDDY_RISE 1.6 x `uEddyStrength` = windSpeed x blizzard. SNOW_WIND_GAIN and the blizzard
  preview mode were removed. Then all preview switches were dropped (user): no `/clouds snowwild`; eddies always on,
  the restless flutter (FLUTTER_GROWTH, off by default) removed, flakes keep the base flutter circle. Dev preview (user: see each on its own):
  `/clouds snowwild <all|none|eddies|blizzard|flutter>` (not saved, default all) -> `RainRenderer.snowEddies/
  snowBlizzard/snowFlutter`, uniforms `uEddies`/`uFlutter`, blizzard gain gated in advanceMotion. No sound,
  no distant snow layers,
  no ground accumulation. Fog/sky/light/veil already apply under any cloud.
- Snow (planned 2026-12-09): flakes as their own program next to rain, chosen per column by the vanilla
  rule (canSpawnLightningBolt or getEnableSnow; snow where getFloatTemperature at the precipitation height < 0.15,
  which also gives snow lines on extreme hills ~y94 and taiga ~y124). Per column a snow fraction and a "can
  precipitate" flag (dry biomes: desert, savanna, mesa; the rain currently falls there too) in the tint texture.
  User decisions: blend rain and snow at borders (sleet-like band), no ground accumulation, implement directly in
  the mod (no web demo), distant snow layers ignored for now. One intensity (`rain.intensity`) for flurries..blizzard.
  Column type `client.Precipitation` (2026-12-09, user): NONE, RAIN, SNOW, SAND. Rain/snow by the vanilla rule at
  the precipitation height; SAND from a hardcoded biome list (Desert, DesertHills, Desert M), per user, not by top
  block or config. Wired in for rain (2026-12-09, re-applied from the `stormfog` commit without the storm look; not
  built/run; shaders pass glslangValidator): RGBA8 precipitation map on unit 5 (`PRECIPITATION_UNIT`, R rain, G snow,
  B sand, 0/255, linear filtered), filled with the height and tint maps (128^2 around the camera). Drops and splashes
  are hidden where a per-instance hash >= the rain weight (thinning over the border blend); near streaks and the
  layers inside MAP_REACH are scaled by it; rain and gust sounds only from RAIN columns.
  The coarse far map that limited the haze to rain columns was replaced by the storm mask (storm veil below): the
  veil hangs under every cloud, whatever the precipitation. Gusts only spawn while the camera column is RAIN (user: no
  gusts unless it rains, for now; snow gusts tried and reverted). Far streak layers beyond MAP_REACH still ignore the type (off anyway while
  SANDBOX_STREAKS).
- Storm veil (2026-12-09, taken over from the stash after the precipitation step; user: only the storm fog that is
  visible from outside, across all biomes; the stash's stormy light (`Storm`, `MixinWorld`, fog events), darker and
  smaller cloud, test-world resize and gust spray colour were left out; not built/run, rain_screen.fsh passes
  glslangValidator):
  - Storm mask: own texture on unit 6 (`STORM_UNIT`, replaces the far precipitation map, which had no other user),
    256^2 cells of 16 blocks (4096 blocks), alpha = exact cloud footprint coverage per cell, box-blurred twice over
    +-2 cells (fade ~64 blocks), rebuilt after 512 blocks or 100 ticks. The footprint is shrunk by STORM_INSET (80
    blocks) before blurring, so the fade ends at the cloud's edge; the veil box is the plain footprint. Under every
    cloud, whatever the precipitation below. Later filled from the cloud shadow.
  - Veil in `rain_screen.fsh`: density = mask x rainDensity (64/21-block 2D noise) at p.xz (straight down) x mix(0.75,
    1, exp(-depth below base / 64)); shafts and falling sheets removed; 16 steps. Extinction HAZE_MAX 0.05 x I^1.5
    from outside; under a cloud x VEIL_INSIDE 0.1, by the storm mask at the camera (must work with multiple clouds).
    Colour = `RainCloud.baseColour` (getCloudColour x rain_cloud.fsh base shading 0.7 x 0.55 x 0.85, uniform
    `uVeilColour`; no storm darkening). Drops, splashes and gust spray no longer fade with the haze (uHaze 0).
  - Fog and water (2026-12-09, user screenshot: distance fog turned white behind the grey veil, water unaffected;
    user: darken the fog as soon as we are under a cloud; agent: by the storm mask at the camera, approved; not
    built/run): `RainRenderer.onFogColours` (FogColors event; RainRenderer.INSTANCE is already on the event bus)
    lerps the fog colour to `RainCloud.baseColour` by FOG_DARKENING 1 x the blurred storm mask at the camera (CPU
    copy `STORM_COVERAGE`, bilinear, last frame's mask), so it fades in over the veil's ~64-block edge and works
    with several clouds. This also darkens the clear colour. Rain colour (user: keep it undarkened; vanilla also
    turns the fog red when looking towards the sun at sunrise/sunset, which reddened the rain): `uColour` for drops,
    splashes and rain_screen streaks no longer reads the GL fog colour (Angelica `GLState.getFogColor` dropped);
    `RainRenderer.rainFogColour` recomputes vanilla's updateFogColor without the view-dependent sunrise blend and
    without our darkening: getFogColor, blended to getSkyColor by render distance, rain/thunder darkening. Not the
    underwater/blindness/night vision/void parts.
  - Sky (2026-12-09, user: where we darken the fog also darken the sky colour and the lighting, sky first; not
    built/run): new client `MixinWorld` on `World.getSkyColor` (RETURN, isRemote) calls `RainRenderer.darkenSky`:
    lerp to `RainCloud.baseColour` by SKY_DARKENING 1 x the storm mask at the camera entity. Reaches the sky dome and
    vanilla's fog blend towards the sky. `rainFogColour` uses `getSkyColorBody` so the rain stays undarkened.
  - Light (2026-12-09, user: make the light darker so blocks under a cloud look darker; not built/run): `MixinWorld`
    also hooks `World.getSunBrightness` (RETURN, isRemote) -> `RainRenderer.darkenSunBrightness`: the sun part of
    vanilla's f x 0.8 + 0.2 is scaled by 1 - LIGHT_DARKENING 0.53 x the storm mask at the view entity (0.53 = 1 -
    (11/16)^2, vanilla's full rain + thunder). Vanilla's lightmap sky row uses getSunBrightness(1), so blocks and
    entities darken. The rain's `light` uses getSunBrightnessBody (undarkened, like the rain colour).
  - Fog distance (2026-12-09, user: pull it in up to 50 % at max, linear falloff; on an edge the camera counts half
    under the cloud; not built/run): `RainRenderer.onRenderFog` (RenderFogEvent, terrain only, fogMode >= 0) sets
    GL_FOG_START = farPlaneDistance x 0.75 x (1 - FOG_PULL 0.5 x cover); end unchanged. Cover = share of a +-FOG_EDGE
    32 block square around the camera inside the cloud footprint (exact box overlap, not the inset/blurred storm
    mask): 0.5 on the edge, linear over 64 blocks. Read "50 %" as half of vanilla's start (75 % -> 37.5 % of the
    render distance). Fog colour/sky/light still use the storm mask, which reaches 0 at the edge.
  - Rain intensity (2026-12-09, user: light darkness and fog obviously linear in rain strength): fog colour, sky,
    light and fog start all multiply their strength by `Config.rainIntensity` (rain 0 = vanilla under the cloud).
  - Veil colour (2026-12-09, user screenshot: pale tree silhouettes in the fog at rain 0.5; the half-darkened fog
    was lighter than the always cloud-coloured veil, and sky pixels collect more veil than terrain): `uVeilColour` =
    mix(`RainCloud.baseColour`, GL fog colour (Angelica `GLState.getFogColor`, after our darkening), storm mask at the
    camera). Under a cloud the veil matches the fog at any intensity; from outside it stays cloud coloured.
    Water: vanilla draws the weather before the water pass, so water covered the veil. `MixinEntityRenderer`
    cancels `renderRainSnow` for our renderer and calls `RainRenderer.render` after the water pass's translucent
    entities (`ForgeHooksClient.setRenderPass(-1)`, ordinal 3; skipped only in the debugViewDirection views).
    1.7.10 water writes no depth, so the veil still integrates down to the sea floor behind it.
- Weather test world (2026-12-09, not built/run): world type "CH Weather Test" (`world.WeatherTestWorldType`, name
  `chweather`, registered in `CommonProxy.preInit`) with `world.WeatherTestBiomes`, a `WorldChunkManager` that
  returns a fixed 3 x 3 grid of 256-block cells around X/Z 0 (borders at -128/128, outer cells extend outward):
  Cold Taiga / Ice Plains / Extreme Hills (north, z < -128), Forest / Plains / Taiga, Swamp / Savanna / Desert
  (south). River at |x| < 8 through the upper two rows, frozen in the north row. Vanilla terrain and decoration;
  spawn search returns the allowed cell nearest the centre (plains by the river). Straight borders and no mesa per
  user.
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

## Rain gust HTML prototype (2026-12-08)

- User rejected the current in-game gusts as "fat fog walls" and reaffirmed local recording
  `2026-12-08 22-18-41.mp4` as the visual target, then requested an HTML prototype.
- `webdemo/gusts.html` is a standalone offline Canvas 2D perspective study: grassy field, soft textured spray
  patches grouped into intermittent gusts, depth sorting, near-camera fades, and optional rain drops.
  Controls: opacity, patch size, stretch, softness, speed, event rate, three travel directions, manual gust,
  pause, and drag to look. No dependencies or network. Mod rendering is unchanged by this prototype.
- JavaScript syntax and a mocked-canvas runtime smoke check passed (animation, directions, pause, manual gust).
  No browser installed here, so appearance/performance remain unverified in a real browser. No project build run.
- HTML follow-up: user wants much faster, very faint, short pulses and questioned streakiness. Speed default
  45 blocks/s, range 2..150 (was 7, max 18); opacity .06, range .005..25 (upper bound 0.25).
  Stretch default 1.1, rounded texture lobes, patch aspect reduced. Groups now 12 patches within 2.4 blocks
  along wind, start delay <=.04 s, speed spread +/-2%. Fade/lifetime use distance traveled (65 blocks),
  so high-speed gusts remain brief (~1.5 s total at default) and live speed edits remain consistent.
  Mocked-canvas animation/control check and diff whitespace check passed; no browser visual verification.
- HTML controls expanded at user request: grouped sliders plus exact numeric inputs for patch dimensions,
  opacity/stretch/blur, size variation, patch count, pulse depth/width/emission window/altitude/placement,
  wind angle/speed/variation/drift, travel and fade distances, texture lobes/scatter/density/seed/colour,
  rain and view. Rate now 0..600/min, default 60 following user's request for more gusts per minute.
  Arrival timing carries overshoot forward to support high rates. Max active patches 1,000, shown in UI.
- Save preset downloads versioned JSON; Load preset reads a local JSON file and validates all settings before
  applying. Includes colour, rain toggle, and view orientation. Texture/packet edits affect new gusts; loading
  clears old gusts and sends a fresh example. Seeded texture rebuilding preserves simulation RNG state.
- Mocked-canvas animation checks passed; preset JSON round-trip preserves settings and six malformed/invalid
  preset cases are rejected without changing current values. File chooser/download and visuals have not been
  browser-tested (no browser installed). No mod compile/build run.
- User says current HTML defaults look reasonable and requested ~20 built-in presets to add impact to storms
  and make rain harsher. Added 20 named presets (including Current defaults), descriptions and Previous/Next
  comparison buttons. Variants emphasize brief, fast, low-opacity packets: fine spray, headwind/crosswind,
  low spray, isolated hits, and frequent peak-storm bursts. Selecting one keeps look direction and rain toggle;
  all remain editable and exportable through the existing JSON preset flow. These are proposed tuning variants,
  not browser-verified visual results.
- Built-in preset validation: all 20 apply and serialize successfully in the mocked-canvas runtime; pulse
  parameters pass range checks, and Previous/Next wraps correctly. Browser visuals remain unverified.

## In-game Broken gusts port (2026-12-08)

- User selected HTML built-in preset **12, Broken gusts**, for the game. `GustSpray.java` and
  `gust_spray.vsh/.fsh` now render its soft, irregular, camera-facing patches; removed the integrated dark gust
  veil from `rain_screen.fsh`. Preset: 68 blocks/s, speed +/-6%, opacity .075, ten patches per burst, size .45..1.55,
  2-block packet depth, 16-block width, emission spread .06 s, altitude .5..3.8 above ground, spawn 30 blocks
  upwind with +/-5 lateral variation, travel 65 blocks, fade in 4/out 13, 80 events/minute at full wind/gust.
- Shader uses the same 20 seeded six-lobe patterns as the HTML, with analytic Gaussian broadening approximating
  Canvas blur (.75, cap 28px). Mild 1.1x stretch, 2.3 x 2.1 block patch size, camera fade .4..2.8 blocks. Colour
  is HTML #b5bebe scaled by game skylight; scene-depth soft intersection, precipitation-height clipping, cloud
  bounds and rain haze attenuation integrate it with Minecraft. Pattern/parameters match; blur, perspective and
  lighting are not pixel-identical to the HTML.
- Events still follow configured world wind direction and existing rain/wind >.4 gating, with strength/rate
  modulation. The packet drives the existing plant/rain/splash/sound profile; visual travel speed is separate
  from extra physical wind so it does not add 68 blocks/s to drops. No veil suppression of nearby drops.
- Gust state clears on world change or discontinuous game time. Patch update handles frame-spanning emission
  delay. Max 96 patches, two vec4 arrays (768 vertex uniform components, below GL3.3 minimum with matrices).
  Same-colour premultiplied spray composes without inter-patch sorting. Draw runs inside existing state guard.
- Existing `GUSTS_ONLY=true` preview remains enabled. No compile, shader compile, build or game run performed.
  Source/math checks passed: uniforms/varyings, uniform budget, preset selection and all 20 texture seeds,
  delayed emission at 10/20/30/60/144/240 fps, scene depth reconstruction, and blend order invariance;
  `git diff --check` passed. In-game appearance and performance still need user verification.
- Wind scaling follow-up: user judged the initial port appropriate for wind 0.4 and wants much more at 1.0.
  Severity clamps (wind-.4)/.6; speed now 68..136 blocks/s, event rate baseline 80..320/min and patch count
  10..20. Existing gust-strength gating still attenuates rate/opacity near the rain/wind threshold (zero at or
  below .4); removed the redundant extra wind multiplier on event rate. At full rain/wind the targets are
  136 blocks/s, 320 events/min, 20 patches/event; low opacity and fixed travel keep hits faint and short.
  Each newly spawned burst captures speed/count; existing bursts finish within about a second.
- CPU spray capacity raised to 192, drawn in batches of at most 96 to retain GL3.3 uniform limits. Source/math
  checks passed for monotonic scaling, threshold gates, full-storm values and all 0..192 batching counts;
  previous shader-interface/depth/texture checks and diff whitespace check passed. No build or game test.
- Gust tuning correction: user found max-wind travel too fast, requested more/thicker spray, and reported almost
  nothing at 0.5. Visual activation now uses one smoothstep(.4,.5,min(rain,wind)) on event frequency only;
  it no longer multiplies both frequency and opacity by physical gust strength. Physical wind/grass forces keep
  their existing independent strength. Severity clamps (wind-.5)/.5.
- New targets at wind .5/.75/1 (rain >=.5): speed 60/66/72 blocks/s; 120/240/360 events/minute; 16/24/32
  patches/event; opacity .075/.0825/.09; patch size multiplier 1.1/1.25/1.4; packet depth 3/4/5 blocks.
  This makes medium settings visible and max settings thicker/more frequent with only modest speed growth.
  Packet emission delay stays .06 s and travel 65 blocks. Values are captured on spawn.
- Raised physical event capacity 8->16 in Java and all three consuming shaders, CPU patches 192->640 while
  retaining 96-patch draws. Initial 512-patch proposal exceeded capacity in the math simulation (peak 532),
  so added headroom. One simulated hour at full wind, seed 12: peak 532 active patches, two events skipped
  at the 16-event limit. Source/interface, gate/monotonicity, medium-setting targets, and all 0..640 batch
  counts checked; no compilation, build, GPU timing or in-game verification performed.
- User requested disabling the temporary gust-only preview. `RainRenderer.GUSTS_ONLY` is now false, restoring
  rain sound, haze, distant streaks, drops and splashes alongside the spray. This change has not been built or
  checked in game.
- User requested gust travel speed directly follow wind speed. `Gusts.travelSpeed()` now reads `Wind.speed`
  every frame: 36 + 3.2 times steady wind blocks/s. At wind settings 0.4/0.5/0.75/1.0, gust travel is
  55.2/60/72/84 blocks/s. Active gust envelopes and spray patches share that current speed; their lifetime and
  fade use distance travelled so changing the wind does not jump or reset them. Each patch keeps its existing
  ±6% speed variation. Numerical speed and changing-wind distance checks plus `git diff --check` passed.
  No build or in-game verification performed.
- Gust tuning 2026-12-09 (user: too fast, more variation, opacity leaning lower): travel 12 + 1.2 x wind (21 at
  wind .5, 30 at 1); per-gust variation +/-22 % on all parameters, direction +/-12 deg; opacity factor
  0.25 + 0.95 r^2. MAX_GUSTS 24, spray capacity 1024. `webdemo/gusts.html` is now a WebGL2 port of rain.vsh/fsh,
  Gusts/GustSpray and gust_spray shaders (defaults = game) with experiments for "rain blowing in your face":
  darker/less foggy mist, radial stretch, along-travel blur, fly-by streak layer. User to pick values.
- Gust height and block cut (2026-12-09, user: spawn higher too, cut out parts where they hit blocks, full blocks only,
  glass counts, leaves not; only spawn where they can see the sky; not built/run, gust_spray.fsh passes
  glslangValidator): the lift (MAX_LIFT 24 x r^2 above the ground) was removed again the same day (user: put gusts
  back on the floor), so the bottom is the ground at the camera column (min with camera Y). `Gusts.spawn` drops the
  event unless `canBlockSeeTheSky` at the gust's
  spawn point and bottom (heightmap, so leaves or glass overhead block it; unloaded chunks never see sky). The spray
  is cut by a solid height map (R32F, unit 7 `SOLID_UNIT`, same 128^2 area and rebuild as the height map): per column
  the top of the highest full block, scanning at most SOLID_SCAN 16 blocks down from the precipitation height (else
  that depth). Full = material blocks movement, not leaves, and renderAsNormalBlock or BlockBreakable (glass, stained
  glass, ice). Heightfield only: spray under a full-block overhang is cut too, and in a column whose canopy has more
  than 16 blocks of air below the cut sits at that depth. The gust profile (rain wind, plant sway, sound) is not cut.
  Spray beyond the 128^2 map is not cut (scene depth still occludes it).
- Sandbox rain port 2026-12-09 (user: rain like `Voxel plains sandbox.html` shader style, that is the storm, scale
  down for lighter rain): `rain_screen.fsh` gained the sandbox's 11 near streak shells (radii 0.35 x 1.42^i,
  columns 0.07 + 0.022 r, speeds 7..9.5 at intensity 1 via uFall / 1.2, 10 % big drops, brightened to
  1.5 x fog + 0.05, alpha 0.55 x sum, max 0.85), composited first; density uNearStreaks = 0.9 x intensity.
  Haze density is multiplied by falling 3D sheets (0.55..1.45, ~0.9 cells/block tiled over 1024, fall 8 blocks/s,
  wind-sheared). Not ported: sandbox fog/sky darkening, sun back-glow, its splashes/drips. Particle drops, distant
  layers and haze stay. Not built or checked in game.
- Rain colour 2026-12-09 (user: "hint of biome tint, hint of blue"): drops, splashes, distant layers and near
  streaks all use mix(min(1.5 x fog + 0.05, 1), biome rain tint, BIOME_TINT 0.25) (constant in rain.fsh,
  splash.fsh, rain_screen.fsh). Haze stays fog x 0.72.
- 2026-12-09 user: sandbox looked better than the game, "rain streaks look way worse". `RainRenderer.SANDBOX_STREAKS`
  (preview switch, true) skips the particle drops and distant streak layers, leaving only the sandbox near shells
  (splashes, haze, spray unchanged). Not built. Open: sandbox veil colour/strength and its fog pull-in (20..58).
- 2026-12-09: splashScale x 0.8 (crown, bead width, throw height 0.8; sideways reach ~0.72 since it grows with
  scale^1.5). Near shells fade when looking steeply up/down: x mix(smoothstep(0.2, 0.6, horizontal), 1,
  smoothstep(1, 4, radius)); shells >= 4 blocks unaffected. SANDBOX_STREAKS true again.
- 2026-12-09 (user: at 0.1 the near rain fell super slow and converged behind the camera, should be parallel):
  near streaks and haze sheets now use uTime (Wind.time) at the sandbox speeds 7..9.5 / 8 blocks/s at every
  intensity, and slant uWind / (26 x 1.2) (storm value) instead of uSpeedScale-based. Intensity only changes their
  density. Distant layers and particle drops unchanged.
- 2026-12-09 (user: try killing the closest drops): rain_screen FIRST_NEAR_SHELL = 2 skips the 0.35/0.5-block
  shells (the nearK-widened ones); nearest streaks now at 0.71 blocks.
- 2026-12-09 grass sway not working with updated Angelica (2.2.52, Celeritas 2.6.3): Celeritas moved
  glShaderSourceSafe from GlShader.<init> into static compile(ShaderType, name, source), so MixinGlShader's
  ModifyArg silently missed (require = 0) and the terrain shader was never patched. MixinGlShader now also captures
  the name at compile HEAD and patches the source there; the <init> path stays for older Celeritas. Other hooks
  (copyRawBuffer/push, vertices, blockRenderContext, setupState) still match 2.6.3; quad_relative (vertex pulling)
  keeps vertex alpha. Not built.
- 2026-12-09 grass vibrated: flutter phase was Time * (4 + 0.2 * wind) with per-vertex gust wind, so the phase
  raced (Time up to 3600 s) whenever gusts changed the wind. Now Time * 5; wind only scales flutter amplitude.
- 2026-12-09 plant sway rework (user: plants moved then snapped back like rubber; "they don't have to be aligned
  with gusts, just make them sway hard, in sync, in a nice pattern with wind strength"): plant_sway.glsl no longer
  reads the gust events (PlantSway stops uploading them). Waves 16 blocks long roll downwind with a 1.6 s period
  (constant frequency), curved across the wind (0.8 sin(side 2pi/40)), anchored to the gust-front offset. strength =
  wind / 15: lean 0.05 + 0.32 s, swing 0.04 + 0.34 s along the wind, 0.25 x swing across at half phase, flutter
  0.006 + 0.02 s at 7 rad/s. Tip up to ~0.75 blocks. Not built.
- 2026-12-09 (user: only a super gentle sway below 0.4, max is fine): lean/swing = 0.01 + 0.03 min(s/0.4, 1) +
  0.33/0.34 smoothstep(0.4, 1, s), flutter 0.004 + 0.022 smoothstep: tip ~0.08 at 0.4, unchanged ~0.75 at 1.
- `/clouds ramp [seconds]` (2026-12-09, user: just for fun; not built/run): sets rain and wind to 0 and raises both
  linearly to 1 over real time (default 30 s, min 1), advanced in `RainRenderer.render` (`advanceRamp`, so only while
  our weather renders); Config fields set directly per frame, `Config.saveRain` once at the end; setting rain or wind
  cancels it.
- Configurable weather parameters (2026-12-09, user: note for the future, make all the parameters we just tuned
  configurable; not started, see Todo.md). Currently constants:
  - `RainRenderer`: FOG_DARKENING 1, SKY_DARKENING 1, LIGHT_DARKENING 0.53, FOG_PULL 0.5, FOG_EDGE 32,
    HAZE_MAX 0.05 (veil), FLAKES 174762, SNOW_SIZE_XZ/Y 48/32, SNOW_OPACITY 0.8, SNOW_WIND 0.7, blizzard 0.5 + 0.5 I,
    storm mask STORM_CELL/BLUR/INSET 16/2/80.
  - `rain_screen.fsh`: VEIL_INSIDE 0.1, VEIL_GROUND 0.75, VEIL_FALLOFF 64.
  - `snow.vsh/.fsh`: EDDY_SWIRL 3, EDDY_RISE 1.6, eddy waves, fall speed 1..2, flutter radius/period, flake pixel
    size 1/64..1/36, shape mix, colour 1.6 x fog + 0.1.
  - Gust spray cut: `RainRenderer` SOLID_SCAN 16.
- Rain and wind up to 2 (2026-12-09, user: allow up to 2.0; not built/run): `Config.MAX_WEATHER` 2 for load, setters
  and `/clouds rain|wind` (tab completion adds 2). Above 1 everything that scales keeps scaling (population
  I x (0.5 + 0.5 I) = 3x drops/splashes/flakes at 2, veil I^1.5, blizzard 0.5 + 0.5 I, wind 30 blocks/s); the fog
  colour, sky, light darkening and fog pull-in are capped at their rain-1 values. `/clouds ramp` still goes to 1.
- Blowing sand (2026-12-09, user: like a modern mod, sand throws particles above wind 0.4, number and speed scaled
  with the wind, so dry areas like deserts spray; not built/run): `client.SandDrift.tick`, called every client tick
  from MixinEntityRenderer's addRainParticles hook (our weather renderer only). Strength = (windSpeed - 0.4) / 0.6;
  ATTEMPTS 24 x strength random columns within 32 blocks per tick; spawns where the top block (below the
  precipitation height) is `Blocks.sand` (sand and red sand), only under the cloud (user: clouds are the storms;
  footprint, below its base) and only in columns whose Precipitation is NONE or SAND (user: non-rain, non-snow). Particle
  `Grain` = vanilla EntityDiggingFX (block texture, 0.6 grey, render colour), gravity 0.3, 0.6..1 x scale, 20..60
  ticks, starts with 0.5..1 x wind velocity and a small lift, then pulled towards the wind velocity (15 %/tick) and
  hops off the ground (30 %/tick when on ground) with lift x strength (capped 2). Savanna has no sand blocks, so only
  sandy spots there blow; sand by block, not by the Precipitation SAND biome list.
  Looks like Pretty Rain (2026-12-09, user: switch to Pretty Rain-1.21.1-NeoForge-1.1.4.jar's look; read with javap,
  MIT, Leclowndu93150 + PigCart port of an older Particle Rain; credited in README.md; the brief Particle Rain style
  version with generic puffs and haze was replaced): two `SandDrift.Kind`s of EntityFX `Dust`, map-colour tinted,
  fade in/out over 20 ticks, pulled 15 %/tick towards kind.wind x our wind (Pretty Rain: fixed 0.2/tick on +x +z):
  DUST = Pretty Rain's dust.png (64^2 sheet of ~17 single-pixel specks, copied to
  `assets/cloudedhorizons/textures/blocks/dust.png`, stitched into the block atlas by `SandDrift.onTextureStitch`,
  layer 1), particleScale 20 (4-block quad = Pretty Rain size 2), drawn 1.5 + sin(age / 20) blocks up, gravity 0.1,
  0.85 x wind, 60..100 ticks, 12 attempts/tick; MOTE = vanilla generic sprite 0 (layer 0) at scale 1.25 (~one block
  pixel; Pretty Rain uses dust.png at size 0.1), gravity 0.2, hops 0.1 x strength on landing, 0.9 x wind, 40..60
  ticks, 16 attempts/tick. Radius 25 (Pretty Rain particleRadius). `SandDrift.INSTANCE` registered in ClientProxy.
  Not ported: Pretty Rain's sandstorm sounds, shrub (tumbleweed), its vanilla-rain/sand-tag gating.
  Standing fountains fix (2026-12-09, user screenshot: particle fountains that stand still): vanilla
  Entity.moveEntity zeroes motionX/Z on a horizontal collision, so particles blown into a step or wall stayed there
  (dust sheets as standing clouds, motes hopping in place as fountains). Now stepHeight 1 (climb single steps) and on
  isCollidedHorizontally they fade out over BLOCKED_FADE 5 ticks and die (like Pretty Rain's removeIfObstructed).
