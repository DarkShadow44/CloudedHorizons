package com.cloudedhorizons.client;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.imageio.ImageIO;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.util.ChatComponentText;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;

import com.cloudedhorizons.CloudRegion;
import com.cloudedhorizons.CloudState;
import com.cloudedhorizons.CloudType;
import com.cloudedhorizons.CloudTypes;
import com.cloudedhorizons.CloudedHorizons;
import com.cloudedhorizons.Config;

/**
 * {@code /clouds benchmark}: a reproducible measurement of the renderer. It draws one large standing region of the
 * saved type {@value #DEFAULT_TYPE_ID} (its JSON goes into the report) with fixed settings, offscreen at a fixed
 * size, from the fixed cameras of {@link #createPositions}, one after the other: first the reference, a worst case
 * for the translucent faces that no player sees, then places where a player would be. The world's clouds are not
 * drawn meanwhile. The clouds morph, so meshing runs as in play.
 * <p>
 * Every position restarts the morph time, so every run sees the same clouds. It warms up, measures with the
 * {@link GpuTimer}s and saves a screenshot into {@code cloudbenchmarks/<run>} in the game directory, numbered by run.
 * After the last position, the results are saved there too and the settings restored. The settings are only changed in
 * memory, never saved.
 * <p>
 * The command can change the {@link Setting}s and the type for one run, to compare; the report lists what it changed.
 */
final class CloudBenchmark {

    private enum Phase {
        /** Restarts the morph time on its first tick. */
        WARMUP,
        MEASURE,
        /** Measured: the next frame collects the results, takes the screenshot and goes on to the next position. */
        FINISH
    }

    /** A camera: its position in world blocks and its direction in degrees, like an entity's rotation. */
    private static final class Position {

        final String name;
        final double x;
        final double y;
        final double z;
        final float yaw;
        final float pitch;

        Position(String name, double x, double y, double z, float yaw, float pitch) {
            this.name = name;
            this.x = x;
            this.y = y;
            this.z = z;
            this.yaw = yaw;
            this.pitch = pitch;
        }
    }

    /**
     * The numbers a run is measured with, by default always the same. {@code /clouds benchmark name=value} changes one
     * for that run. In units (level-0 voxels) where the config uses them.
     */
    private enum Setting {

        LOD_SIZE("lod", 32, Config.MIN_LOD_SIZE, Config.MAX_LOD_SIZE, true),
        RENDER_DISTANCE("distance", 1680, Config.MIN_RENDER_DISTANCE, Config.MAX_RENDER_DISTANCE, true),
        LOD_BLEND("blend", 16, Config.MIN_LOD_BLEND, Config.MAX_LOD_BLEND, false),
        DISTANCE_FADE("fade", 200, Config.MIN_DISTANCE_FADE, Config.MAX_DISTANCE_FADE, false),
        SOFTNESS("softness", 0.1D, 0, 1, false),
        DROP_OFF("dropoff", 32, Config.MIN_DROP_OFF, Config.MAX_DROP_OFF, false),
        SEED("seed", 0, Integer.MIN_VALUE, Integer.MAX_VALUE, true),
        MORPH_SPEED("morph", 1, 0, 100, false),
        /** 1 is on, 0 off. */
        FRUSTUM_CULLING("frustum", 1, 0, 1, true),
        /** The region: a square of this many units, centred on the world origin. */
        REGION_SIZE("region", 6720, Config.MIN_REGION_SIZE, Config.MAX_REGION_SIZE, true),
        /** Size of the offscreen image in pixels, and its vertical field of view in degrees. */
        WIDTH("width", 1920, 16, 7680, true),
        HEIGHT("height", 1080, 16, 4320, true),
        FOV("fov", 70, 1, 170, false),
        /** Ticks per position. The reference has its own defaults, but a given value counts for it too. */
        WARMUP_TICKS("warmup", 40, 1, 10000, true),
        MEASURE_TICKS("measure", 80, 1, 10000, true);

        final String key;
        final double defaultValue;
        final double min;
        final double max;
        final boolean whole;
        double value;
        /** Whether the command of this run gave the value. */
        boolean given;

        Setting(String key, double defaultValue, double min, double max, boolean whole) {
            this.key = key;
            this.defaultValue = defaultValue;
            this.min = min;
            this.max = max;
            this.whole = whole;
            this.value = defaultValue;
        }

        void reset() {
            value = defaultValue;
            given = false;
        }

        /** Sets the value from the command. Returns an error message, or null. */
        String set(String text) {
            double number;
            try {
                number = Double.parseDouble(text);
            } catch (NumberFormatException e) {
                return key + " needs a number, not " + text;
            }
            // Written so that NaN fails too.
            boolean inRange = number >= min && number <= max;
            if (!inRange || (whole && number != Math.rint(number))) {
                return key + " must be a " + (whole ? "whole " : "") + "number from " + format(min) + " to "
                        + format(max);
            }
            value = number;
            given = true;
            return null;
        }

        int asInt() {
            return (int) value;
        }

        private String format(double number) {
            return whole ? String.valueOf((long) number) : String.valueOf(number);
        }

        /** The value as text, for the report. */
        @Override
        public String toString() {
            return format(value);
        }
    }

    /** The reference keeps the longer times of the runs from before the other positions, to compare with them. */
    private static final int REFERENCE_WARMUP_TICKS = 80;
    private static final int REFERENCE_MEASURE_TICKS = 200;

    /** The cloud type's id, by default and in this run ({@code type=id}). */
    private static final String TYPE_KEY = "type";
    private static final String DEFAULT_TYPE_ID = "cumulonimbus";
    private static String typeId = DEFAULT_TYPE_ID;

    /** The world Y of the field bottom, whatever {@code Config.cloudHeight} is: its default. */
    private static final double CLOUD_BOTTOM_Y = 160.0D;
    private static final float EAST = -90.0F;
    private static final float SOUTH = 0.0F;
    private static final float NORTH = 180.0F;
    private static final float SOUTH_EAST = -45.0F;

    private static final String REFERENCE_NAME = "reference";

    /**
     * The cameras around the region of this run's size: the reference, then 20 places a player would be, at world Y
     * 100 to 250. Negative pitches look up.
     */
    private static List<Position> createPositions() {
        // The region's edges in blocks: at -edge and edge along X and Z.
        double edge = Setting.REGION_SIZE.value / 2.0D * CloudLodLevel.VOXEL_SIZE;
        // 16 voxels outside the region's west edge, 128 voxels above the field bottom (halfway up the default type),
        // looking straight into the cloud.
        Position reference = new Position(
                REFERENCE_NAME,
                -edge - 16.0D * CloudLodLevel.VOXEL_SIZE,
                CLOUD_BOTTOM_Y + 128.0D * CloudLodLevel.VOXEL_SIZE,
                0.0D,
                EAST,
                0.0F);
        return Arrays.asList(
                reference,
                // Outside the west edge, by the number of blocks in the name.
                new Position("outside-2000", -edge - 2000.0D, 100.0D, 0.0D, EAST, 0.0F),
                new Position("outside-6000", -edge - 6000.0D, 100.0D, 0.0D, EAST, 0.0F),
                new Position("outside-12000", -edge - 12000.0D, 100.0D, 0.0D, EAST, 0.0F),
                new Position("outside-2000-high", -edge - 2000.0D, 250.0D, 0.0D, EAST, 0.0F),
                new Position("outside-6000-high", -edge - 6000.0D, 250.0D, 0.0D, EAST, 0.0F),
                new Position("outside-4000-up-10", -edge - 4000.0D, 100.0D, 0.0D, EAST, -10.0F),
                new Position("outside-4000-up-25", -edge - 4000.0D, 100.0D, 0.0D, EAST, -25.0F),
                // Just outside and just inside the west edge.
                new Position("edge", -edge - 200.0D, 150.0D, 0.0D, EAST, 0.0F),
                new Position("edge-up-20", -edge - 200.0D, 150.0D, 0.0D, EAST, -20.0F),
                new Position("under-edge-up-15", -edge + 200.0D, 100.0D, 0.0D, EAST, -15.0F),
                // Under the clouds.
                new Position("under-up-10", -edge + 5000.0D, 100.0D, 0.0D, EAST, -10.0F),
                new Position("under-up-35", -edge + 5000.0D, 100.0D, 0.0D, EAST, -35.0F),
                new Position("centre", 0.0D, 100.0D, 0.0D, EAST, 0.0F),
                new Position("centre-up-60", 0.0D, 100.0D, 0.0D, EAST, -60.0F),
                new Position("centre-up-90", 0.0D, 100.0D, 0.0D, EAST, -90.0F),
                // Inside the lowest voxels of the clouds.
                new Position("inside", 0.0D, 230.0D, 0.0D, EAST, 0.0F),
                new Position("inside-up-30", 0.0D, 230.0D, 0.0D, EAST, -30.0F),
                // Other directions: the translucent rows run along X.
                new Position("north-west-corner", -edge - 3120.0D, 150.0D, -edge - 3120.0D, SOUTH_EAST, -10.0F),
                new Position("north-edge", 0.0D, 120.0D, -edge - 3000.0D, SOUTH, -10.0F),
                new Position("south-edge", 0.0D, 200.0D, edge + 3000.0D, NORTH, 0.0F));
    }

    /** The current phase; null while no benchmark runs. */
    private static Phase phase;
    private static int phaseTicks;
    private static CloudState state;
    private static CloudType type;
    /** All positions for this run's region, the measured ones of them, and the index of the current one. */
    private static List<Position> allPositions;
    private static List<Position> positions;
    private static int positionIndex;
    /** This run's directory, and the results so far: a block of lines per position and its line in the summary. */
    private static File runDir;
    private static List<String> results;
    private static List<String> summary;
    /** The settings before the run, restored after it. */
    private static Map<String, Object> saved;
    private static boolean savedProfiling;
    /** The offscreen framebuffer and its colour and depth renderbuffers. */
    private static int framebuffer;
    private static int colourBuffer;
    private static int depthBuffer;
    private static long startMs;

    private CloudBenchmark() {}

    /** Whether a benchmark runs: then its clouds replace the world's. */
    static boolean active() {
        return phase != null;
    }

    /** The current camera's position in blocks, Y above the field bottom. */
    static double cameraX() {
        return positions.get(positionIndex).x;
    }

    static double cameraFieldY() {
        return positions.get(positionIndex).y - CLOUD_BOTTOM_Y;
    }

    static double cameraZ() {
        return positions.get(positionIndex).z;
    }

    /** The names of all positions, for the command. */
    static String[] positionNames() {
        List<Position> all = createPositions();
        String[] names = new String[all.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = all.get(i).name;
        }
        return names;
    }

    /** What the command accepts after {@code benchmark}, for its completion: positions, settings and types. */
    static String[] completions() {
        List<String> words = new ArrayList<>(Arrays.asList(positionNames()));
        for (Setting setting : Setting.values()) {
            words.add(setting.key + "=");
        }
        for (String id : CloudTypes.ids()) {
            words.add(TYPE_KEY + "=" + id);
        }
        return words.toArray(new String[0]);
    }

    /** The settings the command changed for this run, as it takes them ({@code lod=16}); empty without any. */
    static String changes() {
        List<String> changes = new ArrayList<>();
        for (Setting setting : Setting.values()) {
            if (setting.given) {
                changes.add(setting.key + "=" + setting);
            }
        }
        if (!typeId.equals(DEFAULT_TYPE_ID)) {
            changes.add(TYPE_KEY + "=" + typeId);
        }
        return String.join(" ", changes);
    }

    /** How long the run takes at least, at 20 ticks per second. */
    static int seconds() {
        int ticks = 0;
        for (Position position : positions) {
            ticks += warmupTicks(position) + measureTicks(position);
        }
        return ticks / 20;
    }

    static double morphSpeed() {
        return Setting.MORPH_SPEED.value;
    }

    /** The clouds of the benchmark: one standing region of the benchmark's type. */
    static CloudState state() {
        return state;
    }

    /**
     * Starts a run. The arguments, in any order: {@code name=value} changes a setting for this run, anything else is
     * the name of the only position to measure (all without one). Returns an error message, or null if it started.
     */
    static String start(List<String> arguments) {
        if (phase != null) {
            return "A cloud benchmark is already running";
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (!Config.enabled || mc.theWorld == null || !mc.theWorld.provider.isSurfaceWorld()
                || !mc.gameSettings.shouldRenderClouds()) {
            return "The clouds must be drawn for the benchmark: enable them and stand in a surface world";
        }
        for (Setting setting : Setting.values()) {
            setting.reset();
        }
        typeId = DEFAULT_TYPE_ID;
        String positionName = null;
        for (String argument : arguments) {
            int equals = argument.indexOf('=');
            if (equals >= 0) {
                String error = change(argument.substring(0, equals), argument.substring(equals + 1));
                if (error != null) {
                    return error;
                }
            } else if (positionName == null) {
                positionName = argument;
            } else {
                return "Only one benchmark position at a time: " + positionName + " or " + argument;
            }
        }
        allPositions = createPositions();
        List<Position> selected = new ArrayList<>();
        for (Position position : allPositions) {
            if (positionName == null || position.name.equalsIgnoreCase(positionName)) {
                selected.add(position);
            }
        }
        if (selected.isEmpty()) {
            return "No benchmark position " + positionName + ". Positions: " + String.join(", ", positionNames());
        }
        type = CloudTypes.get(typeId);
        if (type == null) {
            return "The benchmark needs the cloud type " + typeId;
        }
        Map<String, CloudType> types = new LinkedHashMap<>();
        types.put(typeId, type);
        int regionSize = Setting.REGION_SIZE.asInt();
        CloudRegion region = CloudRegion.centred(typeId, regionSize, regionSize);
        state = new CloudState(
                Collections.singletonList(region),
                types,
                Setting.SEED.asInt(),
                Setting.SOFTNESS.value,
                Setting.DROP_OFF.value);
        positions = selected;
        positionIndex = 0;
        runDir = nextRunDir();
        results = new ArrayList<>();
        summary = new ArrayList<>();
        saveSettings();
        savedProfiling = GpuTimer.enabled;
        GpuTimer.enabled = true;
        createFramebuffer();
        phase = Phase.WARMUP;
        phaseTicks = 0;
        startMs = System.currentTimeMillis();
        Path level = varyingClockLevel();
        if (level != null) {
            say("Warning: the GPU clock is not fixed (auto), results can vary by 10 to 20 %. To fix it:");
            say("echo high | sudo tee " + level);
            say("Afterwards, the same with auto instead of high");
        }
        return null;
    }

    /** Changes a setting or the type for this run. Returns an error message, or null. */
    private static String change(String key, String value) {
        if (TYPE_KEY.equalsIgnoreCase(key)) {
            typeId = value;
            return null;
        }
        List<String> keys = new ArrayList<>();
        for (Setting setting : Setting.values()) {
            if (setting.key.equalsIgnoreCase(key)) {
                return setting.set(value);
            }
            keys.add(setting.key);
        }
        return "No benchmark setting " + key + ". Settings: " + String.join(", ", keys) + ", " + TYPE_KEY;
    }

    /**
     * The file with the GPU's performance level, if the GPU changes its clock with the load, which makes light scenes
     * look slower than they are. Known only for amdgpu on Linux; null elsewhere, and with several cards when any of
     * them is fixed, since which one draws is not known here (if none is, the file of one of them).
     */
    private static Path varyingClockLevel() {
        Path cards = Paths.get("/sys/class/drm");
        if (!Files.isDirectory(cards)) {
            return null;
        }
        Path varying = null;
        try (DirectoryStream<Path> entries = Files.newDirectoryStream(cards, "card*")) {
            for (Path card : entries) {
                // The monitor outputs (card1-DP-1) match too, but do not have the file.
                Path level = card.resolve("device/power_dpm_force_performance_level");
                if (!Files.isReadable(level)) {
                    continue;
                }
                if (!"auto".equals(new String(Files.readAllBytes(level), StandardCharsets.UTF_8).trim())) {
                    return null;
                }
                varying = level;
            }
        } catch (IOException e) {
            CloudedHorizons.LOG.warn("Could not read the GPU's performance level", e);
            return null;
        }
        return varying;
    }

    /** Called once per unpaused client tick, before the morph time advances. */
    static void tick() {
        if (phase == Phase.WARMUP) {
            if (phaseTicks == 0) {
                CloudRenderer.restartMorphTime();
            }
            phaseTicks++;
            // The first tick only restarts the time.
            if (phaseTicks > warmupTicks(positions.get(positionIndex))) {
                GpuTimer.startRun();
                phase = Phase.MEASURE;
                phaseTicks = 0;
            }
        } else if (phase == Phase.MEASURE) {
            phaseTicks++;
            if (phaseTicks >= measureTicks(positions.get(positionIndex))) {
                phase = Phase.FINISH;
            }
        }
    }

    private static int warmupTicks(Position position) {
        boolean longer = position.name.equals(REFERENCE_NAME) && !Setting.WARMUP_TICKS.given;
        return longer ? REFERENCE_WARMUP_TICKS : Setting.WARMUP_TICKS.asInt();
    }

    private static int measureTicks(Position position) {
        boolean longer = position.name.equals(REFERENCE_NAME) && !Setting.MEASURE_TICKS.given;
        return longer ? REFERENCE_MEASURE_TICKS : Setting.MEASURE_TICKS.asInt();
    }

    /**
     * Draws a frame of the benchmark offscreen, in place of the world's clouds (the renderer is prepared). After a
     * position's measurement, collects its results first, then saves this frame as its screenshot and goes on to the
     * next position, or ends the run.
     */
    static void frame(double frameTick) {
        List<String> timings = null;
        if (phase == Phase.FINISH) {
            // Every query of the measured frames and ticks is done after this.
            GL11.glFinish();
            timings = GpuTimer.finishRun();
        }
        Position position = positions.get(positionIndex);
        CloudRenderer.renderOffscreen(
                framebuffer,
                Setting.WIDTH.asInt(),
                Setting.HEIGHT.asInt(),
                (float) Setting.FOV.value,
                position.x,
                position.y - CLOUD_BOTTOM_Y,
                position.z,
                position.yaw,
                position.pitch,
                frameTick);
        if (timings != null) {
            finishPosition(position, timings);
        }
    }

    /** Ends a run without results (the world was left): restores the settings and frees the framebuffer. */
    static void cancel() {
        if (phase == null) {
            return;
        }
        if (phase == Phase.MEASURE || phase == Phase.FINISH) {
            GpuTimer.finishRun();
        }
        phase = null;
        restoreSettings();
        GpuTimer.enabled = savedProfiling;
        deleteFramebuffer();
        CloudRenderer.benchmarkEnded();
        CloudedHorizons.LOG.info("Cloud benchmark cancelled: the world was left");
    }

    /** Saves the position's screenshot, notes its results and goes on to the next position, or ends the run. */
    private static void finishPosition(Position position, List<String> timings) {
        // Numbered as in createPositions, also when only one position runs.
        String name = String.format("%02d-%s", allPositions.indexOf(position), position.name);
        try {
            Files.createDirectories(runDir.toPath());
            ImageIO.write(readImage(), "png", new File(runDir, name + ".png"));
        } catch (IOException e) {
            CloudedHorizons.LOG.error("Could not save the cloud benchmark's screenshot " + name, e);
        }
        double voxel = CloudLodLevel.VOXEL_SIZE;
        results.add("== " + name + " ==");
        results.add("Camera in voxels: x " + position.x / voxel + ", z " + position.z / voxel + ", "
                + (position.y - CLOUD_BOTTOM_Y) / voxel + " above the field bottom (world Y " + position.y + "), yaw "
                + position.yaw + ", pitch " + position.pitch);
        results.add("Ticks: " + warmupTicks(position) + " warm-up, " + measureTicks(position) + " measured");
        results.add(CloudRenderer.faceLine());
        results.addAll(timings);
        results.add("");
        String line = String.format(
                "%-22s %6.1f M faces %8.3f ms per frame %8.3f ms per tick",
                name,
                CloudRenderer.faces() / 1e6D,
                GpuTimer.runFrameMs(),
                GpuTimer.runTickMs());
        summary.add(line);
        say("Cloud benchmark " + (positionIndex + 1) + "/" + positions.size() + ": " + line.replaceAll(" +", " "));
        if (positionIndex + 1 < positions.size()) {
            positionIndex++;
            phase = Phase.WARMUP;
            phaseTicks = 0;
        } else {
            finish();
        }
    }

    /** Ends the run: restores the settings, frees the framebuffer and saves the results. */
    private static void finish() {
        phase = null;
        restoreSettings();
        GpuTimer.enabled = savedProfiling;
        deleteFramebuffer();
        CloudRenderer.benchmarkEnded();
        try {
            Files.createDirectories(runDir.toPath());
            Files.write(new File(runDir, "profile.txt").toPath(), report(), StandardCharsets.UTF_8);
            say("Cloud benchmark saved to cloudbenchmarks/" + runDir.getName());
        } catch (IOException e) {
            CloudedHorizons.LOG.error("Could not save the cloud benchmark to " + runDir, e);
            say("Could not save the cloud benchmark, see the log");
        }
    }

    /** Logs a message and shows it in chat. */
    private static void say(String message) {
        CloudedHorizons.LOG.info(message);
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer != null) {
            mc.thePlayer.addChatMessage(new ChatComponentText(message));
        }
    }

    /** The report: when and on what it ran, the settings, memory, the summary, then every position's results. */
    private static List<String> report() {
        List<String> lines = new ArrayList<>();
        lines.add("Clouded Horizons cloud benchmark");
        lines.add("Date: " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(startMs)));
        lines.add("GPU: " + GL11.glGetString(GL11.GL_RENDERER) + " (" + GL11.glGetString(GL11.GL_VENDOR) + ")");
        lines.add("OpenGL: " + GL11.glGetString(GL11.GL_VERSION));
        lines.add("Indirect count draws: " + (CloudRenderer.indirectCount ? "yes" : "no"));
        lines.add("");
        lines.add("Image: " + Setting.WIDTH + " x " + Setting.HEIGHT + ", FOV " + Setting.FOV);
        lines.add("Translucent at half resolution: " + (Config.halfResolutionTranslucent ? "yes" : "no"));
        lines.add("Occlusion culling: " + (Config.occlusionCulling ? "yes" : "no"));
        lines.add("Shell thickness: " + Config.shellThickness + " voxels (0 = no limit)");
        lines.add("Settings: lodSize " + Setting.LOD_SIZE + ", renderDistance " + Setting.RENDER_DISTANCE
                + ", lodBlend " + Setting.LOD_BLEND + ", distanceFade " + Setting.DISTANCE_FADE
                + ", ticksBetweenMeshes " + CloudRenderer.ticksBetweenMeshes() + ", softness " + Setting.SOFTNESS
                + ", dropOff " + Setting.DROP_OFF + ", seed " + Setting.SEED + ", morphSpeed " + Setting.MORPH_SPEED
                + ", frustumCulling " + (Setting.FRUSTUM_CULLING.value != 0.0D));
        String changes = changes();
        lines.add("Changed by the command: " + (changes.isEmpty() ? "nothing" : changes));
        lines.add("Region: " + Setting.REGION_SIZE + " x " + Setting.REGION_SIZE
                + " voxels, centred on the origin, standing");
        lines.add("");
        lines.addAll(CloudRenderer.memoryLines());
        lines.add("");
        lines.add("Summary:");
        lines.addAll(summary);
        lines.add("");
        lines.addAll(results);
        lines.add("Type:");
        lines.add(type.toJson());
        return lines;
    }

    /** The next free run directory: {@code cloudbenchmarks/001}, {@code 002}, ... */
    private static File nextRunDir() {
        File root = new File(Minecraft.getMinecraft().mcDataDir, "cloudbenchmarks");
        int run = 1;
        while (new File(root, String.format("%03d", run)).exists()) {
            run++;
        }
        return new File(root, String.format("%03d", run));
    }

    private static void saveSettings() {
        saved = new LinkedHashMap<>();
        saved.put("lodSize", Config.lodSize);
        saved.put("renderDistance", Config.renderDistance);
        saved.put("lodBlend", Config.lodBlend);
        saved.put("distanceFade", Config.distanceFade);
        saved.put("lodCentreOrigin", Config.lodCentreOrigin);
        saved.put("frustumCulling", Config.frustumCulling);
        Config.lodSize = Setting.LOD_SIZE.asInt();
        Config.renderDistance = Setting.RENDER_DISTANCE.asInt();
        Config.lodBlend = Setting.LOD_BLEND.value;
        Config.distanceFade = Setting.DISTANCE_FADE.value;
        Config.lodCentreOrigin = false;
        Config.frustumCulling = Setting.FRUSTUM_CULLING.value != 0.0D;
    }

    private static void restoreSettings() {
        Config.lodSize = (Integer) saved.get("lodSize");
        Config.renderDistance = (Integer) saved.get("renderDistance");
        Config.lodBlend = (Double) saved.get("lodBlend");
        Config.distanceFade = (Double) saved.get("distanceFade");
        Config.lodCentreOrigin = (Boolean) saved.get("lodCentreOrigin");
        Config.frustumCulling = (Boolean) saved.get("frustumCulling");
        saved = null;
    }

    private static void createFramebuffer() {
        int width = Setting.WIDTH.asInt();
        int height = Setting.HEIGHT.asInt();
        int previous = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
        framebuffer = GL30.glGenFramebuffers();
        colourBuffer = GL30.glGenRenderbuffers();
        depthBuffer = GL30.glGenRenderbuffers();
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, colourBuffer);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL11.GL_RGBA8, width, height);
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, depthBuffer);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL14.GL_DEPTH_COMPONENT24, width, height);
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, 0);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        GL30.glFramebufferRenderbuffer(
                GL30.GL_FRAMEBUFFER,
                GL30.GL_COLOR_ATTACHMENT0,
                GL30.GL_RENDERBUFFER,
                colourBuffer);
        GL30.glFramebufferRenderbuffer(
                GL30.GL_FRAMEBUFFER,
                GL30.GL_DEPTH_ATTACHMENT,
                GL30.GL_RENDERBUFFER,
                depthBuffer);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, previous);
    }

    private static void deleteFramebuffer() {
        GL30.glDeleteFramebuffers(framebuffer);
        GL30.glDeleteRenderbuffers(colourBuffer);
        GL30.glDeleteRenderbuffers(depthBuffer);
        framebuffer = 0;
        colourBuffer = 0;
        depthBuffer = 0;
    }

    /** Reads the offscreen image; GL's rows start at the bottom. */
    private static BufferedImage readImage() {
        int width = Setting.WIDTH.asInt();
        int height = Setting.HEIGHT.asInt();
        int previous = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        ByteBuffer pixels = GLAllocation.createDirectByteBuffer(width * height * 4);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glReadPixels(0, 0, width, height, GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, pixels);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previous);
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int i = ((height - 1 - y) * width + x) * 4;
                int b = pixels.get(i) & 0xFF;
                int g = pixels.get(i + 1) & 0xFF;
                int r = pixels.get(i + 2) & 0xFF;
                image.setRGB(x, y, (r << 16) | (g << 8) | b);
            }
        }
        return image;
    }
}
