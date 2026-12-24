package com.cloudedhorizons.client;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import com.cloudedhorizons.CloudRegion;
import com.cloudedhorizons.CloudState;
import com.cloudedhorizons.CloudTime;
import com.cloudedhorizons.CloudType;
import com.cloudedhorizons.CloudedHorizons;
import com.cloudedhorizons.Config;

/**
 * GPU cloud renderer (needs OpenGL 4.3), the entry from the mixins. Owns what all LOD levels share: the programs, the
 * clocks and the GPU timers, and the levels ({@link CloudLodLevel}) with their mesh ({@link CloudMesh}), created on
 * the first frame: as many levels as are needed to reach the render distance from the camera. The levels follow the
 * camera ({@link CloudLodLevel#follow}). The config screen's preview draws the same mesh with its own camera
 * ({@link #renderPreview}).
 */
public final class CloudRenderer {

    private static boolean initialized;
    private static boolean failed;
    /**
     * This client's ticks: one per tick, whatever the speeds; places the noise snapshots (see {@link #snapshotStep}).
     * Counted only here: the server sends the morph time and the speeds, and the client does the rest from there.
     */
    private static double ticks;
    /**
     * Position on the noise's time axis. The server owns it ({@link CloudTime}); the client advances it per tick by the
     * server's speed between two messages and eases out the difference when one arrives. Without the mod on the
     * server, the client counts on its own with {@link Config#morphSpeed}.
     */
    private static double morphTime;
    /** Whether the morph time follows the server; false until its first message and after leaving the world. */
    private static boolean synced;
    /** The server's speeds, while {@link #synced}. */
    private static double serverMorphSpeed;
    private static double serverRegionSpeed;
    /** Difference to the server's morph time still to be eased out, a fraction {@link #EASE} per tick. */
    private static double correction;
    /** Fraction of the remaining difference to the server's morph time made up per tick (about 2 seconds in all). */
    private static final double EASE = 0.1D;
    /** Differences larger than this many ticks of morphing are not eased out but jumped. */
    private static final double MAX_EASED_TICKS = 100.0D;
    /**
     * Set by {@link #tick()} when the morph time advanced or the regions aged (by the region speed); the fields catch
     * up on the next frame.
     */
    private static boolean morphed;
    /** Ticks the clouds morphed since the last {@link #morphed}, up to {@link #ticksBetweenMeshes}. */
    private static int ticksSinceMesh;
    /** Largest noise time passed to the shader; near 1000 a float still resolves well below one tick's step. */
    private static final double MAX_NOISE_TIME = 1000.0D;

    static int resolveProgram;
    static int generateProgram;
    static int interpolateProgram;
    static int meshScanProgram;
    static int compactProgram;
    static int drawProgram;
    /**
     * Whether the translucent draw can take its command count from a buffer (glMultiDrawArraysIndirectCount, OpenGL 4.6
     * or ARB_indirect_parameters), so compact.comp can drop the empty commands; and whether that is the core function.
     */
    static boolean indirectCount;
    static boolean indirectCountCore;
    /**
     * mesh.comp and order.comp per level (index = level), compiled for the level's size (#define SIZE): the levels
     * share one pair, except a last level of another size.
     */
    static int[] meshPrograms;
    static int[] orderPrograms;
    /** What shapes the clouds, once per frame (see {@link #currentState}). Null before the first. */
    static CloudState state;
    /** The last cloud state from the server, of the player's dimension; null without one (a server without the mod). */
    private static CloudState serverState;
    /** The tick {@link #serverState} arrived at. */
    private static double stateTick;
    /** Frames drawn in the world, and the frame the preview was last drawn in (see {@link #previewing}). */
    private static long frames;
    private static long previewFrame = Long.MIN_VALUE / 2;
    /** Whether the last {@link #prepare} was for the preview's field, to regenerate when that changes. */
    private static boolean preparedPreview;
    /** Size along X and Z in world coordinates of the region {@code /clouds preview} shows. */
    private static final int WORLD_PREVIEW_SIZE = 10000;
    /** Centre (x, z) in world coordinates of the region {@code /clouds preview} shows; null while it is off. */
    private static double[] worldPreviewCentre;
    /** The cloud types for generate.comp: those of {@link #state}, in its order. */
    static CloudTypeBuffers types;
    /** The cloud regions for resolve.comp and generate.comp, at a snapshot's tick. */
    static CloudRegionBuffer regionBuffer;
    /** The ids of the uploaded types, in their order: the regions refer to the types by their index in it. */
    static List<String> typeIds = new ArrayList<>();
    /** Set by {@link #fieldChanged()}: the types and regions are uploaded again before the levels generate. */
    private static boolean typesChanged = true;
    /** A blend distance in blocks beyond any level: the coarsest level never fades out, the finest never in.
     * */
    private static final double NO_BLEND = 1.0E9D;
    /** At most 4 levels: in the smallest field, level 3 has the generator's minimum of four layers. */
    private static final int MAX_LEVELS = 4;
    /** At most 32 chunks per level: a level's row of voxels is one workgroup of the mesher (1024 in GL 4.3). */
    private static final int MAX_LEVEL_CHUNKS = 32;
    /** The LOD levels, finest first (index = level); null until the first frame. */
    private static CloudLodLevel[] levels;
    /**
     * The {@link Config#lodSize} and {@link Config#renderDistance} the levels were created for; they are recreated
     * when one changes.
     */
    private static int levelSize;
    private static int levelDistance;
    /** Allocated height in level-0 voxels; follows the active cloud types' height bands. */
    private static int levelHeight;
    /** The mesh of all levels; null until the first frame. */
    private static CloudMesh mesh;
    /**
     * The camera position (world blocks) the mesh's distance fade was built for; the mesh is rebuilt when the camera
     * moves a level-0 voxel away from it, or when {@link #meshChanged()} was called.
     */
    private static double meshCameraX;
    private static double meshCameraZ;
    private static boolean meshDirty = true;
    /**
     * The camera (blocks, Y above the field bottom) the mesh left out the back faces for, null when it kept all faces.
     * The mesh is rebuilt when the camera moves a level-0 voxel from it along any axis.
     */
    private static double[] meshCullCamera;
    /** How far Minecraft's third-person camera can be from the entity it follows, in blocks (EntityRenderer). */
    private static final double THIRD_PERSON_DISTANCE = 4.0D;

    private static final FloatBuffer PROJECTION = GLAllocation.createDirectFloatBuffer(16);
    private static final IntBuffer VIEWPORT = GLAllocation.createDirectIntBuffer(16);
    private static final IntBuffer SCISSOR = GLAllocation.createDirectIntBuffer(16);
    /** Sky of the preview: Minecraft's plains sky at noon, BiomeGenBase.getSkyColorByTemp(0.8F) = 0x78A7FF. */
    private static final float SKY_R = 0x78 / 255.0F;
    private static final float SKY_G = 0xA7 / 255.0F;
    private static final float SKY_B = 0xFF / 255.0F;
    /** Vertical field of view of the preview in degrees, like Minecraft's default FOV setting. */
    private static final float PREVIEW_FOV = 70.0F;

    /** Per tick: the field and meshing (while the clouds morph); per frame: drawing (see {@link GpuTimer}). */
    static final GpuTimer GENERATE_TIMER = new GpuTimer("field generate", false);
    static final GpuTimer INTERPOLATE_TIMER = new GpuTimer("field interpolate", false);
    static final GpuTimer MESH_CLEAR_TIMER = new GpuTimer("mesh clear", false);
    static final GpuTimer MESH_COUNT_TIMER = new GpuTimer("mesh count", false);
    static final GpuTimer MESH_SCAN_TIMER = new GpuTimer("mesh scan", false);
    static final GpuTimer MESH_WRITE_TIMER = new GpuTimer("mesh write", false);
    static final GpuTimer OPAQUE_TIMER = new GpuTimer("opaque faces", true);
    static final GpuTimer OCCLUSION_TIMER = new GpuTimer("occlusion depth", true);
    static final GpuTimer ORDER_TIMER = new GpuTimer("translucent order", true);
    static final GpuTimer TRANSLUCENT_TIMER = new GpuTimer("translucent faces", true);

    private CloudRenderer() {}

    /**
     * The far plane the world projection needs so that no cloud is clipped: the distance from the camera to the
     * farthest corner of the part of the regions' bounds the coarsest level covers, plus a margin for the camera's
     * movement within the frame (the projection is set up from the entity's tick position, not the interpolated one). 0
     * when the clouds are off or there are no regions.
     */
    public static float getRequiredFarPlane() {
        EntityLivingBase camera = Minecraft.getMinecraft().renderViewEntity;
        CloudLodLevel level = levels == null ? null : levels[levels.length - 1];
        int[] bounds = state == null ? null : regionBounds(state.regions, ticks, ticks, 0.0D);
        if (!Config.enabled || failed || camera == null || level == null || bounds == null) {
            return 0.0F;
        }
        int width = level.size * level.voxelSize;
        int minX = Math.max(level.originX, bounds[0] * CloudLodLevel.VOXEL_SIZE);
        int minZ = Math.max(level.originZ, bounds[1] * CloudLodLevel.VOXEL_SIZE);
        int maxX = Math.min(level.originX + width, bounds[2] * CloudLodLevel.VOXEL_SIZE);
        int maxZ = Math.min(level.originZ + width, bounds[3] * CloudLodLevel.VOXEL_SIZE);
        double fieldY = camera.posY - Config.cloudHeight;
        int height = level.heightUnits * CloudLodLevel.VOXEL_SIZE;
        double dx = Math.max(Math.abs(camera.posX - minX), Math.abs(camera.posX - maxX));
        double dz = Math.max(Math.abs(camera.posZ - minZ), Math.abs(camera.posZ - maxZ));
        double dy = Math.max(Math.abs(fieldY), Math.abs(fieldY - height));
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz) + 2.0F * level.voxelSize;
    }

    /**
     * Logs the GPU memory the clouds take (their textures and buffers, not the shaders), per level and for the mesh,
     * for {@code /clouds profile}. Computed from the sizes they were created with. Returns the total in bytes, 0 before
     * the levels are created.
     */
    static long logMemory() {
        for (String line : memoryLines()) {
            CloudedHorizons.LOG.info(line);
        }
        if (levels == null) {
            return 0L;
        }
        long total = mesh.faceBytes + mesh.commandBytes;
        for (CloudLodLevel level : levels) {
            total += level.voxelBytes() + level.noiseBytes() + level.regionMapBytes();
        }
        return total;
    }

    /** The GPU memory of the clouds as lines, per level, for the mesh and in total (see {@link #logMemory}). */
    static List<String> memoryLines() {
        List<String> lines = new ArrayList<>();
        if (levels == null) {
            lines.add("Cloud GPU memory: the levels are not created yet");
            return lines;
        }
        long total = 0L;
        for (CloudLodLevel level : levels) {
            lines.add(
                    "Cloud GPU memory, level " + level.level
                            + " ("
                            + level.size
                            + " x "
                            + level.size
                            + " x "
                            + level.layers
                            + " voxels): voxels "
                            + megabytes(level.voxelBytes())
                            + ", noise snapshots "
                            + megabytes(level.noiseBytes())
                            + ", region maps "
                            + megabytes(level.regionMapBytes()));
            total += level.voxelBytes() + level.noiseBytes() + level.regionMapBytes();
        }
        lines.add(
                "Cloud GPU memory, mesh: faces " + megabytes(mesh.faceBytes)
                        + ", commands and order "
                        + megabytes(mesh.commandBytes));
        total += mesh.faceBytes + mesh.commandBytes;
        lines.add("Cloud GPU memory: " + megabytes(total) + " in total");
        return lines;
    }

    /** The faces the last mesh build asked for (see {@link CloudMesh#faceLine}). */
    static String faceLine() {
        return mesh == null ? "Cloud faces: no mesh yet" : mesh.faceLine();
    }

    /** The number of faces the last mesh build asked for; -1 if none was reported yet. */
    static long faces() {
        return mesh == null ? -1L : mesh.faces();
    }

    static String megabytes(long bytes) {
        return String.format("%.1f MB", bytes / (1024.0D * 1024.0D));
    }

    /** Call after changing a setting that only affects meshing (the distance fade): the mesh is rebuilt. */
    public static void meshChanged() {
        meshDirty = true;
    }

    /** Call after changing a setting that affects the voxel field. */
    public static void fieldChanged() {
        typesChanged = true;
        if (levels == null) {
            return;
        }
        for (CloudLodLevel level : levels) {
            level.markDirty();
        }
    }

    public static void render(Minecraft mc, World world, float partialTicks) {
        GpuTimer.frame();
        frames++;
        if (failed) {
            return;
        }
        // Initialisation also changes state, so protect the complete render operation. Angelica tracks this state and
        // emulates the attribute stack; the program and vertex array are not part of it.
        GL11.glPushAttrib(
                GL11.GL_ENABLE_BIT | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_TEXTURE_BIT);
        int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int vao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        try {
            if (!prepare()) {
                return;
            }
            // The benchmark draws offscreen instead of the world's clouds.
            if (CloudBenchmark.active()) {
                CloudBenchmark.frame(ticks + partialTicks);
                return;
            }
            // Like vanilla renderClouds. RenderManager.renderPosX is not set yet for this frame when the clouds are drawn
            // below Y 128 (before the entities).
            EntityLivingBase camera = mc.renderViewEntity;
            double cameraX = camera.lastTickPosX + (camera.posX - camera.lastTickPosX) * partialTicks;
            double cameraY = camera.lastTickPosY + (camera.posY - camera.lastTickPosY) * partialTicks;
            double cameraZ = camera.lastTickPosZ + (camera.posZ - camera.lastTickPosZ) * partialTicks;
            mesh.draw(
                    world.getCloudColour(partialTicks),
                    cameraX,
                    cameraY - Config.cloudHeight,
                    cameraZ,
                    ticks + partialTicks);
        } finally {
            GL20.glUseProgram(program);
            GL30.glBindVertexArray(vao);
            GL11.glPopAttrib();
            // Vanilla renderClouds leaves the current colour white, and the code after it may rely on that.
            GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    /**
     * Initialises on first use, (re)creates the levels when needed and brings them and the mesh up to the clocks.
     * Returns false if the clouds cannot be drawn: then they are disabled for the session. Called by the world's render
     * and the preview; the second call in a frame finds nothing to do.
     */
    private static boolean prepare() {
        if (!initialized) {
            try {
                initialize();
            } catch (RuntimeException e) {
                failed = true;
                CloudedHorizons.LOG.error("GPU cloud initialisation failed, clouds disabled", e);
                return false;
            }
        }
        // Always the newest state, even an equal one: its regions' ages count from when it arrived (stateTick).
        CloudState newState = currentState();
        // Also when only the preview starts or ends: its field may equal the world's, but its morph time is 0.
        if (!newState.equals(state) || previewing() != preparedPreview) {
            fieldChanged();
        }
        preparedPreview = previewing();
        state = newState;
        if (typesChanged) {
            typesChanged = false;
            types.upload(new ArrayList<>(state.types.values()));
            typeIds = new ArrayList<>(state.types.keySet());
            regionBuffer.invalidate();
        }
        int height = requiredHeight();
        if (levels == null || levelSize != Config.lodSize || levelDistance != Config.renderDistance
                || levelHeight != height) {
            try {
                createLevels(height);
            } catch (RuntimeException e) {
                failed = true;
                CloudedHorizons.LOG.error("GPU cloud level creation failed, clouds disabled", e);
                return false;
            }
        }
        // The levels follow the player, or the benchmark's camera; for the preview's field, without a world, or for
        // looking at the levels' seams (Config.lodCentreOrigin), they stay on the world origin.
        Minecraft mc = Minecraft.getMinecraft();
        EntityLivingBase camera = mc.renderViewEntity;
        boolean centred = previewing() || Config.lodCentreOrigin || mc.theWorld == null || camera == null;
        double followX = centred ? 0.0D : camera.posX;
        double followZ = centred ? 0.0D : camera.posZ;
        if (CloudBenchmark.active()) {
            followX = CloudBenchmark.cameraX();
            followZ = CloudBenchmark.cameraZ();
        }
        boolean voxelsChanged = false;
        setBlendBands();
        for (CloudLodLevel level : levels) {
            level.follow(followX, followZ);
            voxelsChanged |= level.update(ticks, morphed, state.regions, followX, followZ);
        }
        // The camera the back faces are left out for: the benchmark's, or the player's. The preview's camera orbits
        // without remeshing, so it keeps all faces.
        double[] cullCamera = null;
        double cullMargin = CloudLodLevel.VOXEL_SIZE;
        if (CloudBenchmark.active()) {
            cullCamera = new double[] { CloudBenchmark.cameraX(), CloudBenchmark.cameraFieldY(),
                    CloudBenchmark.cameraZ() };
        } else if (!previewing() && mc.theWorld != null && camera != null) {
            cullCamera = new double[] { camera.posX, camera.posY - Config.cloudHeight, camera.posZ };
            // Until the next build the tick position moves up to a voxel, and the drawn camera lags it by up to a
            // tick's motion (twice that, for speeding up). The third-person camera sits up to 4 blocks from the entity.
            double dx = camera.posX - camera.lastTickPosX;
            double dy = camera.posY - camera.lastTickPosY;
            double dz = camera.posZ - camera.lastTickPosZ;
            cullMargin += THIRD_PERSON_DISTANCE + 2.0D * Math.sqrt(dx * dx + dy * dy + dz * dz);
        }
        boolean cameraMoved = Math.abs(followX - meshCameraX) >= CloudLodLevel.VOXEL_SIZE
                || Math.abs(followZ - meshCameraZ) >= CloudLodLevel.VOXEL_SIZE
                || cullCameraMoved(cullCamera);
        if (voxelsChanged || cameraMoved || meshDirty) {
            meshCameraX = followX;
            meshCameraZ = followZ;
            meshCullCamera = cullCamera;
            meshDirty = false;
            mesh.build(followX, followZ, cullCamera, cullMargin);
        }
        morphed = false;
        return true;
    }

    /** Whether the camera for the back faces moved a level-0 voxel along any axis, or culling started or stopped. */
    private static boolean cullCameraMoved(double[] cullCamera) {
        if (cullCamera == null || meshCullCamera == null) {
            return cullCamera != meshCullCamera;
        }
        for (int i = 0; i < 3; i++) {
            if (Math.abs(cullCamera[i] - meshCullCamera[i]) >= CloudLodLevel.VOXEL_SIZE) {
                return true;
            }
        }
        return false;
    }

    /**
     * Draws the clouds into a rectangle of the screen for the config screen's preview: the sky colour, then the
     * preview's field ({@link #previewing}) seen from a camera that orbits its centre, the world origin. Only the cloud
     * settings affect it, not the world:
     * white clouds, a fixed sky, and the global cloud height is ignored (field coordinates). Also works without a
     * world. The rectangle is in framebuffer pixels from the bottom left; yaw and pitch are the camera's direction in
     * degrees, like an entity's rotation, and distance is its distance from the centre in blocks.
     */
    public static void renderPreview(int x, int y, int width, int height, float yaw, float pitch, float distance) {
        if (failed) {
            return;
        }
        previewFrame = frames;
        GL11.glPushAttrib(
                GL11.GL_ENABLE_BIT | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_COLOR_BUFFER_BIT | GL11.GL_TEXTURE_BIT);
        int program = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int vao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, VIEWPORT);
        GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, SCISSOR);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        try {
            GL11.glViewport(x, y, width, height);
            GL11.glEnable(GL11.GL_SCISSOR_TEST);
            GL11.glScissor(x, y, width, height);
            GL11.glClearColor(SKY_R, SKY_G, SKY_B, 1.0F);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            if (!prepare()) {
                return;
            }
            // Without regions there are no clouds to orbit: only the sky.
            int[] bounds = regionBounds(state.regions, ticks, ticks, 0.0D);
            if (bounds == null) {
                return;
            }
            // The fixed-function alpha test of the GUI would drop faint translucent faces.
            GL11.glDisable(GL11.GL_ALPHA_TEST);

            // The part of the regions' bounds the coarsest level covers, in blocks; the camera orbits its centre.
            CloudLodLevel level = levels[levels.length - 1];
            int levelWidth = level.size * level.voxelSize;
            int minX = Math.max(level.originX, bounds[0] * CloudLodLevel.VOXEL_SIZE);
            int minZ = Math.max(level.originZ, bounds[1] * CloudLodLevel.VOXEL_SIZE);
            int maxX = Math.min(level.originX + levelWidth, bounds[2] * CloudLodLevel.VOXEL_SIZE);
            int maxZ = Math.min(level.originZ + levelWidth, bounds[3] * CloudLodLevel.VOXEL_SIZE);
            double centreX = (minX + maxX) / 2.0D;
            double centreY = level.heightUnits * CloudLodLevel.VOXEL_SIZE / 2.0D;
            double centreZ = (minZ + maxZ) / 2.0D;
            double yawRad = Math.toRadians(yaw);
            double pitchRad = Math.toRadians(pitch);
            double lookX = -Math.sin(yawRad) * Math.cos(pitchRad);
            double lookY = -Math.sin(pitchRad);
            double lookZ = Math.cos(yawRad) * Math.cos(pitchRad);
            // Half the diagonal of that box: the near and far planes enclose all clouds.
            double halfX = (maxX - minX) / 2.0D;
            double halfZ = (maxZ - minZ) / 2.0D;
            double radius = Math.sqrt(halfX * halfX + halfZ * halfZ + centreY * centreY);
            float far = (float) (distance + radius);
            float near = (float) Math.max(1.0D, distance - radius);

            GL11.glMatrixMode(GL11.GL_PROJECTION);
            loadPerspective(PREVIEW_FOV, (float) width / height, near, far);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            // Like EntityRenderer.orientCamera; positions are relative to the camera, so there is no translation.
            GL11.glLoadIdentity();
            GL11.glRotatef(pitch, 1.0F, 0.0F, 0.0F);
            GL11.glRotatef(yaw + 180.0F, 0.0F, 1.0F, 0.0F);
            // Without the partial tick (the screen has none at hand): moving regions step 20 times a second here.
            mesh.draw(
                    Vec3.createVectorHelper(1.0D, 1.0D, 1.0D),
                    centreX - lookX * distance,
                    centreY - lookY * distance,
                    centreZ - lookZ * distance,
                    ticks);
        } finally {
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPopMatrix();
            GL11.glViewport(VIEWPORT.get(0), VIEWPORT.get(1), VIEWPORT.get(2), VIEWPORT.get(3));
            GL11.glScissor(SCISSOR.get(0), SCISSOR.get(1), SCISSOR.get(2), SCISSOR.get(3));
            GL20.glUseProgram(program);
            GL30.glBindVertexArray(vao);
            GL11.glPopAttrib();
            GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    /**
     * Draws the clouds into a framebuffer of the given size for the benchmark: the preview's sky, then the clouds from
     * a camera at the given position (blocks, Y above the field bottom) and direction (degrees, like an entity's
     * rotation), white like the preview's. The renderer must be prepared for this frame.
     */
    static void renderOffscreen(int framebuffer, int width, int height, float fov, double x, double fieldY, double z,
            float yaw, float pitch, double frameTick) {
        int previous = GL11.glGetInteger(GL30.GL_FRAMEBUFFER_BINDING);
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, VIEWPORT);
        GL11.glMatrixMode(GL11.GL_PROJECTION);
        GL11.glPushMatrix();
        GL11.glMatrixMode(GL11.GL_MODELVIEW);
        GL11.glPushMatrix();
        try {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
            GL11.glViewport(0, 0, width, height);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glClearColor(SKY_R, SKY_G, SKY_B, 1.0F);
            GL11.glDepthMask(true);
            GL11.glClear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            // Far enough for the coarsest level's farthest corner seen from the camera, at any height.
            CloudLodLevel level = levels[levels.length - 1];
            double levelWidth = level.size * level.voxelSize;
            double levelHeight = level.heightUnits * CloudLodLevel.VOXEL_SIZE;
            double far = Math.sqrt(2.0D * levelWidth * levelWidth + levelHeight * levelHeight);
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            loadPerspective(fov, (float) width / height, 1.0F, (float) far);
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glLoadIdentity();
            GL11.glRotatef(pitch, 1.0F, 0.0F, 0.0F);
            GL11.glRotatef(yaw + 180.0F, 0.0F, 1.0F, 0.0F);
            mesh.draw(Vec3.createVectorHelper(1.0D, 1.0D, 1.0D), x, fieldY, z, frameTick);
        } finally {
            GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, previous);
            GL11.glMatrixMode(GL11.GL_PROJECTION);
            GL11.glPopMatrix();
            GL11.glMatrixMode(GL11.GL_MODELVIEW);
            GL11.glPopMatrix();
            GL11.glViewport(VIEWPORT.get(0), VIEWPORT.get(1), VIEWPORT.get(2), VIEWPORT.get(3));
        }
    }

    /** Replaces the current matrix with a perspective projection, like gluPerspective. */
    private static void loadPerspective(float fovY, float aspect, float near, float far) {
        float f = (float) (1.0D / Math.tan(Math.toRadians(fovY) / 2.0D));
        PROJECTION.clear();
        PROJECTION.put(f / aspect).put(0.0F).put(0.0F).put(0.0F);
        PROJECTION.put(0.0F).put(f).put(0.0F).put(0.0F);
        PROJECTION.put(0.0F).put(0.0F).put((far + near) / (near - far)).put(-1.0F);
        PROJECTION.put(0.0F).put(0.0F).put(2.0F * far * near / (near - far)).put(0.0F);
        PROJECTION.flip();
        GL11.glLoadMatrixf(PROJECTION);
    }

    private static void initialize() {
        initialized = true;
        if (!GL.getCapabilities().OpenGL43) {
            throw new IllegalStateException("OpenGL 4.3 is required (compute shaders, storage buffers, indirect draws)");
        }
        resolveProgram = Shaders.createComputeProgram("resolve.comp");
        generateProgram = Shaders.createComputeProgram("generate.comp", "noise.glsl");
        interpolateProgram = Shaders.createComputeProgram("interpolate.comp");
        meshScanProgram = Shaders.createComputeProgram("mesh_scan.comp");
        indirectCountCore = GL.getCapabilities().OpenGL46;
        indirectCount = indirectCountCore || GL.getCapabilities().GL_ARB_indirect_parameters;
        if (indirectCount) {
            compactProgram = Shaders.createComputeProgram("compact.comp");
        } else {
            CloudedHorizons.LOG.info("No glMultiDrawArraysIndirectCount: empty translucent commands are drawn too");
        }
        drawProgram = Shaders.createProgram("mesh.vsh", "mesh.fsh");
        types = new CloudTypeBuffers();
        regionBuffer = new CloudRegionBuffer();
    }

    /**
     * (Re)creates the levels ({@link #levelChunks}) and the mesh, with the programs that are compiled for the levels'
     * sizes (mesh.comp, order.comp).
     */
    private static void createLevels(int height) {
        if (levels != null) {
            for (CloudLodLevel level : levels) {
                level.delete();
            }
            mesh.delete();
            // The last level may share the others' programs.
            for (int i = 0; i < levels.length; i++) {
                if (i == 0 || meshPrograms[i] != meshPrograms[i - 1]) {
                    GL20.glDeleteProgram(meshPrograms[i]);
                    GL20.glDeleteProgram(orderPrograms[i]);
                }
            }
        }
        levelSize = Config.lodSize;
        levelDistance = Config.renderDistance;
        levelHeight = height;
        int[] chunks = levelChunks();
        levels = new CloudLodLevel[chunks.length];
        meshPrograms = new int[chunks.length];
        orderPrograms = new int[chunks.length];
        for (int i = 0; i < chunks.length; i++) {
            int size = chunks[i] * CloudLodLevel.CHUNK_SIZE;
            levels[i] = new CloudLodLevel(i, size, height);
            if (i > 0 && chunks[i] == chunks[i - 1]) {
                meshPrograms[i] = meshPrograms[i - 1];
                orderPrograms[i] = orderPrograms[i - 1];
            } else {
                String defines = "#define SIZE " + size + "\n";
                meshPrograms[i] = Shaders.createComputeProgramWithDefines(defines, "mesh.comp");
                orderPrograms[i] = Shaders.createComputeProgramWithDefines(defines, "order.comp");
            }
        }
        mesh = new CloudMesh(levels);
        if (GpuTimer.enabled) {
            logMemory();
        }
    }

    /** Fits the active types, within the face encoding's height limit, without enlarging ordinary low clouds. */
    private static int requiredHeight() {
        double top = CloudLodLevel.HEIGHT_STEP;
        for (CloudType type : state.types.values()) {
            top = Math.max(top, type.top());
        }
        int step = CloudLodLevel.HEIGHT_STEP;
        return Math.min(CloudLodLevel.MAX_HEIGHT_UNITS, (int) Math.ceil(top / step) * step);
    }

    /**
     * Sets the blend bands between neighbouring levels ({@link CloudLodLevel#blendOutEnd}): a level hands over to the
     * next coarser one at the distance it always covers, whatever its snapping (half its width minus one chunk, since
     * its centre can be one chunk off the camera), over {@link Config#lodBlend} inside that distance (at most all of
     * it). The bands are around the camera, not at the levels' edges, so the transition moves smoothly with the camera
     * instead of jumping when a level snaps.
     */
    private static void setBlendBands() {
        double blend = Config.lodBlend * CloudLodLevel.VOXEL_SIZE;
        for (int i = 0; i < levels.length; i++) {
            CloudLodLevel level = levels[i];
            if (i == levels.length - 1) {
                level.blendOutEnd = NO_BLEND;
                level.blendOutWidth = 1.0D;
            } else {
                double covered = level.size * level.voxelSize / 2.0D - CloudLodLevel.CHUNK_SIZE * level.voxelSize;
                level.blendOutEnd = covered;
                level.blendOutWidth = Math.min(blend, covered);
            }
            if (i == 0) {
                level.blendInStart = -NO_BLEND;
                level.blendInWidth = 1.0D;
            } else {
                CloudLodLevel finer = levels[i - 1];
                level.blendInStart = finer.blendOutEnd - finer.blendOutWidth;
                level.blendInWidth = finer.blendOutWidth;
            }
        }
    }

    /**
     * Chunks per side of each level, finest first, so the clouds reach {@link Config#renderDistance} whatever the LOD
     * size. Each level is twice as wide as the one before; the levels are {@link Config#lodSize} chunks wide, as many
     * as are needed for the coarsest to reach the distance (at most up to level 3, the coarsest level with whole
     * workgroups of layers). The last level is then sized to the distance instead: stretched where the levels of the
     * LOD size fall short, shrunk where they overshoot. Its centre snaps to two of its chunks, so it can be one chunk
     * off the camera: it gets one chunk more on each side. It must still contain the finer level (half the LOD size in
     * its chunks, plus one chunk of snapping on each side) and fit the mesher (at most 32 chunks); if the distance
     * needs more, another level is added, and beyond level 3 the distance is cut short.
     */
    private static int[] levelChunks() {
        int lodSize = Config.lodSize;
        int reach = Config.renderDistance * CloudLodLevel.VOXEL_SIZE;
        int count = 1;
        while (count < MAX_LEVELS && lodSize * chunkBlocks(count - 1) / 2 < reach) {
            count++;
        }
        while (count < MAX_LEVELS && lastLevelChunks(count, reach) > MAX_LEVEL_CHUNKS) {
            count++;
        }
        int[] chunks = new int[count];
        Arrays.fill(chunks, lodSize);
        int last = lastLevelChunks(count, reach);
        if (count > 1) {
            last = Math.max(last, (lodSize + 1) / 2 + 2);
        }
        chunks[count - 1] = Math.min(MAX_LEVEL_CHUNKS, last);
        return chunks;
    }

    /** Chunks the last of {@code count} levels needs to reach {@code reach} blocks from the camera. */
    private static int lastLevelChunks(int count, int reach) {
        int chunkBlocks = chunkBlocks(count - 1);
        return 2 * ((reach + chunkBlocks - 1) / chunkBlocks + 1);
    }

    /** Width of a chunk of the level in blocks. */
    private static int chunkBlocks(int level) {
        return CloudLodLevel.CHUNK_SIZE * (CloudLodLevel.VOXEL_SIZE << level);
    }

    /**
     * Called once per unpaused client tick (see {@link CloudTicker}): advances the ticks and the morph time. While the
     * clouds morph or the regions move, the voxels are interpolated and remeshed on the next frame, so once per tick,
     * not per frame, or less often ({@link #ticksBetweenMeshes}): the changes per tick are far below one opacity step,
     * so the steps do not show.
     */
    static void tick() {
        GpuTimer.tick();
        ticks += 1.0D;
        CloudBenchmark.tick(ticks);
        double eased = correction * EASE;
        correction -= eased;
        double morphStep = morphSpeed() * CloudTime.UNITS_PER_TICK + eased;
        morphTime += morphStep;
        // The preview's field does not change with the clocks (see previewing).
        if ((morphStep != 0.0D || regionSpeed() != 0.0D) && !previewing()) {
            ticksSinceMesh++;
            if (ticksSinceMesh > ticksBetweenMeshes()) {
                ticksSinceMesh = 0;
                morphed = true;
            }
        }
    }

    /**
     * The server's morph time and speeds arrived (on the client thread: 1.7.10 handles packets from the main loop).
     * The difference is eased out over the next ticks, unless this is the first message, a speed changed (the snapshots
     * ahead were generated for the old one) or the difference is too large; then the morph time jumps and the
     * snapshots start over.
     */
    public static void receiveTime(double serverMorphTime, double morphSpeed, double regionSpeed) {
        // The benchmark runs on its own clock; the next message after it syncs again (benchmarkEnded).
        if (CloudBenchmark.active()) {
            return;
        }
        double error = serverMorphTime - morphTime;
        double maxEased = MAX_EASED_TICKS * Math.abs(morphSpeed) * CloudTime.UNITS_PER_TICK;
        boolean speedChanged = morphSpeed != serverMorphSpeed || regionSpeed != serverRegionSpeed;
        if (!synced || speedChanged || Math.abs(error) > maxEased) {
            morphTime = serverMorphTime;
            correction = 0.0D;
            serverMorphSpeed = morphSpeed;
            serverRegionSpeed = regionSpeed;
            synced = true;
            fieldChanged();
        } else {
            correction = error;
        }
    }

    /**
     * A cloud state from the server arrived: the clouds take it from the next frame on (see {@link #currentState}). Its
     * regions' ages are as they were when it was sent; they count on from this tick (see {@link #regionAgeAt}).
     */
    public static void receiveCloudState(CloudState state) {
        serverState = state;
        stateTick = ticks;
    }

    /**
     * Switches {@code /clouds preview} on, centred on the given point in world coordinates, or off. While on, the
     * world shows one standing region of the preview's type ({@link Config#cloudType}), {@link #WORLD_PREVIEW_SIZE}
     * wide, in place of the world's regions. Only on this client. Returns whether it is on now.
     */
    static boolean toggleWorldPreview(double x, double z) {
        if (worldPreviewCentre != null) {
            worldPreviewCentre = null;
            return false;
        }
        worldPreviewCentre = new double[] { x, z };
        return true;
    }

    /**
     * Restarts the morph time at 0 for the benchmark, on a tick of the snapshot grid: the snapshots start over, the
     * same in every run.
     */
    static void restartMorphTime() {
        morphTime = 0.0D;
        correction = 0.0D;
        fieldChanged();
    }

    /** The benchmark ended: the next server message sets the morph time again, and the world's clouds come back. */
    static void benchmarkEnded() {
        synced = false;
        correction = 0.0D;
        fieldChanged();
    }

    /** Whether the server has the mod: it sent a cloud state. */
    static boolean hasServerState() {
        return serverState != null;
    }

    /**
     * Whether the config screen's preview is being drawn: in this frame or the last one, so the screen reopening
     * after a button press does not switch back and forth. Then the clouds show the preview's field instead of the
     * world's regions: one region of the edited type ({@link Config#cloudType}) and the configured size, centred on
     * the world origin and standing still, with the levels on the origin too, so the preview stays put whatever the
     * regions and the player do. Its morph time is always 0, so its shapes do not change either, and a type always
     * looks the same in it. The world behind the screen shows it too, while the screen is open.
     */
    static boolean previewing() {
        return frames - previewFrame <= 1L;
    }

    /**
     * What shapes the clouds now. While the preview is drawn, its own field ({@link #previewing}). While
     * {@code /clouds preview} is on, its region ({@link #toggleWorldPreview}) in the world's seed. Without the mod on
     * the server, the local config's ({@link CloudState#fromConfig}). On a remote server, the server's state. When the
     * integrated server runs (singleplayer, or hosting a LAN game), its regions and seed with this side's types and
     * settings: it reads the same Config, but it stops ticking while a screen pauses the game, so the config screen's
     * edits would only arrive with its state after closing it. A changed state regenerates the field
     * ({@link #prepare}).
     */
    private static CloudState currentState() {
        if (CloudBenchmark.active()) {
            return CloudBenchmark.state();
        }
        if (previewing()) {
            // The preview's own field, in the world's seed if there is one.
            return CloudState.of(CloudState.fromConfig().regions, serverState != null ? serverState.seed : Config.seed);
        }
        if (worldPreviewCentre != null) {
            CloudRegion region = CloudRegion.spawn(
                    Config.cloudTypeId,
                    worldPreviewCentre[0],
                    worldPreviewCentre[1],
                    WORLD_PREVIEW_SIZE,
                    WORLD_PREVIEW_SIZE,
                    0.0D,
                    0.0D,
                    0.0D,
                    0.0D);
            int seed = serverState != null ? serverState.seed : Config.seed;
            return CloudState.of(Collections.singletonList(region), seed);
        }
        if (serverState == null) {
            return CloudState.fromConfig();
        }
        if (Minecraft.getMinecraft().isSingleplayer()) {
            return CloudState.of(serverState.regions, serverState.seed);
        }
        return serverState;
    }

    /** Called while there is no world: the next server sends its own morph time, or none (then the client counts). */
    static void disconnected() {
        CloudBenchmark.cancel();
        synced = false;
        correction = 0.0D;
        // Back to the local config, from the next frame on.
        serverState = null;
        worldPreviewCentre = null;
    }

    /**
     * Ticks left out between two interpolations and remeshes while the clouds morph: {@link Config#ticksBetweenMeshes},
     * but at most one snapshot interval apart, since a longer jump starts the snapshots over.
     */
    static int ticksBetweenMeshes() {
        return Math.min(Config.ticksBetweenMeshes, Config.interpolationTicks - 1);
    }

    /** The morph speed in effect: the server's while {@link #synced}, else {@link Config#morphSpeed}. */
    static double morphSpeed() {
        if (CloudBenchmark.active()) {
            return CloudBenchmark.MORPH_SPEED;
        }
        return synced ? serverMorphSpeed : Config.morphSpeed;
    }

    /** The region speed in effect: the server's while {@link #synced}, else {@link Config#regionSpeed}. */
    static double regionSpeed() {
        if (CloudBenchmark.active()) {
            return 0.0D;
        }
        return synced ? serverRegionSpeed : Config.regionSpeed;
    }

    /**
     * Ticks between two noise snapshots: {@link Config#interpolationTicks}, a setting of this client, on a grid of its
     * multiples of this client's ticks. 0 while the morph time does not advance and the regions do not age (both
     * speeds 0), and for the preview's field: then the clouds do not change, and the snapshots stay as they are.
     */
    static double snapshotStep() {
        if (previewing()) {
            return 0.0D;
        }
        return morphSpeed() != 0.0D || regionSpeed() != 0.0D ? Config.interpolationTicks : 0.0D;
    }

    /**
     * A region's age at one of this client's ticks: its age in the state, which counts on by the region speed from the
     * tick the state arrived. The server sends the state again with every morph time message, so it stays in step.
     */
    static double regionAgeAt(CloudRegion region, double tick) {
        return region.age + (tick - stateTick) * regionSpeed();
    }

    /**
     * The smallest rectangle in voxels (min x, min z, max x, max z, rounded out to whole voxels) around the living
     * regions at full size at two of this client's ticks, so also at every tick between them: a region moves in a
     * straight line. Widened by {@code margin} voxels on every side (a level's snapping, see
     * {@link CloudRegionBuffer#snap}). Null when none lives at either.
     */
    static int[] regionBounds(List<CloudRegion> regions, double fromTick, double toTick, double margin) {
        double[] bounds = { Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY,
                Double.NEGATIVE_INFINITY };
        boolean any = false;
        for (CloudRegion region : regions) {
            for (double tick : new double[] { fromTick, toTick }) {
                double age = regionAgeAt(region, tick);
                if (region.expiredAt(age)) {
                    continue;
                }
                double[] rect = region.rectAt(age, true);
                bounds[0] = Math.min(bounds[0], rect[0]);
                bounds[1] = Math.min(bounds[1], rect[1]);
                bounds[2] = Math.max(bounds[2], rect[2]);
                bounds[3] = Math.max(bounds[3], rect[3]);
                any = true;
            }
        }
        if (!any) {
            return null;
        }
        return new int[] { (int) Math.floor(bounds[0] - margin), (int) Math.floor(bounds[1] - margin),
                (int) Math.ceil(bounds[2] + margin), (int) Math.ceil(bounds[3] + margin) };
    }

    /** The farthest any of the regions moves over the given ticks, in level-0 voxels. */
    static double maxRegionMotion(List<CloudRegion> regions, double ticks) {
        double motion = 0.0D;
        for (CloudRegion region : regions) {
            motion = Math.max(motion, Math.abs(region.speed * regionSpeed() * ticks));
        }
        return motion;
    }

    /**
     * The morph time at one of this client's ticks, from the current morph time and speed. A snapshot at a tick ahead
     * gets the morph time it will have then. Always 0 for the preview's field (see {@link #previewing}).
     */
    static double morphTimeAt(double tick) {
        if (previewing()) {
            return 0.0D;
        }
        return morphTime + (tick - ticks) * morphSpeed() * CloudTime.UNITS_PER_TICK;
    }

    /**
     * A morph time folded into 0..{@link #MAX_NOISE_TIME}, so the float in the shader keeps its precision over long
     * sessions: it runs up and down (a triangle wave) instead of wrapping, so the clouds never jump; every
     * MAX_NOISE_TIME units they just morph backwards for a while (5.6 hours of play at the default speed).
     */
    static double noiseTime(double time) {
        // Floor-based modulo: also in 0..2 * MAX_NOISE_TIME for negative speeds, where % would go negative.
        double period = 2.0D * MAX_NOISE_TIME;
        double folded = time - Math.floor(time / period) * period;
        return MAX_NOISE_TIME - Math.abs(MAX_NOISE_TIME - folded);
    }
}
