package com.cloudedhorizons.client;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Random;

import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.util.MathHelper;
import net.minecraft.util.Vec3;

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
import com.cloudedhorizons.Config;
import com.cloudedhorizons.NoiseLayer;

/**
 * One LOD level of the clouds: a grid of voxels of one size, made of chunks ({@link CloudChunk}), with its mesh and
 * all its GPU objects. The chunks share the level's textures, so faces are culled across chunk borders, and its face
 * buffer and draw commands, so a level is drawn with one draw per list. The programs, the morph time and the GPU
 * timers are shared ({@link CloudRenderer}).
 * <ol>
 * <li>Generation: compute shaders write noise snapshots and interpolate the voxels between them (see
 * {@link #update}).</li>
 * <li>Meshing: a compute shader turns the voxels into faces, one quad per cloud voxel side that is not covered by an
 * opaque neighbour, in an opaque list per chunk and a translucent list per row of voxels (in X order), with an
 * indirect draw command each. It counts the faces first, places the lists after each other, then writes them.</li>
 * <li>Drawing: the opaque faces, then the translucent ones back to front with alpha blending: a compute shader writes
 * their draw commands in an order that follows from the camera's voxel (see order.comp).</li>
 * </ol>
 */
final class CloudLodLevel {

    /** Voxel size in blocks. */
    static final int VOXEL_SIZE = 8;
    /**
     * Field size in voxels; must match the shaders (generate.comp, mesh.comp, order.comp). X and Z must be multiples
     * of {@link #CHUNK_SIZE}, X must match the mesher's workgroup size (one row; at most 1024 in GL 4.3), the layers a
     * multiple of 4 (generator workgroup) and at most 256 (face encoding).
     */
    static final int SIZE_X = 512;
    static final int SIZE_Z = 512;
    static final int LAYERS = 32;
    /** Chunk size in voxels along X and Z; must match mesh.comp. Each chunk has its own lists and draw commands. */
    static final int CHUNK_SIZE = 32;
    private static final int CHUNKS = (SIZE_X / CHUNK_SIZE) * (SIZE_Z / CHUNK_SIZE);
    /** Rows of voxels along X (one per layer and Z); each has its own translucent list. */
    private static final int ROWS = LAYERS * SIZE_Z;
    /** Mirror values: entry 0 (always forward), then two per row for the back-to-front order. */
    private static final int MIRRORS = 1 + 2 * ROWS;
    /** World position of the field's minimum corner in blocks, centred on the world origin. */
    static final int ORIGIN_X = -SIZE_X * VOXEL_SIZE / 2;
    static final int ORIGIN_Z = -SIZE_Z * VOXEL_SIZE / 2;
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

    /** Range of the seed's offset in noise units; both noises repeat every 289 units, so larger adds nothing. */
    private static final double SEED_RANGE = 289.0D;

    private static final FloatBuffer MODELVIEW = GLAllocation.createDirectFloatBuffer(16);
    private static final FloatBuffer PROJECTION = GLAllocation.createDirectFloatBuffer(16);

    /** Set when a setting of the field changes; the snapshots are generated again before the field is drawn next. */
    private boolean dirty = true;
    /** The morph time of the last {@link #update}. */
    private double morphTime;
    /** The vertex array of the face draws: only the instanced mirror attribute (see mesh.vsh). */
    private int faceVao;
    /** Voxel field, R8, layout (x, z, y). */
    private int voxelTexture;
    /**
     * Three noise snapshots, R16F, layout (x, z, y): the summed noise at {@link #fromMorphTime} and
     * {@link #toMorphTime}, both complete, which the voxels are interpolated between (see interpolate.comp), and the
     * one after them at {@link #nextMorphTime}, generated a few rows per tick while the clouds morph ({@link #nextRows}
     * done). When the morph time reaches the second, they move on by one: the third must be complete by then.
     */
    private int noiseFromTexture;
    private int noiseToTexture;
    private int noiseNextTexture;
    private double fromMorphTime;
    private double toMorphTime;
    private double nextMorphTime;
    private int nextRows;
    /**
     * Faces (uvec2 each; all opaque lists, then all translucent lists), their indirect draw commands, the mesher's
     * write cursors (one uint per command), and per voxel the translucent faces before it in its row; see mesh.comp.
     */
    private int faceBuffer;
    private int drawBuffer;
    private int cursorBuffer;
    private int rowOffsetBuffer;
    /**
     * The translucent draw commands in back-to-front order (two per row), written every frame by order.comp, and the
     * mirror value per draw command, read by mesh.vsh at the command's baseInstance. Entry 0 of the mirror values is
     * always 0 (forward), for the commands with baseInstance 0; order.comp writes the others.
     */
    private int orderedBuffer;
    private int mirrorBuffer;
    /** The field's chunks, in the mesher's chunk order (row by row along X). */
    private CloudChunk[] chunks;
    /** One {@link CloudChunk} record per chunk; see mesh.vsh. */
    private int chunkBuffer;

    /** Creates the field's GPU objects; needs a current GL 4.3 context (see {@link CloudRenderer}). */
    CloudLodLevel() {
        voxelTexture = createVoxelTexture(GL30.GL_R8);
        noiseFromTexture = createVoxelTexture(GL30.GL_R16F);
        noiseToTexture = createVoxelTexture(GL30.GL_R16F);
        noiseNextTexture = createVoxelTexture(GL30.GL_R16F);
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
    private int createFaceVao() {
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

    private CloudChunk[] createChunks() {
        int chunksX = SIZE_X / CHUNK_SIZE;
        CloudChunk[] result = new CloudChunk[CHUNKS];
        for (int i = 0; i < CHUNKS; i++) {
            int x = ORIGIN_X + i % chunksX * CHUNK_SIZE * VOXEL_SIZE;
            int z = ORIGIN_Z + i / chunksX * CHUNK_SIZE * VOXEL_SIZE;
            result[i] = new CloudChunk(x, 0, z, VOXEL_SIZE);
        }
        return result;
    }

    private int createChunkBuffer() {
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

    private static int createVoxelTexture(int internalFormat) {
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, texture);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GL12.glTexImage3D(
                GL12.GL_TEXTURE_3D,
                0,
                internalFormat,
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

    /** Call after changing a setting that affects the voxel field: both snapshots are generated again. */
    void markDirty() {
        dirty = true;
    }

    /**
     * Brings the field up to the morph time before it is drawn: after a setting changed, generates the snapshots from
     * scratch; after the morph time advanced ({@code morphed}), continues the snapshots. Either way, the voxels are
     * interpolated and remeshed.
     */
    void update(double time, boolean morphed) {
        morphTime = time;
        boolean voxelsChanged = dirty || morphed;
        if (dirty) {
            startSnapshots();
        } else if (morphed) {
            advanceSnapshots();
        }
        dirty = false;
        if (voxelsChanged) {
            CloudRenderer.INTERPOLATE_TIMER.begin();
            interpolate();
            CloudRenderer.INTERPOLATE_TIMER.end();
            buildMesh();
        }
    }

    private double interpolationFactor() {
        double span = toMorphTime - fromMorphTime;
        return span == 0.0D ? 0.0D : (morphTime - fromMorphTime) / span;
    }

    /**
     * Generates the first two snapshots completely, from the current morph time on, and starts the third; after a
     * setting changed.
     */
    private void startSnapshots() {
        fromMorphTime = morphTime;
        toMorphTime = morphTime + CloudRenderer.snapshotStep();
        nextMorphTime = toMorphTime + CloudRenderer.snapshotStep();
        CloudRenderer.GENERATE_TIMER.begin();
        generate(noiseFromTexture, fromMorphTime, 0, SIZE_Z);
        generate(noiseToTexture, toMorphTime, 0, SIZE_Z);
        CloudRenderer.GENERATE_TIMER.end();
        nextRows = 0;
    }

    /**
     * After the morph time advanced: generates the third snapshot as far as the interval has progressed, so it is
     * spread evenly over the interval's ticks, and moves on to the next interval when the morph time reaches the
     * second.
     */
    private void advanceSnapshots() {
        double factor = interpolationFactor();
        if (factor < 0.0D) {
            // The morph time went backwards past the first snapshot; start over from here.
            startSnapshots();
            return;
        }
        CloudRenderer.GENERATE_TIMER.begin();
        while (factor >= 1.0D) {
            // Finish the third snapshot and move on by one; the old first one is free for the new third.
            generate(noiseNextTexture, nextMorphTime, nextRows, SIZE_Z);
            int texture = noiseFromTexture;
            noiseFromTexture = noiseToTexture;
            noiseToTexture = noiseNextTexture;
            noiseNextTexture = texture;
            fromMorphTime = toMorphTime;
            toMorphTime = nextMorphTime;
            nextMorphTime = toMorphTime + CloudRenderer.snapshotStep();
            nextRows = 0;
            factor = interpolationFactor();
        }
        // Whole workgroups of rows (8, see generate.comp).
        int rows = Math.min(SIZE_Z, (int) Math.ceil(factor * SIZE_Z / 8.0D) * 8);
        generate(noiseNextTexture, nextMorphTime, nextRows, rows);
        nextRows = Math.max(nextRows, rows);
        CloudRenderer.GENERATE_TIMER.end();
    }

    /**
     * Writes the noise snapshot for a morph time into a noise texture, for the Z rows from {@code firstRow} up to (not
     * including) {@code endRow}, both multiples of 8 (see generate.comp).
     */
    private void generate(int texture, double snapshotMorphTime, int firstRow, int endRow) {
        if (endRow <= firstRow) {
            return;
        }
        int program = CloudRenderer.generateProgram;
        // Layered: bind the whole 3D texture, not a single 2D layer, so one dispatch writes every layer.
        GL42.glBindImageTexture(0, texture, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R16F);
        GL20.glUseProgram(program);
        float noiseTime = (float) CloudRenderer.noiseTime(snapshotMorphTime);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uTime"), noiseTime);
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uRowOffset"), firstRow);
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uPsrdNoise"), Config.psrdNoise ? 1 : 0);
        // java.util.Random's sequence is fixed by its specification, so a seed gives the same offset everywhere.
        Random seedRandom = new Random(Config.seed);
        GL20.glUniform3f(
                GL20.glGetUniformLocation(program, "uSeedOffset"),
                (float) (seedRandom.nextDouble() * SEED_RANGE),
                (float) (seedRandom.nextDouble() * SEED_RANGE),
                (float) (seedRandom.nextDouble() * SEED_RANGE));
        CloudType cloudType = Config.cloudType;
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uNoiseLayers"), cloudType.noiseLayers.size());
        for (int i = 0; i < cloudType.noiseLayers.size(); i++) {
            NoiseLayer layer = cloudType.noiseLayers.get(i);
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(program, "uLayerScale[" + i + "]"),
                    (float) layer.scaleX,
                    (float) layer.scaleY,
                    (float) layer.scaleZ);
            GL20.glUniform2f(
                    GL20.glGetUniformLocation(program, "uLayerMulOffset[" + i + "]"),
                    (float) layer.multiplier,
                    (float) layer.offset);
            GL20.glUniform2f(
                    GL20.glGetUniformLocation(program, "uLayerBand[" + i + "]"),
                    (float) layer.bottom,
                    (float) layer.height);
            GL20.glUniform2f(
                    GL20.glGetUniformLocation(program, "uLayerFade[" + i + "]"),
                    (float) layer.fadeBottom,
                    (float) layer.fadeTop);
        }
        GL43.glDispatchCompute(SIZE_X / 8, (endRow - firstRow) / 8, LAYERS / 4);
        // The noise is read by interpolate.comp through imageLoad.
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
        GL42.glBindImageTexture(0, 0, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R16F);
    }

    private void interpolate() {
        int program = CloudRenderer.interpolateProgram;
        GL42.glBindImageTexture(0, noiseFromTexture, 0, true, 0, GL15.GL_READ_ONLY, GL30.GL_R16F);
        GL42.glBindImageTexture(1, noiseToTexture, 0, true, 0, GL15.GL_READ_ONLY, GL30.GL_R16F);
        GL42.glBindImageTexture(2, voxelTexture, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R8);
        GL20.glUseProgram(program);
        float factor = (float) Math.max(0.0D, Math.min(1.0D, interpolationFactor()));
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uFactor"), factor);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uSoftness"), (float) Config.softness);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uCutoff"), (float) Config.cloudType.cutoff);
        GL43.glDispatchCompute(SIZE_X / 8, SIZE_Z / 8, LAYERS / 4);
        // The voxels are read by the mesher through texelFetch.
        GL42.glMemoryBarrier(GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
        GL42.glBindImageTexture(0, 0, 0, true, 0, GL15.GL_READ_ONLY, GL30.GL_R16F);
        GL42.glBindImageTexture(1, 0, 0, true, 0, GL15.GL_READ_ONLY, GL30.GL_R16F);
        GL42.glBindImageTexture(2, 0, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R8);
    }

    private void buildMesh() {
        int meshProgram = CloudRenderer.meshProgram;
        // Start both lists empty again.
        CloudRenderer.MESH_CLEAR_TIMER.begin();
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, drawBuffer);
        GL15.glBufferSubData(GL40.GL_DRAW_INDIRECT_BUFFER, 0L, COMMANDS);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
        CloudRenderer.MESH_CLEAR_TIMER.end();
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, voxelTexture);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, faceBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, drawBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, cursorBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, rowOffsetBuffer);
        int count = GL20.glGetUniformLocation(meshProgram, "uCount");

        // Count the faces of each list. One workgroup per row.
        CloudRenderer.MESH_COUNT_TIMER.begin();
        GL20.glUseProgram(meshProgram);
        GL20.glUniform1i(count, 1);
        GL43.glDispatchCompute(1, SIZE_Z, LAYERS);
        GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);
        CloudRenderer.MESH_COUNT_TIMER.end();

        // Place the lists after each other and reset the cursors.
        CloudRenderer.MESH_SCAN_TIMER.begin();
        GL20.glUseProgram(CloudRenderer.meshScanProgram);
        GL43.glDispatchCompute(1, 1, 1);
        GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);
        CloudRenderer.MESH_SCAN_TIMER.end();

        // Write the faces into their lists.
        CloudRenderer.MESH_WRITE_TIMER.begin();
        GL20.glUseProgram(meshProgram);
        GL20.glUniform1i(count, 0);
        GL43.glDispatchCompute(1, SIZE_Z, LAYERS);
        // The faces are read by the vertex shader, the draw commands by the indirect draws.
        GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT | GL42.GL_COMMAND_BARRIER_BIT);
        CloudRenderer.MESH_WRITE_TIMER.end();
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, 0);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
    }

    /** Draws the faces with the current matrices; the camera in field coordinates (Y from the field's bottom). */
    void draw(Vec3 colour, double cameraX, double fieldY, double cameraZ) {
        int drawProgram = CloudRenderer.drawProgram;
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
        // The camera, split into whole blocks and the remainder.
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
        CloudRenderer.OPAQUE_TIMER.begin();
        GL43.glMultiDrawArraysIndirect(GL11.GL_TRIANGLES, 0L, CHUNKS, 16);
        CloudRenderer.OPAQUE_TIMER.end();

        // Translucent faces: back to front (see order.comp), alpha blending, tested against the terrain and the opaque
        // faces but not writing depth.
        CloudRenderer.ORDER_TIMER.begin();
        writeOrderedCommands(cameraX, fieldY, cameraZ);
        CloudRenderer.ORDER_TIMER.end();
        GL20.glUseProgram(drawProgram);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, chunkBuffer);
        GL11.glEnable(GL11.GL_BLEND);
        GL14.glBlendFuncSeparate(
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDepthMask(false);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, orderedBuffer);
        CloudRenderer.TRANSLUCENT_TIMER.begin();
        GL43.glMultiDrawArraysIndirect(GL11.GL_TRIANGLES, 0L, 2 * ROWS, 16);
        CloudRenderer.TRANSLUCENT_TIMER.end();
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, 0);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
    }

    private void writeOrderedCommands(double cameraX, double fieldY, double cameraZ) {
        int orderProgram = CloudRenderer.orderProgram;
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
