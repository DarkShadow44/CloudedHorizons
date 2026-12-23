package com.cloudedhorizons.client;

import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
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
 * saved type {@value #TYPE_ID} (its JSON goes into the report) with fixed settings, offscreen at a fixed size, from a
 * fixed camera: at the region's edge, halfway up the cloud, looking straight into it, the worst case for
 * the translucent faces. The world's clouds are not drawn meanwhile. The clouds morph, so meshing runs every tick as
 * in play.
 * <p>
 * The run waits for a tick on the snapshot grid and restarts the morph time there, so every run sees the same clouds.
 * It warms up for {@link #WARMUP_TICKS}, measures with the {@link GpuTimer}s for {@link #MEASURE_TICKS} (whole
 * snapshot intervals), then saves the results and a screenshot into {@code cloudbenchmarks/<run>} in the game
 * directory, numbered by run, and restores the settings. The settings are only changed in memory, never saved.
 */
final class CloudBenchmark {

    private enum Phase {
        /** Waiting for a tick on the snapshot grid. */
        ALIGN,
        WARMUP,
        MEASURE,
        /** Measured: the next frame collects the results, takes the screenshot and ends the run. */
        FINISH
    }

    /** Size of the offscreen image in pixels. */
    private static final int WIDTH = 1920;
    private static final int HEIGHT = 1080;
    private static final int WARMUP_TICKS = 80;
    private static final int MEASURE_TICKS = 200;

    /** The fixed settings, in units (level-0 voxels) where the config uses them. */
    private static final int LOD_SIZE = 32;
    private static final int RENDER_DISTANCE = 1680;
    private static final double LOD_BLEND = 16.0D;
    private static final double DISTANCE_FADE = 200.0D;
    private static final int INTERPOLATION_TICKS = 40;
    private static final double SOFTNESS = 0.1D;
    private static final double DROP_OFF = 32.0D;
    private static final int SEED = 0;
    static final double MORPH_SPEED = 1.0D;
    /** The region: a square of this many units, centred on the world origin. */
    private static final int REGION_SIZE = 6720;
    private static final String TYPE_ID = "cumulonimbus";

    /**
     * The camera in blocks: 16 units outside the region's west edge, halfway up the type's highest band, looking east
     * (yaw -90) at the horizon.
     */
    static final double CAMERA_X = -(REGION_SIZE / 2.0D + 16.0D) * CloudLodLevel.VOXEL_SIZE;
    static final double CAMERA_Z = 0.0D;
    private static final float CAMERA_YAW = -90.0F;
    private static final float CAMERA_PITCH = 0.0F;
    private static final float FOV = 70.0F;

    /** The current phase; null while no benchmark runs. */
    private static Phase phase;
    private static int phaseTicks;
    private static CloudState state;
    private static CloudType type;
    /** The camera's height above the field bottom in blocks. */
    private static double cameraFieldY;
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

    /** The camera's height above the field bottom in blocks. */
    static double cameraFieldY() {
        return cameraFieldY;
    }

    /** The clouds of the benchmark: one standing region of the benchmark's type. */
    static CloudState state() {
        return state;
    }

    /** Starts a run. Returns an error message, or null if it started. */
    static String start() {
        if (phase != null) {
            return "A cloud benchmark is already running";
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (!Config.enabled || mc.theWorld == null || !mc.theWorld.provider.isSurfaceWorld()
                || !mc.gameSettings.shouldRenderClouds()) {
            return "The clouds must be drawn for the benchmark: enable them and stand in a surface world";
        }
        type = CloudTypes.get(TYPE_ID);
        if (type == null) {
            return "The benchmark needs the cloud type " + TYPE_ID;
        }
        Map<String, CloudType> types = new LinkedHashMap<>();
        types.put(TYPE_ID, type);
        CloudRegion region = CloudRegion.centred(TYPE_ID, REGION_SIZE, REGION_SIZE);
        state = new CloudState(Collections.singletonList(region), types, SEED, SOFTNESS, DROP_OFF);
        cameraFieldY = type.top() / 2.0D * CloudLodLevel.VOXEL_SIZE;
        saveSettings();
        savedProfiling = GpuTimer.enabled;
        GpuTimer.enabled = true;
        createFramebuffer();
        phase = Phase.ALIGN;
        phaseTicks = 0;
        startMs = System.currentTimeMillis();
        return null;
    }

    /** Called once per unpaused client tick, after the renderer's ticks advanced to {@code tick}. */
    static void tick(double tick) {
        if (phase == Phase.ALIGN) {
            // The snapshots lie on a grid of the interval: starting the morph time on it gives every run the same ones.
            if ((long) tick % INTERPOLATION_TICKS == 0L) {
                CloudRenderer.restartMorphTime();
                phase = Phase.WARMUP;
                phaseTicks = 0;
            }
        } else if (phase == Phase.WARMUP) {
            phaseTicks++;
            if (phaseTicks >= WARMUP_TICKS) {
                GpuTimer.startRun();
                phase = Phase.MEASURE;
                phaseTicks = 0;
            }
        } else if (phase == Phase.MEASURE) {
            phaseTicks++;
            if (phaseTicks >= MEASURE_TICKS) {
                phase = Phase.FINISH;
            }
        }
    }

    /**
     * Draws a frame of the benchmark offscreen, in place of the world's clouds (the renderer is prepared). After the
     * measurement, collects the results first, then saves them with this frame as the screenshot and ends the run.
     */
    static void frame(double frameTick) {
        List<String> timings = null;
        if (phase == Phase.FINISH) {
            // Every query of the measured frames and ticks is done after this.
            GL11.glFinish();
            timings = GpuTimer.finishRun();
        }
        CloudRenderer.renderOffscreen(
                framebuffer,
                WIDTH,
                HEIGHT,
                FOV,
                CAMERA_X,
                cameraFieldY,
                CAMERA_Z,
                CAMERA_YAW,
                CAMERA_PITCH,
                frameTick);
        if (timings != null) {
            finish(timings);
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

    /** Saves the results and the screenshot, restores the settings and frees the framebuffer. */
    private static void finish(List<String> timings) {
        BufferedImage image = readImage();
        phase = null;
        restoreSettings();
        GpuTimer.enabled = savedProfiling;
        deleteFramebuffer();
        CloudRenderer.benchmarkEnded();
        File dir = nextRunDir();
        String message;
        try {
            Files.createDirectories(dir.toPath());
            Files.write(new File(dir, "profile.txt").toPath(), report(timings), StandardCharsets.UTF_8);
            ImageIO.write(image, "png", new File(dir, "screenshot.png"));
            String totals = timings.get(timings.size() - 1);
            message = "Cloud benchmark saved to cloudbenchmarks/" + dir.getName() + ": " + totals;
        } catch (IOException e) {
            CloudedHorizons.LOG.error("Could not save the cloud benchmark to " + dir, e);
            message = "Could not save the cloud benchmark, see the log";
        }
        CloudedHorizons.LOG.info(message);
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.thePlayer != null) {
            mc.thePlayer.addChatMessage(new ChatComponentText(message));
        }
    }

    /** The report: when and on what it ran, the settings and the camera, memory, faces and the GPU times. */
    private static List<String> report(List<String> timings) {
        List<String> lines = new ArrayList<>();
        lines.add("Clouded Horizons cloud benchmark");
        lines.add("Date: " + new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date(startMs)));
        lines.add("GPU: " + GL11.glGetString(GL11.GL_RENDERER) + " (" + GL11.glGetString(GL11.GL_VENDOR) + ")");
        lines.add("OpenGL: " + GL11.glGetString(GL11.GL_VERSION));
        lines.add("Indirect count draws: " + (CloudRenderer.indirectCount ? "yes" : "no"));
        lines.add("");
        lines.add("Image: " + WIDTH + " x " + HEIGHT + ", FOV " + FOV);
        lines.add("Translucent at half resolution: " + (Config.halfResolutionTranslucent ? "yes" : "no"));
        double voxel = CloudLodLevel.VOXEL_SIZE;
        lines.add("Camera in voxels: x " + CAMERA_X / voxel + ", z " + CAMERA_Z / voxel + ", " + cameraFieldY / voxel
                + " above the field bottom, yaw " + CAMERA_YAW + ", pitch " + CAMERA_PITCH);
        lines.add("Settings: lodSize " + LOD_SIZE + ", renderDistance " + RENDER_DISTANCE + ", lodBlend " + LOD_BLEND
                + ", distanceFade " + DISTANCE_FADE + ", interpolationTicks " + INTERPOLATION_TICKS
                + ", ticksBetweenMeshes " + CloudRenderer.ticksBetweenMeshes() + ", softness " + SOFTNESS + ", dropOff "
                + DROP_OFF + ", seed " + SEED + ", morphSpeed " + MORPH_SPEED + ", frustumCulling true");
        lines.add("Region: " + REGION_SIZE + " x " + REGION_SIZE + " units, centred on the origin, standing");
        lines.add("Ticks: " + WARMUP_TICKS + " warm-up, " + MEASURE_TICKS + " measured");
        lines.add("");
        lines.addAll(CloudRenderer.memoryLines());
        lines.add(CloudRenderer.faceLine());
        lines.add("");
        lines.addAll(timings);
        lines.add("");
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
        saved.put("interpolationTicks", Config.interpolationTicks);
        saved.put("lodCentreOrigin", Config.lodCentreOrigin);
        saved.put("frustumCulling", Config.frustumCulling);
        Config.lodSize = LOD_SIZE;
        Config.renderDistance = RENDER_DISTANCE;
        Config.lodBlend = LOD_BLEND;
        Config.distanceFade = DISTANCE_FADE;
        Config.interpolationTicks = INTERPOLATION_TICKS;
        Config.lodCentreOrigin = false;
        Config.frustumCulling = true;
    }

    private static void restoreSettings() {
        Config.lodSize = (Integer) saved.get("lodSize");
        Config.renderDistance = (Integer) saved.get("renderDistance");
        Config.lodBlend = (Double) saved.get("lodBlend");
        Config.distanceFade = (Double) saved.get("distanceFade");
        Config.interpolationTicks = (Integer) saved.get("interpolationTicks");
        Config.lodCentreOrigin = (Boolean) saved.get("lodCentreOrigin");
        Config.frustumCulling = (Boolean) saved.get("frustumCulling");
        saved = null;
    }

    private static void createFramebuffer() {
        int previous = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
        framebuffer = GL30.glGenFramebuffers();
        colourBuffer = GL30.glGenRenderbuffers();
        depthBuffer = GL30.glGenRenderbuffers();
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, colourBuffer);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL11.GL_RGBA8, WIDTH, HEIGHT);
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, depthBuffer);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, GL14.GL_DEPTH_COMPONENT24, WIDTH, HEIGHT);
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
        int previous = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        ByteBuffer pixels = GLAllocation.createDirectByteBuffer(WIDTH * HEIGHT * 4);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, framebuffer);
        GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
        GL11.glReadPixels(0, 0, WIDTH, HEIGHT, GL12.GL_BGRA, GL11.GL_UNSIGNED_BYTE, pixels);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previous);
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int i = ((HEIGHT - 1 - y) * WIDTH + x) * 4;
                int b = pixels.get(i) & 0xFF;
                int g = pixels.get(i + 1) & 0xFF;
                int r = pixels.get(i + 2) & 0xFF;
                image.setRGB(x, y, (r << 16) | (g << 8) | b);
            }
        }
        return image;
    }
}
