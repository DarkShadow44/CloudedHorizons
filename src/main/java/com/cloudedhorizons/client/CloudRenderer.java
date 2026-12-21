package com.cloudedhorizons.client;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Random;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.entity.EntityLivingBase;
import net.minecraft.util.MathHelper;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;
import org.lwjgl.opengl.GL40;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;

import com.cloudedhorizons.CloudType;
import com.cloudedhorizons.CloudedHorizons;
import com.cloudedhorizons.Config;
import com.cloudedhorizons.NoiseLayer;

/**
 * GPU cloud renderer (needs OpenGL 4.3). On the first frame:
 * <ol>
 * <li>Generation: a compute shader writes the voxel field into a 3D texture.</li>
 * <li>Meshing: a compute shader turns the voxels into faces, one quad per cloud voxel side that is not covered by an
 * opaque neighbour, in an opaque list per chunk and a translucent list per row of voxels (in X order), with an
 * indirect draw command each. It counts the faces first, places the lists after each other, then writes them.</li>
 * </ol>
 * Every frame, the opaque faces are drawn, then the translucent ones back to front with alpha blending: a compute
 * shader writes their draw commands in an order that follows from the camera's voxel (see order.comp).
 */
public final class CloudRenderer {

    /** Voxel size in blocks. */
    private static final int VOXEL_SIZE = 8;
    /**
     * Field size in voxels; must match the shaders (generate.comp, mesh.comp, order.comp). X and Z must be multiples
     * of {@link #CHUNK_SIZE}, X must match the mesher's workgroup size (one row; at most 1024 in GL 4.3), the layers a
     * multiple of 4 (generator workgroup) and at most 256 (face encoding).
     */
    private static final int SIZE_X = 512;
    private static final int SIZE_Z = 512;
    private static final int LAYERS = 32;
    /** Chunk size in voxels along X and Z; must match mesh.comp. Each chunk has its own lists and draw commands. */
    static final int CHUNK_SIZE = 32;
    private static final int CHUNKS = (SIZE_X / CHUNK_SIZE) * (SIZE_Z / CHUNK_SIZE);
    /** Rows of voxels along X (one per layer and Z); each has its own translucent list. */
    private static final int ROWS = LAYERS * SIZE_Z;
    /** Mirror values: entry 0 (always forward), then two per row for the back-to-front order. */
    private static final int MIRRORS = 1 + 2 * ROWS;
    /** World position of the field's minimum corner in blocks, centred on the world origin. */
    private static final int ORIGIN_X = -SIZE_X * VOXEL_SIZE / 2;
    private static final int ORIGIN_Z = -SIZE_Z * VOXEL_SIZE / 2;
    /**
     * Faces in both lists together. A voxel has at most 6 faces and is in only one list, so the face buffer can never
     * overflow (8 bytes per face).
     */
    private static final long MAX_FACES = (long) SIZE_X * SIZE_Z * LAYERS * 6L;
    /**
     * DrawArraysIndirectCommands (count, instanceCount, first, baseInstance) with zero counts: all chunks' opaque
     * commands, then all rows' translucent commands. The mesher's count pass adds to the counts, and mesh_scan.comp
     * sets the first vertices.
     */
    private static final IntBuffer COMMANDS = GLAllocation.createDirectIntBuffer((CHUNKS + ROWS) * 4);

    static {
        for (int i = 0; i < CHUNKS + ROWS; i++) {
            COMMANDS.put(0).put(1).put(0).put(0);
        }
        COMMANDS.flip();
    }

    private static boolean initialized;
    private static boolean failed;
    /** Set when a setting of the field changes; the field is regenerated and remeshed on the next frame. */
    private static boolean fieldDirty = true;
    /** Noise time units per second of game time at morph speed 1, so the speed reads as 1 by default. */
    private static final double MORPH_UNITS_PER_SECOND = 0.005D;
    /** Position on the noise's time axis, advanced by morph speed * MORPH_UNITS_PER_SECOND per second of game time. */
    private static double morphTime;
    /** Largest noise time passed to the shader; near 1000 a float still resolves well below one tick's step. */
    private static final double MAX_NOISE_TIME = 1000.0D;
    /** Range of the seed's offset in noise units; both noises repeat every 289 units, so larger adds nothing. */
    private static final double SEED_RANGE = 289.0D;

    private static int generateProgram;
    private static int meshProgram;
    private static int meshScanProgram;
    private static int orderProgram;
    private static int drawProgram;
    /** The vertex array of the face draws: only the instanced mirror attribute (see mesh.vsh). */
    private static int faceVao;
    /** Voxel field, R8, layout (x, z, y). */
    private static int voxelTexture;
    /**
     * Faces (uvec2 each; all opaque lists, then all translucent lists), their indirect draw commands, the mesher's
     * write cursors (one uint per command), and per voxel the translucent faces before it in its row; see mesh.comp.
     */
    private static int faceBuffer;
    private static int drawBuffer;
    private static int cursorBuffer;
    private static int rowOffsetBuffer;
    /**
     * The translucent draw commands in back-to-front order (two per row), written every frame by order.comp, and the
     * mirror value per draw command, read by mesh.vsh at the command's baseInstance. Entry 0 of the mirror values is
     * always 0 (forward), for the commands with baseInstance 0; order.comp writes the others.
     */
    private static int orderedBuffer;
    private static int mirrorBuffer;
    /** The field's chunks, in the mesher's chunk order (row by row along X). */
    private static CloudChunk[] chunks;
    /** One {@link CloudChunk} record per chunk; see mesh.vsh. */
    private static int chunkBuffer;

    private static final GpuTimer GENERATE_TIMER = new GpuTimer("field generate");
    private static final GpuTimer MESH_TIMER = new GpuTimer("field mesh");
    private static final GpuTimer OPAQUE_TIMER = new GpuTimer("opaque faces");
    private static final GpuTimer ORDER_TIMER = new GpuTimer("translucent order");
    private static final GpuTimer TRANSLUCENT_TIMER = new GpuTimer("translucent faces");

    private static final FloatBuffer MODELVIEW = GLAllocation.createDirectFloatBuffer(16);
    private static final FloatBuffer PROJECTION = GLAllocation.createDirectFloatBuffer(16);

    private CloudRenderer() {}

    /**
     * The far plane the world projection needs so that no cloud is clipped: the distance from the camera to the
     * field's farthest corner, plus a margin for the camera's movement within the frame (the projection is set up
     * from the entity's tick position, not the interpolated one). 0 when the clouds are off.
     */
    public static float getRequiredFarPlane() {
        EntityLivingBase camera = Minecraft.getMinecraft().renderViewEntity;
        if (!Config.enabled || failed || camera == null) {
            return 0.0F;
        }
        double dx = Math.max(Math.abs(camera.posX - ORIGIN_X), Math.abs(camera.posX - ORIGIN_X - SIZE_X * VOXEL_SIZE));
        double dz = Math.max(Math.abs(camera.posZ - ORIGIN_Z), Math.abs(camera.posZ - ORIGIN_Z - SIZE_Z * VOXEL_SIZE));
        double fieldY = camera.posY - Config.cloudHeight;
        double dy = Math.max(Math.abs(fieldY), Math.abs(fieldY - LAYERS * VOXEL_SIZE));
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz) + 2.0F * VOXEL_SIZE;
    }

    /** Call after changing a setting that affects the voxel field. */
    public static void fieldChanged() {
        fieldDirty = true;
    }

    public static void render(Minecraft mc, World world, float partialTicks) {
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
            if (!initialized) {
                try {
                    initialize();
                } catch (RuntimeException e) {
                    failed = true;
                    CloudedHorizons.LOG.error("GPU cloud initialisation failed, clouds disabled", e);
                    return;
                }
            }
            if (fieldDirty) {
                fieldDirty = false;
                GENERATE_TIMER.begin();
                generate();
                GENERATE_TIMER.end();
                MESH_TIMER.begin();
                buildMesh();
                MESH_TIMER.end();
            }
            // Like vanilla renderClouds. RenderManager.renderPosX is not set yet for this frame when the clouds are drawn
            // below Y 128 (before the entities).
            EntityLivingBase camera = mc.renderViewEntity;
            double cameraX = camera.lastTickPosX + (camera.posX - camera.lastTickPosX) * partialTicks;
            double cameraY = camera.lastTickPosY + (camera.posY - camera.lastTickPosY) * partialTicks;
            double cameraZ = camera.lastTickPosZ + (camera.posZ - camera.lastTickPosZ) * partialTicks;
            draw(world.getCloudColour(partialTicks), cameraX, cameraY, cameraZ);
        } finally {
            GL20.glUseProgram(program);
            GL30.glBindVertexArray(vao);
            GL11.glPopAttrib();
            // Vanilla renderClouds leaves the current colour white, and the code after it may rely on that.
            GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    private static void initialize() {
        initialized = true;
        if (!GL.getCapabilities().OpenGL43) {
            throw new IllegalStateException("OpenGL 4.3 is required (compute shaders, storage buffers, indirect draws)");
        }
        generateProgram = Shaders.createComputeProgram("generate.comp", "noise.glsl");
        meshProgram = Shaders.createComputeProgram("mesh.comp");
        meshScanProgram = Shaders.createComputeProgram("mesh_scan.comp");
        orderProgram = Shaders.createComputeProgram("order.comp");
        drawProgram = Shaders.createProgram("mesh.vsh", "mesh.fsh");
        voxelTexture = createVoxelTexture();
        faceBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, faceBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, MAX_FACES * 8L, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        // No initial data: mesh_scan.comp resets the cursors before every write pass.
        cursorBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, cursorBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, (CHUNKS + ROWS) * 4L, GL15.GL_DYNAMIC_DRAW);
        rowOffsetBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, rowOffsetBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, (long) ROWS * SIZE_X * 4L, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        drawBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, drawBuffer);
        GL15.glBufferData(GL40.GL_DRAW_INDIRECT_BUFFER, COMMANDS, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
        chunks = createChunks();
        chunkBuffer = createChunkBuffer();
        orderedBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, orderedBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, 2L * ROWS * 16L, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        mirrorBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, mirrorBuffer);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, GLAllocation.createDirectIntBuffer(MIRRORS), GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        faceVao = createFaceVao();
    }

    /**
     * A vertex array with one attribute: the command's mirror value, instanced, so each command reads the value at its
     * baseInstance (see mesh.vsh).
     */
    private static int createFaceVao() {
        int vao = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(vao);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, mirrorBuffer);
        GL30.glVertexAttribIPointer(0, 1, GL11.GL_UNSIGNED_INT, 4, 0L);
        GL33.glVertexAttribDivisor(0, 1);
        GL20.glEnableVertexAttribArray(0);
        GL30.glBindVertexArray(0);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        return vao;
    }

    private static CloudChunk[] createChunks() {
        int chunksX = SIZE_X / CHUNK_SIZE;
        CloudChunk[] result = new CloudChunk[CHUNKS];
        for (int i = 0; i < CHUNKS; i++) {
            int x = ORIGIN_X + i % chunksX * CHUNK_SIZE * VOXEL_SIZE;
            int z = ORIGIN_Z + i / chunksX * CHUNK_SIZE * VOXEL_SIZE;
            result[i] = new CloudChunk(x, 0, z, VOXEL_SIZE);
        }
        return result;
    }

    private static int createChunkBuffer() {
        IntBuffer records = GLAllocation.createDirectIntBuffer(CHUNKS * CloudChunk.RECORD_BYTES / 4);
        for (CloudChunk chunk : chunks) {
            chunk.writeRecord(records);
        }
        records.flip();
        int buffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, records, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        return buffer;
    }

    private static int createVoxelTexture() {
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, texture);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GL12.glTexImage3D(
                GL12.GL_TEXTURE_3D,
                0,
                GL30.GL_R8,
                SIZE_X,
                SIZE_Z,
                LAYERS,
                0,
                GL11.GL_RED,
                GL11.GL_UNSIGNED_BYTE,
                (ByteBuffer) null);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
        return texture;
    }

    /**
     * Called once per unpaused client tick (see {@link CloudTicker}): advances the morph time by one tick. While the
     * clouds morph, the whole field is regenerated and remeshed on the next frame, so once per tick, not per frame:
     * the changes per tick are far below one opacity step, so the steps do not show.
     */
    static void tick() {
        if (Config.morphSpeed != 0.0D) {
            morphTime += Config.morphSpeed * MORPH_UNITS_PER_SECOND / 20.0D;
            fieldDirty = true;
        }
    }

    /**
     * The morph time folded into 0..{@link #MAX_NOISE_TIME}, so the float in the shader keeps its precision over long
     * sessions: it runs up and down (a triangle wave) instead of wrapping, so the clouds never jump; every
     * MAX_NOISE_TIME units they just morph backwards for a while (56 hours of play at the default speed).
     */
    private static double noiseTime() {
        // Floor-based modulo: also in 0..2 * MAX_NOISE_TIME for negative speeds, where % would go negative.
        double period = 2.0D * MAX_NOISE_TIME;
        double folded = morphTime - Math.floor(morphTime / period) * period;
        return MAX_NOISE_TIME - Math.abs(MAX_NOISE_TIME - folded);
    }

    /** Fills the voxel texture (see generate.comp). */
    private static void generate() {
        // Layered: bind the whole 3D texture, not a single 2D layer, so one dispatch writes every voxel.
        GL42.glBindImageTexture(0, voxelTexture, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R8);
        GL20.glUseProgram(generateProgram);
        GL20.glUniform1f(GL20.glGetUniformLocation(generateProgram, "uSoftness"), (float) Config.softness);
        GL20.glUniform1f(GL20.glGetUniformLocation(generateProgram, "uTime"), (float) noiseTime());
        GL20.glUniform1i(GL20.glGetUniformLocation(generateProgram, "uPsrdNoise"), Config.psrdNoise ? 1 : 0);
        // java.util.Random's sequence is fixed by its specification, so a seed gives the same offset everywhere.
        Random seedRandom = new Random(Config.seed);
        GL20.glUniform3f(
                GL20.glGetUniformLocation(generateProgram, "uSeedOffset"),
                (float) (seedRandom.nextDouble() * SEED_RANGE),
                (float) (seedRandom.nextDouble() * SEED_RANGE),
                (float) (seedRandom.nextDouble() * SEED_RANGE));
        CloudType cloudType = Config.cloudType;
        GL20.glUniform1f(GL20.glGetUniformLocation(generateProgram, "uCutoff"), (float) cloudType.cutoff);
        GL20.glUniform1i(GL20.glGetUniformLocation(generateProgram, "uNoiseLayers"), cloudType.noiseLayers.size());
        for (int i = 0; i < cloudType.noiseLayers.size(); i++) {
            NoiseLayer layer = cloudType.noiseLayers.get(i);
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(generateProgram, "uLayerScale[" + i + "]"),
                    (float) layer.scaleX,
                    (float) layer.scaleY,
                    (float) layer.scaleZ);
            GL20.glUniform2f(
                    GL20.glGetUniformLocation(generateProgram, "uLayerMulOffset[" + i + "]"),
                    (float) layer.multiplier,
                    (float) layer.offset);
            GL20.glUniform2f(
                    GL20.glGetUniformLocation(generateProgram, "uLayerBand[" + i + "]"),
                    (float) layer.bottom,
                    (float) layer.height);
            GL20.glUniform2f(
                    GL20.glGetUniformLocation(generateProgram, "uLayerFade[" + i + "]"),
                    (float) layer.fadeBottom,
                    (float) layer.fadeTop);
        }
        GL43.glDispatchCompute(SIZE_X / 8, SIZE_Z / 8, LAYERS / 4);
        // The voxels are read by the mesher through texelFetch.
        GL42.glMemoryBarrier(GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
        GL42.glBindImageTexture(0, 0, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R8);
    }

    /** Builds the face buffer and the draw commands from the voxel texture (see mesh.comp). */
    private static void buildMesh() {
        // Start both lists empty again.
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, drawBuffer);
        GL15.glBufferSubData(GL40.GL_DRAW_INDIRECT_BUFFER, 0L, COMMANDS);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, voxelTexture);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, faceBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, drawBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, cursorBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, rowOffsetBuffer);
        int count = GL20.glGetUniformLocation(meshProgram, "uCount");

        // Count the faces of each list. One workgroup per row.
        GL20.glUseProgram(meshProgram);
        GL20.glUniform1i(count, 1);
        GL43.glDispatchCompute(1, SIZE_Z, LAYERS);
        GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);

        // Place the lists after each other and reset the cursors.
        GL20.glUseProgram(meshScanProgram);
        GL43.glDispatchCompute(1, 1, 1);
        GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);

        // Write the faces into their lists.
        GL20.glUseProgram(meshProgram);
        GL20.glUniform1i(count, 0);
        GL43.glDispatchCompute(1, SIZE_Z, LAYERS);
        // The faces are read by the vertex shader, the draw commands by the indirect draws.
        GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT | GL42.GL_COMMAND_BARRIER_BIT);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, 0);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
    }

    private static void draw(Vec3 colour, double cameraX, double cameraY, double cameraZ) {
        GL11.glGetFloatv(GL11.GL_MODELVIEW_MATRIX, MODELVIEW);
        GL11.glGetFloatv(GL11.GL_PROJECTION_MATRIX, PROJECTION);

        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_CULL_FACE);

        GL20.glUseProgram(drawProgram);
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(drawProgram, "uProj"), false, PROJECTION);
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(drawProgram, "uView"), false, MODELVIEW);
        // The camera in field coordinates (Y from the field bottom), split into whole blocks and the remainder.
        double fieldY = cameraY - Config.cloudHeight;
        int blockX = MathHelper.floor_double(cameraX);
        int blockY = MathHelper.floor_double(fieldY);
        int blockZ = MathHelper.floor_double(cameraZ);
        GL20.glUniform3i(GL20.glGetUniformLocation(drawProgram, "uCameraBlock"), blockX, blockY, blockZ);
        GL20.glUniform3f(
                GL20.glGetUniformLocation(drawProgram, "uCameraFraction"),
                (float) (cameraX - blockX),
                (float) (fieldY - blockY),
                (float) (cameraZ - blockZ));
        GL20.glUniform1f(GL20.glGetUniformLocation(drawProgram, "uFieldHeight"), LAYERS * VOXEL_SIZE);
        GL20.glUniform3f(
                GL20.glGetUniformLocation(drawProgram, "uColour"),
                (float) colour.xCoord,
                (float) colour.yCoord,
                (float) colour.zCoord);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, faceBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, chunkBuffer);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, drawBuffer);
        GL30.glBindVertexArray(faceVao);
        // The opaque commands, 16 bytes each.
        OPAQUE_TIMER.begin();
        GL43.glMultiDrawArraysIndirect(GL11.GL_TRIANGLES, 0L, CHUNKS, 16);
        OPAQUE_TIMER.end();

        // Translucent faces: back to front (see order.comp), alpha blending, tested against the terrain and the opaque
        // faces but not writing depth.
        ORDER_TIMER.begin();
        writeOrderedCommands(cameraX, fieldY, cameraZ);
        ORDER_TIMER.end();
        GL20.glUseProgram(drawProgram);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, chunkBuffer);
        GL11.glEnable(GL11.GL_BLEND);
        GL14.glBlendFuncSeparate(
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDepthMask(false);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, orderedBuffer);
        TRANSLUCENT_TIMER.begin();
        GL43.glMultiDrawArraysIndirect(GL11.GL_TRIANGLES, 0L, 2 * ROWS, 16);
        TRANSLUCENT_TIMER.end();
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, 0);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
    }

    /** Writes the translucent draw commands in back-to-front order for the camera (see order.comp). */
    private static void writeOrderedCommands(double cameraX, double fieldY, double cameraZ) {
        GL20.glUseProgram(orderProgram);
        GL20.glUniform3i(
                GL20.glGetUniformLocation(orderProgram, "uCameraVoxel"),
                MathHelper.floor_double((cameraX - ORIGIN_X) / VOXEL_SIZE),
                MathHelper.floor_double(fieldY / VOXEL_SIZE),
                MathHelper.floor_double((cameraZ - ORIGIN_Z) / VOXEL_SIZE));
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, drawBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, rowOffsetBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, orderedBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 4, mirrorBuffer);
        GL43.glDispatchCompute((ROWS + 63) / 64, 1, 1);
        // The commands are read by the indirect draw, the mirror values as a vertex attribute.
        GL42.glMemoryBarrier(GL42.GL_COMMAND_BARRIER_BIT | GL42.GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 4, 0);
    }
}
