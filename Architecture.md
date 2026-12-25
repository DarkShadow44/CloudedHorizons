# Architecture

This is the high-level overview of Clouded Horizons. Update the matching section when a change adds, removes, or
reshapes a class, shader, pass, buffer, data flow, or design decision described here. Keep details that matter only
inside one file in that file's comments. Planned work belongs in `Todo.md`.

## Environment

- Minecraft 1.7.10 (Forge). The server owns cloud state and sends it to clients, which render the clouds: the morph
  time and what shapes the clouds (`CloudState`). Either side may lack the mod (`acceptableRemoteVersions = "*"`).
  Without the mod on the server, each client advances its own clocks and uses its own config.
- Angelica, LWJGL3ify, and OpenGL 4.3. The renderer needs compute shaders, storage buffers, and indirect draws. If
  OpenGL 4.3 is unavailable, it logs an error and stays off.
- Angelica routes the mod's GL calls through its `GLStateManager`. GL getters use Angelica's cache, and Angelica
  emulates `glPushAttrib`/`glPopAttrib`. The mod relies on that state handling. Its own programs do not use fixed
  function state.
- ModularUI2 for the config screen.

## Entry points

- `CloudedHorizons` is the Forge mod entry point. `CommonProxy` loads `Config` and registers the network channel and
  server ticker on both sides, including the integrated server, and the server's `/clouds` when a server starts.
  `ClientProxy` registers key bindings, the client's `/clouds` command, and the client ticker. It also passes server
  messages to the renderer.
- `CloudTime` stores morph time as `WorldSavedData` in `data/cloudedhorizons_time.dat`. It is shared by all dimensions
  and independent of world time. It also holds the clouds' seed, saved with the world: taken from the world's seed
  when the save first gets one, changed by `/clouds seed`.
- `CloudServerTicker` advances the morph time by `Config.morphSpeed` on each FML server tick. The integrated server
  stops ticking while the game is paused. The ticker sends the morph time and the speeds (`Config.regionSpeed` too)
  through `network/CloudTimeMessage` on `network/CloudNetwork` when clients log in, every 100 ticks, and immediately
  after a speed change. The client does the rest from there (see Updates and morphing).
- `CloudRegions` holds the cloud regions of one dimension as `WorldSavedData`, saved in that dimension's
  `data/cloudedhorizons_regions.dat`, in priority order (a region added later lies on top), at most 255. A new
  world has none, so no clouds until a region is spawned. The list is replaced on every change, never changed in
  place. Every tick the ticker ages its regions by `Config.regionSpeed` (`CloudRegions.advance`) and drops those
  whose lifetime is over.
- The ticker builds each loaded dimension's `CloudState` every tick (`CloudState.of`: its regions, the save's seed,
  the types they use and the server's settings) and sends it through `network/CloudStateMessage` to the players in
  that dimension whenever it changes, to a player when they log in, and when they change dimension. A region's age
  alone is no change (`CloudRegion.equals` leaves it out); the clients age the regions on their own, and the states
  go out again with every morph time message, so their ages stay in step. The types go as
  their JSON, since a client may not have their files; a region whose type the server does not have is left out.
- `CloudsServerCommand` is the server's `/clouds`, for operators (permission level 2). It acts on the sender's
  dimension; positions and sizes are in world coordinates. Without arguments, or with unknown ones, it lists its
  subcommands, one per line (long ones over two lines); replies that do not fit a line go over two.
  - `spawn <type> [x z] [sizeX sizeZ] [lifetime] [growTime] [direction] [speed]` adds a region on top: of the type
    (required; without it, each argument is explained on a line of its own), centred on x and z (default: the
    sender's position; `~` for relative coordinates), of the size (default 10000 x 10000), rounded to whole voxels. It
    lives for the lifetime in ticks (default one day, 24000; 0 for ever), grows and shrinks over the grow time in
    ticks (default 0), and moves in the direction in degrees like a yaw (default random) at the speed in world
    coordinates per second (default 0.6, about vanilla's cloud drift; at most 100).
  - `info` lists the regions above the sender, with their age and motion; `remove above` deletes them; `remove all`
    deletes all of the dimension's.
  - `morph [speed]` shows or sets and saves the server's `Config.morphSpeed`; `speed [speed]` the same for
    `Config.regionSpeed`, how fast all regions move and age; `seed [seed]` the world's seed.
- `mixin/MixinWorld` turns off vanilla's global weather on the server, so it never rains or thunders everywhere at
  once; weather is meant to come from the clouds. Before `World.updateWeatherBody` (a Forge method), it switches rain
  and thunder off and keeps their countdowns from running out; vanilla fades a running rain out. It also overrides
  `/weather` and `/toggledownfall`. Applied on both sides (the integrated server too), and acts only on the server.
- `mixin/MixinRenderGlobal` replaces `RenderGlobal.renderClouds` in surface worlds when `Config.enabled` is on. It
  calls `CloudRenderer.render`.
- `mixin/MixinEntityRenderer` extends the world projection's far plane to `CloudRenderer.getRequiredFarPlane()`, the
  distance to the farthest corner of the part of the cloud region the coarsest level covers. Vanilla uses twice the
  render distance. The clouds and terrain must use the same projection because its far plane affects depth mapping.
  Depth precision comes almost entirely from the near plane. Angelica's NotFine also extends the far plane for its
  clouds; both use the larger distance. Shader packs that linearise depth with their own `far` uniform may disagree with
  it.
- `mixin/MixinGuiOptions` adds a 20x20 "CH" button to vanilla's options screen, at `width / 2 + 160` beside the first
  row. Distant Horizons uses `width / 2 - 180` (id 99), so both buttons fit.
- `client/KeyBindings`: "Open Config" key, unbound by default.
- `client/CloudTicker` handles per-tick morph updates (see Rendering).
- `client/CloudsCommand` is the client's `/clouds`. In 1.7.10 a client command hides a server command of the same
  name, so it handles only its local subcommands and sends every other line to the server as a chat message
  (`sendChatMessage` goes straight to the server). On a server without the mod it handles `morph` and `seed` itself.
  - `flyspeed [speed]` changes creative flight speed on the client. In singleplayer it also changes the integrated
    server's player, so the value is saved in `level.dat`.
  - `preview` toggles the preview's field in the world (`CloudRenderer.toggleWorldPreview`), on this client only.
    - One standing region of the edited type (`Config.cloudType`), 10000 x 10000 world units, in the world's seed.
    - Centred where the player stands when it is turned on; it replaces all of the world's regions.
    - The morph clock keeps running, unlike in the config screen's preview. Leaving the world turns it off.
  - On a server without the mod, `morph [speed]` shows or changes and saves `Config.morphSpeed`; `seed [seed]` does
    the same for `Config.seed`.
  - `profile` toggles `client/GpuTimer`, off by default. It places `GL_TIME_ELAPSED` queries around noise generation,
    combining, mesh clear/select/count/scan/write, the opaque draw, translucent ordering and culling, and the
    translucent draw. A ring of queries is read a few frames later without a stall. Every 2 seconds, it logs each
    section's average and maximum per run (a section can run once per level, or only while the clouds morph), then the
    totals: drawing per frame, field and meshing per tick, and all of it per second.
  - It also logs the GPU memory of the clouds (`CloudRenderer.logMemory`), when turned on and whenever the levels are
    recreated, and replies with the total. Per level: the voxel texture, the noise tiles (the pool's current size) and
    the region map; for the mesh: the face buffer and the commands and order. Computed from the sizes, not queried from
    the driver.
  - `benchmark` runs `client/CloudBenchmark`, a reproducible measurement, about 3 minutes.
    `benchmark <position>` measures only one camera position.
    - `name=value` arguments change its fixed values for that run, e.g. `benchmark under-up-35 lod=16 distance=1024`:
      `lod`, `distance`, `blend`, `fade`, `softness`, `dropoff`, `seed`, `morph`, `frustum` (0 or 1), `region`,
      `width`, `height`, `fov`, `warmup`, `measure` (ticks) and `type` (a saved type's id). The report lists the changed
      ones. The cameras keep their distances to the region's edge when `region` changes.
    - One standing 6720 x 6720 unit region of the saved type `cumulonimbus`; the report holds its JSON, so a changed
      type shows when comparing runs.
    - Fixed settings by default, changed in memory only and restored after the run: LOD size 32, render distance 1680,
      softness 0.1, drop-off 32, morph speed 1, seed 0, frustum culling on.
    - Drawn offscreen at 3840 x 2160 (`CloudRenderer.renderOffscreen`) from 21 fixed cameras in turn. The levels
      follow the current one, and the world's clouds are not drawn meanwhile.
    - The first camera, `reference`, is a worst case no player sees: 16 voxels outside the region's west edge, 128
      voxels up, looking east into it. It is the only camera of the results before the others were added.
    - The other 20 are where a player would be, at world Y 100 to 250 with the field bottom at 160: outside the
      region, at its edge, under it and in the lowest voxels, in several directions and pitches.
    - Each position restarts the morph time, so every run sees the same clouds. Then 40 ticks of warm-up and 80
      measured ticks with the `GpuTimer`s' run totals. The reference keeps its earlier 80 and 200 ticks.
    - Warns in chat when the GPU clock is not fixed, with the command to fix it (amdgpu on Linux only, from its
      performance level in `/sys`).
    - Saves `profile.txt` (GPU, settings, memory, a summary line per position, then per position the camera, faces,
      every section's average and maximum, the totals) and a screenshot per position (`NN-name.png`)
      into `cloudbenchmarks/<run>` in the game directory, numbered 001, 002, ...
- `mixin/MixinEntityPlayerSP` is a development hack. It scales the creative flight rise/sink impulse (vanilla 0.15
  per tick) by `flySpeed / 0.05`, so flight speed also affects vertical motion.

## Config

`Config` holds the Forge settings. `general.enabled` switches the clouds on or off. `Config.save()` writes the
settings and cloud type back to disk.

Global settings:

- `clouds.height`: world Y of the cloud field's bottom.
- `clouds.softness`: width of the translucent shell, in noise.
- `clouds.shellThickness`: about the thickest that shell gets, in whole voxels (0..64, default 3), a client setting.
  Zero means no limit. See Generation.
- `clouds.morphSpeed`: morph rate. Speed 1 means 0.05 noise-time units per second of game time; 0 stops morphing.
  Default: 1. `/clouds morph` also sets it.
- `clouds.regionSpeed`: how fast the cloud regions move and age. 1 means at their own speed and lifetime; 0 keeps them
  still. Default: 1. The server's `/clouds speed` also sets it.
- `clouds.ticksBetweenMeshes`: ticks left out between two remeshes while the clouds morph (0..20,
  default 1; 0 = every tick, 20 = about once a second), a client setting. More than 1 makes the morphing step
  visibly. See Rendering.
- `clouds.lodSize`: chunks per side of each LOD level (4..32, default 8). See Rendering.
- `clouds.renderDistance`: cloud reach from the camera in voxels (32..3840, default 512), independent of
  LOD size. See Rendering.
- `clouds.lodBlend`: width in voxels of the band in which a LOD level blends into the next coarser one (0..1024,
  default 16; each band is clamped to what its level always covers). Zero switches hard.
- `clouds.distanceFade`: width inside the render distance in voxels over which the clouds thin out, and over its
  outer quarter also fade (0..1024, default 200, about 40 % of the default render distance). Zero makes a hard cut.
- `clouds.regionSizeX` and `clouds.regionSizeZ`: the dimensions in voxels of the preview's region, and of the one
  region a client draws on a server without the mod (32..8192, default 1024). See Rendering.
- `clouds.lodCentreOrigin`: debug setting that fixes the LOD levels at the world origin (default false).
- `clouds.frustumCulling`: debug setting for frustum culling (default true). False draws everything, to compare.
- `clouds.occlusionCulling`: debug setting for occlusion culling of the translucent faces (default true). False
  draws them all, to compare. See Rendering.
- `clouds.halfResolutionTranslucent`: the translucent faces at half resolution (default false), for GPUs that are slow
  at blending many pixels. Leaves thin cracks along the edge of opaque cores.
- `clouds.dropOff`: fade width inside the cloud region's edge in voxels (0..1024, default 32). Zero makes a hard cut.
- `clouds.seed`: noise seed on a server without the mod (default 0), also set by `/clouds seed` there. With the mod,
  the world's seed is used (`CloudTime`).

Cloud types (`CloudType`) describe what the clouds look like. A type only decides the noise; everything after it
(softness, morph speed, seed) is global.

- `CloudTypes` holds the saved types by id, sorted. A type's id is its file name without `.json`: `a-z`, `0-9`, `_`
  and `-`, up to 32 characters.
- Built-in types cannot be changed or deleted, only copied:
  - `<empty>` (`CloudTypes.DEFAULT_ID`): the defaults of `CloudType`, without a file. It is always first in the
    dropdown. The brackets keep it apart from every file's id.
  - Types shipped in the jar under `assets/cloudedhorizons/cloudtypes/`, listed in `CloudTypes.BUILT_IN_IDS`:
    `cumulus_cauliflower` and `cumulus_humilis` so far.
- The JSON files in `.minecraft/cloudtypes/` are the player's own types. They are read at start. A file that cannot
  be read, has an invalid name, or has a built-in type's id is logged and skipped.
- `clouds.type` in the config names the type the clouds use (default `<empty>`). If it does not exist, `<empty>` is
  used.
- `Config.cloudType` is a copy of that type, the one the clouds use, and the draft the screen edits.
  `Config.saveCloudType()` writes it back to its file.
- Gson reads and writes the files. Missing JSON keys keep their defaults; `CloudType.fromJson` rejects an invalid type
  as a whole. Limits for each setting are constants in `CloudType` and `NoiseLayer`.

A type has:

- `cutoff`: the summed-noise threshold (-1..1, default 0).
- `storminess`: how stormy the clouds are (0..1, default 0). For now it only darkens them; rain and thunder are meant
  to follow it.
- 1..8 `NoiseLayer` entries (`MAX_NOISE_LAYERS`). Each has `scaleX/Y/Z` for feature size in voxels,
  `multiplier`, `offset`, `bottom`/`height` for its height band above the global cloud height, and
  `fadeBottom`/`fadeTop` for fall-off distances inside that band.

`client/CloudConfigScreen` uses ModularUI2 and fills the screen with three parts:

- the cloud settings on the left, under the title "Cloud Settings";
- the preview in the middle;
- the global settings on the right, under the title "Global Settings".

Each column is a `ParentWidget` with its own row counter. Each setting has a text field and a slider that edit the
same value. A thin line behind each slider marks its track. Changes apply immediately. Softness and cloud-type
changes regenerate the field through `CloudRenderer.fieldChanged()`; height only moves it.

Saving:

- Global settings are saved at most once a second and when the screen closes (`Config.save()`).
- Cloud-type changes are a draft. `Config.cloudType` is the draft, so the clouds show it live. The saved version
  stays in `CloudTypes`.
- "Save" and "Reset" sit in the button row below the type and its name. They are grey and do nothing while there are no
  unsaved changes. "Save" writes the type (`Config.saveCloudType()`), "Reset" throws the changes away, back to the
  saved version.
- Escape or the inventory key with unsaved changes opens a prompt instead of closing: "Save", "Discard" or "Back".
  The screen catches these keys itself, since ModularUI2 has no hook before closing. While a prompt is open, they
  close only the prompt.
- The draft and its unsaved flag are static. The draft survives the screen reopening after a button press, and a close
  without the prompt (e.g. a disconnect); it is only lost when the game exits.
- A button only asks for the reopening, which happens on the screen's next update (`reopen`). Until then the buttons do
  nothing: a quick second "-" would remove a layer past the end.
  - Reopening while the click is handled made the screen vanish. ModularUI2 swaps the screens at once, but the tick's
    remaining mouse events still go to the old one, and ModularUI2 then closes the new one.

The cloud settings column:

- The type dropdown, over the whole column width without a label.
  - It picks the type the clouds use (`clouds.type`) and edits it. It has a button background
    (`GuiTextures.BUTTON_CLEAN`), as in LittleTiles.
  - It is locked and grey while the draft has unsaved changes. A change while it is open closes it first.
- The name row: the type's name (its id) in a text field. A changed name is part of the draft. On "Save" the type is
  saved under the new name and the old file is deleted. Built-in types cannot be renamed.
- A row of four buttons: "New", "Delete", "Save" and "Reset".
  - "New" asks for an id and saves a copy of the selected type under it, then selects it.
  - "Delete" asks first, then deletes the type's file and selects `<empty>`. It is grey for built-in types.
  - "New" and "Delete" are grey while the draft has unsaved changes; "Save" and "Reset" while there are none.
- Some space, then the title "Cloud Type Settings" over the type's own settings.
- A built-in type is shown but cannot be changed: its fields and sliders stay at the saved values, and "+", "-" and
  "Import" are grey. A hint above the bottom buttons says to copy it with "New".
- Cutoff and storminess (storminess only redraws, no regeneration).
- A layer bar that selects layers. "+" adds an octave with half the last layer's scale and multiplier;
  "-" removes the selected layer. The screen reopens after either change.
- Rows for the selected layer appear below the bar.
- "Import" and "Export" at the bottom left use `client/CloudTypeFiles` and native LWJGL3 TinyFileDialogs. They read
  or write the same JSON, starting in `.minecraft/cloudtypes`. Import replaces the draft, not the
  saved type; export writes the draft. The result appears just above them.

The global settings column has three groups, each under a title:

- Base: height ("Cloud Y"), softness, shell thickness ("Shell"), and render distance ("Distance").
- Expert: remesh ticks ("Mesh skip"), LOD size, LOD blend, distance fade ("Dist. fade"), and
  drop-off.
- Debug: region size ("Size X", "Size Z", and a temporary "Radius" control that sets both to twice its value; the
  preview's region, and the region on servers without the mod),
  "Centre", a switch for `Config.lodCentreOrigin`, and "Culling", a switch for `Config.frustumCulling`.

LOD size and distance recreate all levels. They apply at most twice a second, even while a slider is held, and again
when the screen closes. Distance fade and LOD blend remesh through `CloudRenderer.meshChanged()`; the levels also
combine again after a distance fade change (thinning, below). Region size applies immediately. Drop-off regenerates the
field.

`client/CloudPreviewWidget` draws through `CloudRenderer.renderPreview` into its rectangle, with viewport and scissor
from the GUI transform. It shows a noon plains sky (0x78A7FF), white clouds, and a camera orbiting, in field
coordinates, the centre of the part of its field the coarsest level covers. Only cloud settings affect the
preview; world colours do not, and global cloud height does not move it. Drag to orbit and scroll to zoom from 8 to
8192 voxels. The camera position survives screen reopenings.

The preview turns off the scissor test after its clear, and MUI2's stencil test. Both are meant for the screen, but
would also apply to the framebuffers of `CloudOcclusion` and `CloudHalfResolution`.

The preview shows its own field, which stays put whatever the regions and the player do:

- While it is drawn (`CloudRenderer.previewing`: in this frame or the last one, so the screen reopening after a
  button press does not switch back and forth), the clouds show one region of the edited type (`Config.cloudType`)
  and the configured size ("Size X", "Size Z"), centred on the world origin and standing still, in the world's seed.
  The LOD levels stay on the origin too, whatever the player and "Centre" do.
- Its morph time is always 0, so its shapes do not change either, and a type always looks the same in it
  (`CloudRenderer.noiseTime`).
- It is the same mesh as the world's, so the world behind the screen shows the preview's field too while the screen
  is open. Opening and closing the screen regenerates the field once.
- `CloudRenderer.prepare` updates that mesh even on the main menu, without a world.
- The preview camera often orbits outside level 0, where cross-level translucent ordering can blend the shell
  incorrectly.

## Rendering

### Components and frame flow

- `client/CloudRenderer` is called by the mixin. It owns the clocks, GPU timers, and programs compiled by
  `client/Shaders`.
- `CloudState` holds what shapes the clouds, which every player must share: the regions, the cloud types they use,
  the seed, the noise choice, softness and drop-off. The renderer reads these only from it, once per frame
  (`CloudRenderer.state`). Rendering settings (LOD size, distance, fades, cloud height) stay in
  `Config`; the morph time has its own sync.
  - `CloudRenderer.currentState` picks it each frame, and a changed state regenerates the field.
  - On a remote server with the mod, it is the server's last `CloudStateMessage`, for the player's dimension. The
    config screen changes only the local config there, so its edits do not show in the world.
  - In singleplayer and on the LAN host, it is the integrated server's regions and seed with this side's types and
    settings (`CloudState.of`), with `Config.cloudType` itself, so edits show live. The integrated server reads the
    same `Config`, but it stops ticking while a screen pauses the game, so its messages would bring the screen's
    edits only after closing it.
  - Without the mod on the server, `CloudState.fromConfig` builds it from the local config: one region of the
    config's type and size, centred at the world origin, and `Config.seed`. Leaving a server goes back to it.
- Each `client/CloudLodLevel` is a chunked grid of same-sized voxels. Its chunks share one voxel
  texture, so faces can be culled across chunk borders.
- `client/CloudMesh` combines all levels into one face buffer, one array of draw commands, and one translucent order.
  Each level writes into its own ranges. The translucent order puts the coarsest level first. All levels are drawn
  with two draws: opaque, then translucent.

On the first frame, `CloudRenderer` checks for OpenGL 4.3, compiles programs, and creates the levels and mesh. A
failure disables clouds for the session. Each frame, it pushes GL state, updates the levels to the current clocks
(`CloudLodLevel.update`), rebuilds the mesh if needed (`CloudMesh.build`), and draws it (`CloudMesh.draw`).

Rendering uses Minecraft's matrices and cloud colour. The camera position comes from an interpolation of
`mc.renderViewEntity`, because `RenderManager.renderPos*` has not been set yet when clouds are drawn below Y 128.
After drawing, the renderer restores GL state. It restores the program and vertex array explicitly because they are
outside the attribute stack, and it leaves the current colour white, as vanilla does.

Cloud settings and positions are in voxels, the size of a level-0 voxel. They do not depend on field size or LOD level.

### Cloud region

A `CloudRegion` is an X/Z rectangle in voxels with a cloud type (by id). Outside all regions there are no clouds.

- The regions come as a list whose order is their priority: where several overlap, the last one wins.
- A region moves and lives by its age, in region ticks: the server adds `Config.regionSpeed` to it every tick.
  - It moves from its spawn rectangle along its direction (degrees like a yaw) at its speed (voxels per region tick).
    Its noise moves with it (see Noise tiles), so its clouds
    keep their shape while it travels, instead of the region being a window sliding over still clouds.
  - Over its grow time it grows from its centre to full size, and shrinks back over the same time before its lifetime
    ends (0: for ever). Then the server drops it.
  - The client takes a region's age at any of its ticks from the age in the state and the tick the state arrived
    (`CloudRenderer.regionAgeAt`).
- The server keeps them per dimension (`CloudRegions`) and sends them in the `CloudState`; without the mod on the
  server, the client draws one from its config.
- A voxel belongs to a region when its centre is inside. Clouds fade towards its edge over `Config.dropOff` voxels
  (see Generation).
- `client/CloudRegionBuffer` places the regions at the current tick for one level and uploads them to a storage buffer:
  each one's rectangle, the index of its type among the uploaded types (`CloudTypeBuffers`), where the level lies in the
  region's own coordinates, and its noise tiles. At most 255 regions (8-bit index); regions whose lifetime is over are
  left out. Each level uploads them before its passes.
- A region's offset is rounded to whole voxels of the level (`CloudRegionBuffer.snap`), for its rectangle and its
  noise. Moving a region then only moves the same field by whole voxels; sampling the noise anew between the voxels
  would flip its surface voxels as it moves.
- The remainder is drawn as a displacement, so moving regions glide at the frame rate although the voxels are
  remeshed only once per tick:
  - `mesh.comp` writes each face's region (from the region map) into the top byte of the face's second word.
  - Each level remembers the regions its voxels were last combined with, in the map's index order, and the tick.
  - Every frame, `CloudMesh.writeFaceRegions` fills a small buffer, per level and region: how far the region is at
    the frame's tick (with the partial tick) beyond where its field lies in the voxels, in blocks. `mesh.vsh` adds it
    to the face's position. When a remesh moves the field a voxel, the displacement drops by a voxel in the same
    frame, so nothing jumps; the levels' displacements differ, but their sums of field and displacement agree.
  - Where two regions moving differently touch, their faces are displaced differently (small gaps or overlaps).
  - The config screen's preview has no partial tick at hand, so moving regions step 20 times a second there.
- Each column takes its region from the region map and reads the noise at its place in that region's own coordinates
  (see Noise tiles). So a region moves its field along, at any speed and in its own direction.
- The far plane only extends as far as the regions' bounds (`CloudRenderer.regionBounds`).

Each level keeps the rectangle of its voxels inside the regions' bounds at the current tick (at full size).
`CloudLodLevel.update` sets it whenever the voxels change. `combine.comp` covers this rectangle rounded out to whole
8 x 8 workgroups (`uOffset`). Meshing runs only on rows crossing the rectangle and treats everything outside it as empty
(`uRegion`). The rest of the textures is not written. Without regions the rectangle is empty.

### LOD levels

Level L (`new CloudLodLevel(L, size, heightUnits)`) has:

- Voxels `2^L` level-0 voxels wide. Voxel width doubles with each level.
- `size x size` voxel columns. `Config.lodSize` sets the number of chunks per side (4..32, default 8), giving
  256 x 256 columns by default.
- `heightUnits / 2^L` voxel layers. All levels share the height needed by the active cloud types' highest band top,
  rounded up to 32 level-0 voxels, at least 32 and at most 256 (the face encoding's Y limit). Ordinary low clouds
  keep the smaller allocation. Changing that rounded height recreates the levels and mesh, including the noise tiles.
  The height step keeps every level's layer count a multiple of 4, through the supported levels 0 to 3.

`CloudRenderer.levelChunks` chooses enough levels for the coarsest one to cover `Config.renderDistance`, regardless
of LOD size. There are at most four. The last level can have a different size: it extends one chunk beyond the render
distance on each side, because its centre can be one chunk from the camera. It must also contain the finer level and
cannot exceed 32 chunks per side. Another level is added if needed; beyond level 3, render distance is cut short.
With defaults, levels 0 through 2 are 256, 512, and 1280 voxels wide.

Because the last level may differ in size, `CloudMesh` stores per-level bases for chunks and rows.
`mesh_select.comp`, `mesh.comp` and `order.comp` are compiled per size
(`CloudRenderer.meshSelectPrograms`/`meshPrograms`/`orderPrograms`), with one set shared by levels of
the usual LOD size. `Shaders.createComputeProgramWithDefines` passes the size as `#define SIZE`.
A level has at most 1024 columns per side (32 chunks). Layer count, origin,
and voxel size are uniforms: `uLayers`, `uOriginUnits`, and `uVoxelUnits`.

The region does not change level sizes. Clouds end at render distance because meshing fades opacity towards it (see
Meshing). The last level's edge and its snapping lie beyond that distance and are not visible. Changing
`Config.lodSize`, `Config.renderDistance`, or the required rounded field height frees and recreates the levels and
mesh on the next frame. The bottom of every level is `Config.cloudHeight`. The preview's centre, its clipping
planes, the world's far plane, and chunk frustum bounds all use the allocated height.

`CloudLodLevel.follow` moves each level before its update. The centre snaps to the nearest multiple of two of its
own chunks (64 voxels for level 0 at the default size), so the player stays inside level 0. A finer level snaps to
single chunks of the coarser level. It remains inside that level and covers whole coarser voxels. Without a world,
or with `clouds.lodCentreOrigin`, all levels stay centred at the world origin.

Neighbouring levels blend into each other in a band around the camera (`CloudRenderer.setBlendBands`):

- The band is placed by distance from the camera, not by the levels' edges. The transition therefore moves smoothly
  with the camera instead of jumping when a level snaps.
- Distance is the larger of the X and Z distances, so each band is a square ring.
- A level hands over at the distance it always covers: half its width minus one chunk, because its centre can be one
  chunk off the camera. For level 0 at the default size that is 96 voxels.
- The band is `Config.lodBlend` wide, inside that distance (`uBlendOut`, `uBlendIn`;
  `CloudLodLevel.blendOutEnd`/`blendInStart`). The fades are staggered:
  - over the band's first half, the coarser level fades in while the finer one stays fully there;
  - over its second half, the finer level fades out while the coarser one stays fully there.
  So one level is always opaque. A plain cross-fade draws two half see-through surfaces in the middle, which add up to
  only 75 % opacity: a see-through ring.
- Both levels draw the band. The coarser level is drawn first, so the two levels' faces are not in exact
  depth order there.
- The coarsest level never fades out; the render distance fade ends it. The finest level never fades in.

Inside the band, the finer level draws alone. The coarser level's weight is 0 there, which counts as empty and is
checked before any texture read. The coarser voxels entirely inside, rounded inwards to multiples of 8, form its hole
(`CloudLodLevel.hole`). The hole moves with the camera. `combine.comp` skips it: it covers the rectangle minus the hole,
as up to four rectangles. Noise tiles entirely inside the hole are not needed either.

### Moving levels and texture reuse

When a level moves, the world voxels still inside it retain their texture data:

- A world voxel keeps the same texel. Its X and Z texture addresses are its world voxel coordinates modulo the
  level size (`CloudLodLevel.wrapX`/`wrapZ`, `uWrap` in `resolve.comp`, `combine.comp`, and `mesh.comp`). For
  example, when an 8-column window moves from world columns 0–7 to 2–9, columns 2–7 keep their slots. The old slots
  for 0–1 are reused for 8–9.
- The noise is not stored by level position at all (see Noise tiles). A move only generates the tiles that come into
  view, then combines the voxels of the whole level again.
- The same goes for the hole, which moves with the camera.

Only texture addresses wrap. The shaders use voxel positions within the level (0..size-1) to calculate
world positions, boundaries, and faces. The mesher still treats positions outside the level as empty.
`CloudMesh.build` rewrites chunk records each time it builds the mesh.

### Generation

The voxels are made in three steps, per level (`CloudLodLevel.combine`):

1. `generate.comp` and `noise.glsl` write the noise tiles that are missing (see Noise tiles).
2. `resolve.comp` writes the region map (R32UI, 2D, per level).
   - One invocation per column goes through the regions from the last one and takes the first that contains the
     column's centre.
   - The entry holds that region's index (8 bits), a second region for the strips between regions (8 bits, none for
     now) and the region's weight towards its edge (16 bits, see below).
   - Deciding the region once per column keeps the region list out of the per-voxel work.
3. `combine.comp` writes opacity to an R8 3D voxel texture laid out as (x, z, y): 1 where the noise is above 0, a linear
   fade to 0 across `uSoftness` below it, and 0 elsewhere.
   - One invocation per column finds the column's tile once, then walks its layers.
   - Per voxel it adds up the tile's coefficients at the morph time, the bias, and the thinning of the column.
   - The shell is also limited to about `Config.shellThickness` voxels (`shellSoftness`). Large features have a
     shallow noise slope, so softness alone makes their shell very thick, and every layer of it costs faces.
     - The slope comes from the six neighbours, without the thinning. The thickness times the slope replaces
       `uSoftness` where it is smaller, but at least a tenth of it stays.
     - It never makes a shell thicker, so small clouds with steep noise hardly change.
     - Coarser levels use fewer voxels for the same thickness, but at least one.
   - It also marks per cell of 8 x 8 columns which layers have any cloud and which are all opaque
     (`CloudLodLevel.cellBuffer`, a bit per layer each, 2 MB at LOD size 32). The mesher skips by these.

The cloud types come from two storage buffers (`client/CloudTypeBuffers`): the noise layers of all types one after the
other, and the types, each with its range of layers. They are uploaded only when a type changes
(`CloudRenderer.fieldChanged()`).

### Noise tiles

psrdnoise morphs by rotating its gradients, and it is linear in them. So the noise at any time is
`A * cos(t) + B * sin(t)`, with A and B fixed per voxel (`snoise3Coefficients`). All layers of a type share `t`, so
their sums are A and B of the whole type. Storing A and B replaced three snapshots of the noise that were regenerated
all the time and interpolated.

- `client/CloudNoiseTiles` holds the coefficients of one level as RG16F, in tiles of 32 x 32 columns over the whole
  height.
- A tile lies in the coordinates of the regions, not of the world: where its voxels would be if the region had not
  moved. It stays valid while the clouds morph and the region moves, so it is generated once.
- Regions can overlap and move in different directions: each has its own tiles. A tile depends only on the cloud type,
  the position and the seed, so regions of one type share the tiles they have in common.
- All tiles lie in one texture (the pool), 32 per row, in any order. A table in a storage buffer has every region's
  tiles' slots; the region buffer points into it.
- Before each combine, `CloudNoiseTiles.update` goes through the regions' tiles inside the level. Not needed are those
  inside the hole, and those a region of higher priority covers completely.
- Tiles that are not needed any more keep their slot until another one takes it, the longest unused first.
- The pool grows with the need (about a sixteenth more than needed, whole rows), and its tiles are copied over. It
  holds at most 2048 tiles; beyond that the farthest are left out, and it is logged.
- A changed setting, type or region list drops all tiles (`CloudRenderer.fieldChanged()`).

What does not depend on the noise is not in the tiles:

- The layers' offsets and fades and the cutoff depend only on the type and the height: a small table per level (the
  bias, `CloudLodLevel.uploadBias`).
- The thinning towards the region's edge and the render distance depends on the column: `combine.comp`.

### Noise layers

Each noise layer contributes `noise(position / scale + seedOffset, time) * multiplier + offset`, evaluated at the voxel
centre (positions and scales in voxels). Layers have separate height bands above the field bottom at
`Config.cloudHeight`. Moving that height moves every band together.

- Within a band's top and bottom fade distances, the layer's value is lowered linearly by
  `(1 - fade) * (abs(multiplier) + max(offset, 0))`, its range above 0. The noise keeps its full contrast, so the
  surfaces follow it. A zero fade still cuts off the band.
  - Multiplying signed noise by the fade kept its sign, leaving full-height columns.
  - Fading towards the layer's minimum (`offset - abs(multiplier)`) never took a layer with offset 1 below 0. Such
    a layer stayed a solid box with a flat top and bottom, and showed as a flat white disc from below.
  - A negative cutoff or a translucent shell can still leave some cloud at the band boundary.
- Outside its band, a layer adds nothing.
- Below the lowest band and above the highest one there is no cloud (`EMPTY`, far below any cutoff). Otherwise a
  negative cutoff would make the layers' sum of 0 solid there. `CloudType.bottom()`/`top()` give that extent
  (the type's extent); a gap between two bands is inside it, so it sums to 0 there.
- Portions of a band below 0 or above the maximum field height of 256 level-0 voxels are cut off.

Outside all regions there is no cloud. Near the region's edge, the summed noise is lowered by `1.5 * r + 4 * r^4`, with
`r = 1 - weight` (`CloudLodLevel.THINNING`, `END_THINNING`, the same as the render distance's thinning): the region
map's weight falls from 1 to 0 over `uDropOff` inside the edge (`resolve.comp`). Holes grow outwards until only
scattered bits are left; the layers with the most margin above the cutoff reach furthest. The steep term also breaks up
layers with a big offset, which the linear one left solid up to the edge. A zero drop-off makes a hard cut. Mixing
towards the layers' minimum instead ended the clouds well inside the edge and left the big shapes blunt there.

All layers use psrdnoise (`noise.glsl`; Gustavson and McEwan, MIT, kept unchanged), 3D simplex noise. Its gradients
rotate with the morph time in radians, making clouds swirl in place. `snoise3Coefficients` is adapted from it and
returns A and B in one evaluation. A 4D simplex noise with time as its fourth axis was dropped: the noise tiles need the
rotation.

`uSeedOffset` is shared by all layers. It contains three values in 0..289, the noises' period, from
`java.util.Random(Config.seed)`. Java specifies that random sequence. The same seed, morph time, and world position
therefore produce the same clouds, apart from floating-point differences between GPUs.

### Meshing

`mesh.comp` makes a face for each voxel side whose neighbour is not opaque. Outside the level or cloud region counts
as empty. Opaque voxels show through translucent neighbours. Translucent voxels are full cubes, so their opacity
builds up through the shell.

Whether a neighbour is opaque is decided before the fades (distance fade and blend bands, below):

- A faded cloud is drawn as its see-through surface, without the faces inside it.
- Otherwise a faded voxel is translucent, and every voxel in a fade gets all six faces. The faces deep inside the
  cloud then show through the faded surface, darkened by the cloud above them, as grey bands and a grey rim.

Towards render distance the clouds thin out, then fade:

- `combine.comp` subtracts `1.5 * r + 4 * r^4` from the noise, with
  `r = 1 - clamp((renderDistance - d) / distanceFade, 0, 1)` and `d` the horizontal distance from the camera to the
  column centre (`CloudLodLevel.THINNING`, `END_THINNING`). Holes grow outwards until only scattered bits are
  left; the steep term also breaks up layers with a big offset (nimbostratus), which the linear one left solid up to
  a hard circle. A ceiling sinking towards the edge (tried) ended the high parts first, but the reference keeps the
  layers with the most margin, which may be the high ones. Fading the opacity alone turned a solid disc see-through and
  read as a hard circle; mixing towards the minimum, like the region drop-off, ended the clouds well inside the edge and
  left the big blobs hard-edged.
- The thinning depends on the camera, so each level combines again when the camera moves one of its voxels away
  from where it last did, or the distance fade changes. Noise is not regenerated.
- Meshing also fades each voxel's opacity over the band's outer quarter (`CloudLodLevel.DISTANCE_OPACITY_SHARE`), so
  the last bits fade instead of being cut at render distance. `uFadeCentre`, `uFadeEnd`, and `uFadeWidth` express this
  in the level's voxels. `CloudRenderer` remeshes when the camera is at least one level-0 voxel from the last mesh
  position, or when voxels change.

Faces are stored as 8-byte `uvec2` values containing a chunk index, position within the chunk, direction,
opacity byte and region byte (see Cloud region); one byte is unused. Drawing costs work per visible face. Meshing runs
when voxels change or the camera moves enough to change the distance fade, rather than every rendered frame.

Back faces are not meshed (`uCullBackFaces`, about half the faces):

- An axis-aligned face faces the camera exactly when the camera is on its outer side of its plane, whatever the
  view direction. The GPU pays per submitted triangle, also for the ones it culls or that collapse (Measurements), so
  they must not be in the mesh at all.
- Faces whose plane is within a margin of the camera are kept on both sides: a level-0 voxel (the rebuild distance),
  4 blocks for the third-person camera, twice a tick's motion, and the moving regions' displacement margin.
- `CloudRenderer` rebuilds when that camera moves a level-0 voxel along any axis (`meshCullCamera`). The benchmark
  uses its current camera. The config preview orbits without remeshing, so it keeps all faces.

The field is split into 32 x 32 voxel-column chunks (`CHUNK_SIZE`). Face storage has two kinds of lists:

- Opaque faces go into one list per chunk, in any order.
- Translucent faces go into one list per row along X (one row per layer and Z of every level; 14848 rows with default
  settings), in X order for back-to-front drawing.

Each list has a `DrawArraysIndirectCommand`. The draw buffer holds all opaque chunk commands, then all translucent
row commands. The face buffer holds the corresponding contiguous lists in the same order.

The face buffer follows the need (`CloudMesh.checkFaces`), up to a budget (`FACE_BUDGET_BYTES`, 1 GB: 128 million
faces):

- It is one buffer for all levels together.
- The worst case is six faces per voxel: about 190 MB at a field of 32 voxels, 1.5 GB at 256. Real clouds have faces
  only on their surfaces and translucent shells.
- The scan writes what the lists asked for into a stats buffer: all of them, and the opaque lists alone. `CloudMesh`
  looks for it every frame, behind a fence, so it never stalls.
- It starts at 256 MB. Its size is the need plus a quarter, in steps of 32 MB.
  - It grows when a build asks for more than 90 % of it, so usually before faces are missing.
  - It shrinks at most every 10 seconds, to what the most faces in that time need, and only by a quarter or more. So it
    does not go back and forth.
  - A new size takes a new build, which writes all faces again, so nothing is copied. Without one due, it starts one.
- Lists past its end are cut: the scan clamps their counts to what still fits. That goes in command order, so the
  translucent shells go first, the coarsest level's first. After a sudden jump, that lasts a few frames.
- Over the budget, it logs a warning (at most every 10 seconds). While profiling (`/clouds profile`), it logs the face
  count too. Both give the opaque and translucent faces apart. The memory report also has its largest size so far.

Meshing has four passes and no readback of the faces:

`mesh.comp` works in groups of 64 voxels along X (`GROUP`), several per row. Most groups have no faces, being all air
or all inside a cloud.

1. **Select:** `mesh_select.comp` lists the blocks that can have faces, per level, and sizes the count pass's indirect
   dispatch. A block is 64 x 8 columns in one layer: 8 groups.
   - It works on the cells' marks, 32 layers at a time, so it takes almost no time.
   - It leaves out blocks without cloud, and blocks inside a cloud: opaque, with opaque cells on all six sides.
   - It leaves out what is not drawn: outside the region, beyond the render distance, or where another level draws
     alone.
   - Next to voxels that are not drawn, opaque blocks stay: they have faces there.
   - It may list blocks without faces, but never misses one that has some.
2. **Count:** `mesh.comp` with `uCount` runs for the listed blocks and adds vertices to each list's command. Each group
   notes its number of translucent faces (cleared before, for the groups it does not run for), and the groups with any
   faces go into a list, per level.
3. **Scan:** `mesh_scan.comp` gives each list its first vertex and resets the write cursors. It performs an exclusive
   prefix sum in three passes, one invocation per command (like `face_list.comp`): block sums, a scan of the blocks in
   one workgroup, then the first vertices within each block. It then cuts the lists to the face buffer (above). It also
   sizes the write pass's indirect dispatches, one per level, by the number of listed groups.
4. **Write:** `mesh.comp` without `uCount` runs only for the listed groups and writes their faces into the reserved
   ranges.
   - Opaque voxels use one `atomicAdd` on their list's cursor.
   - Translucent faces go in X order within each row, so `order.comp` can binary-search a row's faces by X. A group
     starts after the translucent faces of the groups before it in the row, and a shared-memory prefix sum places its
     voxels.
   - Faces past their list's cut count are dropped.

The groups' face counts and the two lists take 8.5 bytes per group: 58 MB at LOD size 32 and 256 voxels of height,
16 MB at LOD size 16. `experiments/mesh-bench` times the mesher and compares its faces without Minecraft.

### Drawing and translucent order

`mesh.vsh` and `mesh.fsh` use vertex pulling, without vertex attributes. `gl_VertexID` selects a face and its corner:

- Opaque faces: 6 vertices each. `gl_VertexID` includes the command's first vertex.
- Translucent faces (`uListed`): 4 vertices each, in the order of the face list (below). A fixed index buffer makes the
  two triangles, and `gl_VertexID` includes the command's base vertex.

A chunk buffer provides one `ivec4` per `CloudChunk`: origin and voxel size in world coordinates. `CloudMesh` rewrites
it on each mesh build as levels move. Vertex positions are relative to the camera in field coordinates, with Y measured
from the field bottom. Moving the field therefore changes only camera uniforms. The shader subtracts the camera's
integer position from chunk origins using integers, then handles the fractional position using floats. This preserves
precision far from the world origin.

All opaque faces are drawn with depth writes, then all translucent faces back to front with alpha blending and no depth
writes. Back-face culling makes the cloud invisible from inside it.

Frustum culling (`Config.frustumCulling`, on by default) skips what is outside the view, every frame:

- The planes come from the projection times the view matrix (Gribb and Hartmann): left, right, bottom, top and near.
  The far plane is left out: it is moved to cover the clouds anyway, and a shader pack may set it differently.
- Opaque: `CloudMesh.drawVisibleChunks` tests each chunk's box (its columns over the whole field height) on the CPU;
  the chunk positions and the matrices are there anyway. Each stretch of visible chunks, in command order, is one
  `glMultiDrawArraysIndirect` at an offset into the commands: a few dozen to about a hundred draws instead of one.
  The commands' counts are only on the GPU, so the CPU cannot drop a chunk from a single multi-draw.
- Translucent: rows span the whole level, so `order.comp` cuts each row to the voxels that can be in view. A row is
  a straight line of voxels and the frustum is convex, so that is one interval of X. A binary search of the row's
  faces gives the faces at its ends; both of the row's stretches are only trimmed, so the order stays the same.
- Both tests are conservative: a box is only dropped when it is entirely behind one plane.
- Occlusion (`Config.occlusionCulling`, on by default): after the opaque draw, `client/CloudOcclusion` blits the
  scene's depth (terrain and opaque faces) into a texture of the same format and `hiz.comp` reduces it into a depth
  pyramid: level 0 is half the viewport, each texel the farthest depth of the texels below it.
  - `order.comp` then trims each half of a row from its far end (away from the camera's X) by the longest stretch
    whose box, widened like for the frustum, lies behind the pyramid: the level where the box covers at most 2 x 2
    texels, nearest box depth against their farthest depth. A binary search, to within 4 voxels.
  - Only the far ends can go, not a hole in the middle: each half is one contiguous stretch. Whole rows go when both
    halves are hidden. `face_cull.comp` drops the rest, face by face (below).
  - The GPU pays per submitted triangle even when the depth test rejects all its pixels (Measurements), so the faces
    must be dropped from the list. Its own timer: "occlusion depth".
- Both widen the boxes along X and Z by how far moving regions can displace their faces
  (`CloudLodLevel.displacementMargin`: half a voxel plus two ticks of the fastest region's motion; `uMargin`).

`order.comp` arranges translucent faces every frame before drawing, without sorting individual faces:

- Along any axis, a ray from the camera travels in one direction. A voxel can cover only voxels at least as far from
  the camera's voxel on every axis. Indices below the camera rise toward it; indices above fall toward it; the
  camera's own index comes last.
- Drawing by layer rank, then Z rank, then X rank is back to front. Plain alpha blending is therefore exact even
  with different lighting on each face.
- One invocation per row places two stretches of faces at that row's rank: faces before the camera's X position forward,
  then the rest reversed. A binary search of the row's faces for the camera's X gives the split: the faces are in X
  order and hold their X (chunk and X inside it), so no per-voxel offsets are stored. Rows outside the region were not
  meshed and have a count of 0.
- There are two stretches per row (about 910k at LOD size 32 with a tall field), most of them empty.

`face_list.comp` then writes the visible faces one by one into a list, in that order:

- Drawing the stretches themselves took one draw command each, and every command costs about 12 ns on AMD, whatever it
  draws (Measurements). With 200,000 to 260,000 of them, the commands took longer than the faces.
- An exclusive prefix sum over the stretches' face counts gives each its place: block sums, a scan of the blocks in one
  workgroup, then the faces. At most 1024 blocks of 1024 stretches.
- The list holds indices into the face buffer (4 bytes). Copying the faces took 0.3 to 0.8 ms longer to write and was
  not faster to draw.
- The draw is one `glMultiDrawElementsIndirect` with 1024 commands of up to 16384 faces: as many as 16-bit indices
  reach with 4 vertices per face. The commands past the list's end are empty.
- The list has room for 16 million faces (64 MB). If more are visible, the farthest are left out.

With occlusion culling, `face_cull.comp` copies the faces that can be seen into a second list, which is drawn instead:

- A face goes when it covers no pixel's centre, or lies behind the depth pyramid. The others keep their order, so holes
  in the middle of a row do not matter for the blending. With one list they cost no draw commands either.
- With big clouds this drops most faces: after the trimmed rows, only 2 to 30 % reach a pixel (Measurements).
- 4 neighbours of the list are tested together first, by the box around their voxels, if they are in one row.
- The rows are still trimmed first: without it, the test has up to twice as many faces and takes longer than it saves.
- Three passes: test (a bit per face), prefix sum over workgroups of 16384 faces, copy. `face_list.comp` writes the size
  of the indirect dispatch.
- With the translucent faces at half resolution, each face counts a pixel wider: those pixels' centres lie between the
  full-size ones.
- 66 MB for the second list and the bits. Its own timer: "translucent culling".

Half resolution:

- With `Config.halfResolutionTranslucent` (default off), `client/CloudHalfResolution` draws the translucent faces into
  a half-size framebuffer and composites them onto the scene. It is for GPUs that are slow at blending many pixels.
  - It once saved 1.4 of 10.9 ms, with thick shells. With the shell limit and the face list it saves 0.08 ms of 2.42
    at 3840 x 2160 (Measurements).
  - It leaves thin cracks along the edge of opaque cores (see Todo), and softer edges.
  - The scene's depth is blitted into it first (same depth format), so terrain and opaque faces still hide them.
    Without a scene framebuffer of its own, the format is unknown, and they are drawn directly.
  - They blend as usual from transparent black, which leaves premultiplied colour and coverage; a full-screen
    triangle (`composite.vsh`/`composite.fsh`) draws that over the scene with (ONE, ONE_MINUS_SRC_ALPHA) and linear
    filtering. Both are part of the translucent timer, and the benchmark report says whether it was on.

### Updates and morphing

`CloudRenderer.fieldChanged()` drops all noise tiles: the next frame generates the needed ones and remeshes the whole
field. Morphing, moving regions, speed changes and time jumps need no new noise, except for tiles that come into view.

`client/CloudTicker`, registered by `ClientProxy`, calls `CloudRenderer.tick()` once per FML client tick while a
world is loaded and the game is not paused. It counts the client's own ticks, which the regions' ages count by, and
advances the morph time by 0.05 noise-time units per second of game time at speed 1 (0.0025 per tick). The client
follows the server's `CloudTime`:

- Network messages are handled on the client thread; Minecraft 1.7.10 queues packets for the main loop. The client
  uses the server's speeds and eases a time difference by one tenth of the remaining difference each tick.
- It jumps to server time on the first message from a server, after a speed change, or when
  the difference exceeds 100 ticks of morphing.
- With no messages, as when the server lacks the mod, the client advances time using `Config.morphSpeed` and takes
  `Config.regionSpeed`.

`combine.comp` receives the cosine and sine of the morph time (`uRotation`), computed in doubles, so long sessions lose
no precision. The rotation repeats every 2 pi, so the same shape returns about every 2 minutes at default speed.

While a speed is nonzero, the voxels are combined and the whole field is remeshed once per tick (20 times per second,
regardless of frame rate). The opacity change per tick is far below one R8 step.

- `Config.ticksBetweenMeshes` leaves ticks out in between (`CloudRenderer.ticksBetweenMeshes`).
- Moving regions still glide (`mesh.vsh` displacement), so `CloudLodLevel.displacementMargin` covers the skipped
  ticks too. The camera still remeshes when it moves a voxel. The benchmark follows the setting and records it.

Lighting darkens each face by its height within the cloud type, multiplied by Minecraft's cloud colour: within one
type, one height is one colour, whatever cloud lies above it, as in the reference clouds. Different types differ
at the same height.

- `1 - storminess * darkness * (1 - lit)`, with `lit = (height - bottom) / (top - bottom)` clamped to 0..1: the
  face's height above the field bottom from `mesh.vsh` (interpolated over the face) and the type's lowest band bottom
  and highest band top (`CloudType.bottom()`/`top()`). Darkness is 1.1 for red and green,
  0.9 for blue (`STORM_DARKNESS`), so the dark bottoms turn dark blue.
- So every type has a stormy bottom and a white top, even a thin one: stratus' bottoms, a few voxels up and down
  within its 32, show its streaks. Fitted to the reference: cumulonimbus bottoms about 0.35, nimbostratus bottoms
  0.44, stratus 0.6, nimbostratus' high margin 0.75, tops white.
- Every direction is shaded alike: the reference clouds' voxels look the same from all sides. A per-direction share
  (sides lighter) was tried and dropped.
- Storminess and the extent are those of the face's region: they lie next to its displacement in the buffer
  `CloudLodLevel.writeFaceRegions` fills every frame, so storminess edits only redraw.
- Tried and dropped: the cloud above the face (low cloud with nothing above, such as cumulonimbus' fringe, stayed
  white, and bottoms flattened once the depth saturated); the depth below the type's top in fixed 256-voxel units
  (a thin type was nearly white at its bottom); one ramp over a fixed 160 voxels for all types (a thin type never
  got a white top, and different types matched at the same height, unlike the reference).
- Coarse levels step by their voxel size in height, so bottoms band by level; an earlier height darkness was dropped
  for that, so watch for it.

The summed opacity above each voxel (the depth) was removed once the lighting went by height alone. It cost an R8
texture (1 byte per voxel) and the faces' depth byte. If it comes back:

- Sum each column once in `combine.comp`, from the top down, into its own texture.
  - Summing it in the mesher, for every voxel with faces, cost about 1.3 ms per remesh (LOD size 16).
  - As a second channel of the voxel texture (RG8), it doubled the mesher's count pass (1.7 to 3.7 ms): the
    neighbour tests read texels twice as big.
- Give all six faces of a voxel the sum above it plus the voxel itself. Counting half the voxel for the sides made
  them lighter than the bottoms.
- Use a fixed physical scale (256 level-0 voxels), so every level gives about the same depth and resizing the field
  does not change brightness.

`lod-levels.svg` in the repository root is a drawing of the clipmap levels (drawn for 16 chunks per level; the default
is now 8).

## Design decisions

Why things are the way they are, and what was tried and dropped, so it is not tried again.

- **Transparency:** Translucent faces draw exactly back to front with plain alpha blending. Each face can keep its
  height-based lighting. Earlier approaches were dropped:
  - WBOIT: dark faces bleed through, or faint near faces take over, regardless of weight.
  - One light for the entire shell: the core shows through as patches.
  - Accumulating the opaque faces too.
  - Ray traversal of the voxel grid (branch `test`): exact, but costs per pixel and cell. It measured 1.42 ms at 4K on a
    fast GPU and becomes difficult with LOD levels, and older GPUs must be supported.
- **Stored faces:** Each face uses 8 bytes. Faces are rebuilt when voxels or the distance fade change, rather than
  generated on every rendered frame.
- **Vertex pulling:** Pre-built triangles would save about 0.26 ms of the translucent draw at twelve times the
  memory cost.
- **6 vertices per opaque face:** only the translucent faces use 4 vertices and an index buffer. Their list is cut into
  equal commands, so a small fixed index buffer covers them. For the opaque lists it would have to cover the longest
  one, a chunk full of faces: about 38 MB at 256 layers. The opaque draw got faster with it (0.82 to 0.60 ms on top of
  9c17295), so it is an option if that matters.
  - `mesh.vsh`: face `gl_VertexID / 4` (the index plus the base vertex), corner `% 4` of 4 corners. The mirrored
    ranges still count faces and stay unchanged.
- **Opacity:** Rounding to 8–16 levels does not help. It would only help if faces could be merged, and merged faces
  break exact back-to-front order.
- **Noise tiles:** They replaced three R16F snapshots per level, regenerated in turn and interpolated (6 bytes per voxel
  instead of 4, only piecewise exact, and new noise all the time).
  - 8 bits per coefficient would save 2 more bytes, but the errors are about 65 times larger (0.33 % of the voxels flip
    between solid and shell, instead of 0.003 %).
  - Coefficients stored by world position would collide where two regions with different motion overlap.
- A per-layer shift and a minimum shell opacity were removed on purpose (also on `old_main`).
- **Texture layout:** Each level's textures fit that level exactly. The regular clipmap needs no brick atlas,
  allocator, chunk-to-brick table, or border cells.
- **Meshing granularity:** Meshing runs across all levels per tick while morphing (about 0.5 ms). Each voxel changes
  every tick, and faces on chunk borders depend on neighbouring chunks, so per-chunk meshing is not used yet.
- **Regions:** Cloud regions merge during generation (see "Cloud regions" in `Todo.md`). Meshing and drawing
  see one continuous grid per level. Looping over regions for every voxel was rejected. Assigning strictly one cloud
  type per voxel was also rejected because it creates a gap or wall where regions meet.

## Measurements

GPU times from `/clouds profile` on the user's machine, with three LOD levels of 256 x 256 columns
(1024 x 1024 voxels), from before the noise tiles:

| pass | ms |
|---|---|
| generate snapshots (spread over 40 ticks) | ~0.01–0.15 per tick |
| interpolate snapshots (3 levels) | ~0.07 per tick |
| mesh count / scan / write | 0.12 / 0.045 / 0.30 per tick |
| translucent faces | ~0.51 per frame |
| opaque faces | ~0.27 per frame |

- `mesh_scan.comp` once used one invocation for all commands. That took 3.5 ms of 3.9 ms total meshing time. A
  prefix sum in one 1024-invocation workgroup took about 0.046 ms, but about 1.9 ms with the tall field's ~460k
  commands: each invocation walked a block of about 450 commands, with uncoalesced reads on one compute unit.
- `GL_TIME_ELAPSED` queries do not wait for small compute dispatches, so work appeared in the next timer.
  `GpuTimer.end()` issues a full memory barrier while profiling.
- The translucent draw is limited by vertices rather than filled pixels. Full and half window sizes take about the
  same time. Before LOD, with one level, it still took about 0.87 of 1.13 ms when `mesh.vsh` read nothing and
  collapsed every triangle. Mostly empty indirect commands account for about 0.23 ms, measured with softness 0.
  Fewer faces and commands help: LOD and frustum culling are done, and `face_list.comp` puts all visible faces into a
  few commands.
- Tall field, measured 2026-12-23: levels 1024 x 1024 x 256, 1024 x 1024 x 128 and 960 x 960 x 64, about 46
  million faces (43 million translucent).
  - Row offsets replaced by the binary search in `order.comp`: translucent order 0.56 to 0.30 ms per frame, mesh
    write 4.4 to 4.0 ms, GPU memory 5844 to 4083 MB. Reading the offsets cost more than searching the faces.
  - Translucent faces take about 11 ms per frame. With the 128 MB budget, 16.7 million drawn faces took 8 ms, so
    2.6 times the faces cost only 1.35 times the time.
  - The first build after recreating the levels once asked for 186 million faces, four times the steady state.
  - Before `compact.comp`, with about 910k translucent commands: softness 0 (no translucent faces) still took
    5.4 ms in the translucent draw, against 8.5 to 9.8 ms with 15 million translucent faces. The empty commands
    were most of the draw. With `compact.comp`, softness 0: translucent draw 5.4 to 0.44 ms, order 0.04 to 0.08 ms,
    everything drawn per frame 6.1 to 1.2 ms. With softness and 15.5 million translucent faces: translucent draw 8.5
    to 9.8 ms down to 6.5 ms, order 0.19 to 0.22 ms. With faces to draw, the empty commands partly overlapped with
    the vertex work, so the gain is smaller than their 5.4 ms alone.
  - Skipping the prefix sum in rows without translucent faces: mesh write 3.9 to 3.4 ms with softness, 3.6 to 2.3 ms
    at softness 0 (nearly every row skips). The rest of the write pass is the voxel and neighbour reads it shares
    with the count pass (1.5 ms) and the face writes.
- `/clouds benchmark`, 2026-12-23 (RX 9070 XT, Mesa 26.3). Two runs of the same commit differed by 0.1 to 0.2 %.
  - At 1173467 (64 million face budget): 84.7 million faces asked for (78.2 million translucent), 17.6 million over
    the budget, so the scene was cut. 10.0 ms per frame (translucent faces 8.7, opaque 0.8, order 0.5) and 14.8 ms
    per tick (mesh write 7.3, count 3.4, scan 1.2, interpolate 0.9).
  - At b5c5c39 (1 GB budget, nothing cut): 12.40 ms per frame (translucent faces 10.92, order 0.66) and 16.45 ms per
    tick (mesh write 9.03, count 3.40, scan 1.16).
  - The same without skipping the prefix sum in rows without translucent faces: mesh write 9.27 ms (+0.25). Also
    without `compact.comp`: translucent faces 11.59 ms (+0.68), order 0.63 ms (-0.04).
  - Both gain less here than in lighter scenes (above): with 78 million translucent faces, empty commands and rows
    without translucent faces are a small part of the work.
  - At b26fd9e (`mesh_scan.comp` in three passes): mesh scan 1.16 to 0.022 ms, 15.44 ms per tick. The same faces as
    before, so the stats still add up.
  - 4 vertices per face on top of 9c17295 (not kept, see Design decisions): opaque faces 0.82 to 0.60 ms, translucent
    faces only 10.94 to 10.86 ms, 45 MB more memory. Unlike the small scenes above, the translucent draw is limited
    by its pixels here: dozens of translucent shells behind each other over most of the image.
  - The half-resolution translucent pass on top of f4af329 (a quarter of the pixels, including the depth copy and
    the composite): translucent faces 10.94 to 9.57 ms. So neither the vertices nor the pixels are most of it: the
    cost goes with the number of triangles (156 million per frame, back-facing ones included), as the
    collapsed-triangle test above already hinted.
  - Collapsing the back faces in `mesh.vsh` (all corners to one point) on top of 283180b: translucent faces 9.57 to
    9.55 ms, opaque unchanged. The GPU pays per submitted triangle, drawn, culled or collapsed; only faces that are
    never submitted save time.
  - Back faces left out of the mesh, on top of 283180b (half resolution on): 84.7 to 41.8 million faces, translucent
    faces 9.57 to 6.68 ms, opaque 0.83 to 0.56 ms, order 0.67 to 0.54 ms, 11.06 to 7.77 ms per frame (60 frames per
    second again). Mesh write only 9.07 to 8.82 ms: its cost is the voxel and neighbour reads, not the face writes.
  - `ticksBetweenMeshes` 1 against 0, on top of aa50815: 15.1 to 8.3 ms per tick (100 mesh runs instead of 201),
    but every section, the draws included, took about 9 % longer (likely the GPU clocking down with less load), so
    the GPU time per second only fell from 766 to 671 ms. For comparable runs, fix the GPU clock while measuring
    (amdgpu: `power_dpm_force_performance_level` set to `high`).
  - Occlusion culling on against off, the same build on top of 46358e9: translucent faces 7.63 to 6.62 ms, for
    0.04 ms of depth copy and pyramid; the order pass stays at 0.52 ms. Most of the benchmark's translucent faces lie
    in the shell in front of the opaque core, and translucent layers do not occlude. Meshing varied by 20 % between
    the two runs without being touched: fix the GPU clock for such comparisons.
  - Occlusion culling on against off from all 21 cameras, GPU clock fixed, on top of 46358e9:
    - The average of the 20 player cameras: 6.92 to 4.35 ms per frame. The reference: 10.54 to 8.51 ms.
    - Under and inside the clouds it saves most: `under-up-10` 12.57 to 4.96 ms, `inside-up-30` 11.48 to 1.35 ms.
    - At the edge about a fifth: `edge-up-20` 11.95 to 9.37 ms. From outside at most 8 %.
    - The slowest camera is `under-up-35`: 15.36 to 10.11 ms.
    - The screenshots are identical, pixel for pixel. Before the pyramid's texels were looked up by halving the pixel
      (`hiZTexel` in `order.comp`), silhouettes lost their soft edge in places: the levels' sizes round down.
    - Under the clouds the mesh takes about 14 ms per tick with `ticksBetweenMeshes` 1, so about 28 ms per mesh run:
      longer than a frame at 60 frames per second.
  - Noise tiles instead of snapshots, 5eca64f against 00f33e4, all 21 cameras, GPU clock fixed: noise memory 2642 to
    1728 MB, all cloud memory 4169 to 3244 MB. The average of the 20 player cameras: 17.2 to 15.9 ms per mesh run
    (under the clouds 2 to 2.6 ms less), 4.35 to 4.39 ms per frame (unchanged within the noise).
  - Shell limit of 3 voxels, 6abe542 against 5eca64f, all 21 cameras, GPU clock fixed:
    - The average of the 20 player cameras: 4.39 to 2.72 ms per frame. The reference: 8.52 to 4.56 ms.
    - The slowest camera, `under-up-35`: 10.19 to 5.66 ms. `edge-up-20`: 9.36 to 5.08 ms.
    - Faces under the clouds: 82.2 to 36.2 million (29.8 million translucent), 276 MB of the 1 GB face buffer.
    - Mesh runs hardly gain: 15.9 to 15.4 ms on average. Combine takes about 0.4 ms more, count up to 1 ms less (up to
      3 ms at the two steepest cameras), write 0.2 to 0.3 ms less: its cost is the voxel and neighbour reads.
    - From under the clouds the image is the same (at most 3 of 255). From the side, edges are crisper, and gaps
      between clouds open where only shell was.
  - Facing the camera tested before the neighbour is read, 1d341f0 against 6abe542, all 21 cameras, GPU clock fixed:
    the average of the 20 player cameras 15.4 to 13.8 ms per mesh run (count 4.13 to 3.46, write 8.90 to 7.90 ms).
    The same faces and identical screenshots.
  - The write pass without its prefix sum (faces placed with an atomic, out of order), on top of 1d341f0, camera
    `centre`: 11.49 to 7.59 ms.
  - The prefix sum replaced by bit counts (three barriers per row instead of 20), on top of 1d341f0, not kept. The
    average of the 20 player cameras: write unchanged (7.90 to 7.86 ms), so the number of barriers is not the cost.
    Count 3.46 to 4.06 ms, up to half slower (`outside-2000`), though its code did not change: both passes are one
    program, and the write code affects how the count pass is compiled. Identical screenshots.
  - Where the write pass's time goes, `experiments/mesh-bench` at 1d341f0 (camera `centre`, 11.7 ms), adding one part
    at a time: starting the invocations 1.5 ms, fades 0, reading the voxel 2.2, its neighbours 1.3, list lookups and
    counters 1.5, writing the faces 1.3, one barrier per row 1.6, the row's prefix sum 2.2.
  - Groups of 64 voxels, and the write pass only for groups with faces, on top of 1d341f0, `experiments/mesh-bench`:
    - `centre` (30 % of the groups have faces): write 11.7 to 4.4 ms, count 5.7 to 5.9 ms. At LOD size 16: write 2.65
      to 1.29 ms, count 1.31 to 1.50 ms.
    - `edge` (15 %): write 9.8 to 2.3 ms, count 3.3 to 5.0 ms. `outside-12000` (almost none): write 2.0 to 0.01 ms,
      count 1.6 to 3.0 ms. Starting many small groups costs more than whole rows where the sky is empty.
    - Counting in whole rows instead (with the same list) was faster in the emptier scenes, but slower at `centre`
      (count 7.2 ms).
    - The same faces in the same order (opaque ones as a set).
  - Groups of 64 voxels, f832c28 against 1d341f0, all 21 cameras, GPU clock fixed:
    - The average of the 20 player cameras: 13.8 to 9.3 ms per mesh run (write 7.90 to 2.16, count 3.46 to 4.68 ms).
    - `centre`: 21.4 to 14.6 ms. `edge`: 15.9 to 9.9 ms. The slowest is `centre-up-60` with 16.0 ms.
    - The same faces and identical screenshots.
  - The count pass only for the blocks that `mesh_select.comp` lists, on top of f832c28, `experiments/mesh-bench`:
    - `centre` (41 % of the blocks listed): count 5.9 to 3.9 ms. At LOD size 16 (47 %): 1.50 to 1.14 ms.
    - `edge` (20 %): count 5.0 to 1.9 ms. `outside-12000` (almost none): 3.0 to 0.01 ms.
    - Selecting takes at most 0.04 ms, and marking the cells in `combine.comp` nothing measurable.
    - The same faces in the same order (opaque ones as a set).
  - The count pass only for the listed blocks, 71300b2 against f832c28, all 21 cameras, GPU clock fixed: the average of
    the 20 player cameras 9.3 to 6.9 ms per mesh run (count 4.68 to 2.08 ms). The same faces and identical screenshots.
  - What limits the translucent draw at 71300b2, `experiments/mesh-bench`, camera `under-up-35` (4.05 ms) and
    `outside-2000` (3.37 ms):
    - Not the pixels: drawn at 8 x 8 pixels, 3.11 and 3.17 ms. Shading and blending do not show at all.
    - Not the faces: the same commands with one triangle each, 3.04 and 3.16 ms.
    - The commands: the same faces cut into 100,000 to 800,000 commands take 12.2 ns per command, a straight line.
      Below about 100,000, the faces take longer than the commands.
  - All visible translucent faces in one list (`face_list.comp`), on top of 71300b2, `experiments/mesh-bench`, order and
    translucent draw together:
    - `under-up-35`: 4.41 to 2.77 ms. `outside-2000`: 3.55 to 1.63 ms. `edge-up-20`: 3.49 to 1.93 ms. `centre`: 3.28 to
      1.78 ms. `under-up-35` at LOD size 16: 1.64 to 1.02 ms.
    - Of the draw at `under-up-35`, few commands save 1.1 ms and 4 instead of 6 vertices per face 0.7 ms more.
    - Identical images.
  - The same in `/clouds benchmark`, 358cde7 against 71300b2, all 21 cameras, GPU clock fixed: the average of the 20
    player cameras 2.83 to 1.89 ms per frame (translucent faces 1.90 to 0.93, order and list 0.29 to 0.33 ms). The
    slowest, `under-up-35`: 5.73 to 3.77 ms. 40 MB more memory. Identical screenshots.
  - Translucent faces at half against full resolution, at 358cde7, `experiments/mesh-bench`, six views (LOD sizes 32 and
    16): full resolution takes 0.02 to 0.57 ms longer at 1920 x 1080, and -0.07 to +0.14 ms at 3840 x 2160.
  - The same in `/clouds benchmark` at 358cde7, 3840 x 2160, all 21 cameras, GPU clock fixed: the average of the 20
    player cameras 2.35 ms per frame at half and 2.42 ms at full resolution. Full resolution costs at most 0.32 ms more
    (`north-edge`), and nothing under the clouds. It has no cracks along the opaque cores.
  - Benchmarks up to 358cde7 drew 1920 x 1080. Compare with them by `width=1920 height=1080`.
  - What the listed translucent faces do, on top of 9c626c0, `experiments/mesh-bench`, `cumulonimbus`, 3840 x 2160, LOD
    size 32:
    - Few reach any pixel: 3.8 % of 6.2 million at `under-up-35`, 6.0 % at `edge-up-20`, 30 % at `outside-2000`, 2.4 %
      at `centre`. Nearly all others are behind opaque faces.
    - Leaving out nearly transparent faces gains nothing: only 3 % have an opacity under 8 of 255.
  - Culling each face (`face_cull.comp`), the same setup, the whole cloud draw:
    - `under-up-35`: 4.37 to 2.31 ms. `edge-up-20`: 3.36 to 2.08 ms. `outside-2000`: 3.12 to 2.44 ms. `centre`: 3.14 to
      2.02 ms. `under-up-35` at LOD size 16: 1.89 to 1.06 ms.
    - `cumulus_cauliflower` at `edge`: 0.83 to 0.66 ms. Far from the clouds, with few faces, up to 0.16 ms longer.
    - The test takes 0.4 to 0.7 ms. Testing 4 neighbours first saves up to 0.3 ms of it.
    - The images differ no more than two runs without it.
  - Cloud types at 9c626c0, `/clouds benchmark`, 3840 x 2160, all 21 cameras: `cumulus_cauliflower` against
    `cumulonimbus`, the average of the 20 player cameras 0.64 against 2.42 ms per frame, 1.2 against 6.8 ms per mesh
    run. `cumulonimbus` is the heaviest of the upstream types.

## Code conventions

- Use GLSL 330 for vertex and fragment shaders. Compute shaders and `mesh.vsh` use GLSL 430. Link shared shader
  code as a separate shader object, with a prototype in the main file (for example `noise.glsl`; see
  `Shaders.createComputeProgram`).
- Use Javadoc `/** */` comments with `{@link}` and `{@code}`. Comments explain why the code works this way.
