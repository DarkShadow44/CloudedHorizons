package com.cloudedhorizons.client;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.ShortBuffer;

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
import org.lwjgl.opengl.GL32;
import org.lwjgl.opengl.GL40;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;

import com.cloudedhorizons.CloudedHorizons;
import com.cloudedhorizons.Config;

/**
 * The cloud mesh, shared by all LOD levels: one face buffer, one array of draw commands and one translucent order, so
 * all levels are drawn with two draws (opaque, translucent). Each level is meshed and ordered by its own dispatches,
 * which write into the level's ranges: its chunks (opaque commands), its rows (translucent commands) and its stretches
 * of ordered faces, the coarsest level first. A level's hole, the finer level's area, counts as empty, and so does
 * everything outside the cloud region.
 * <ol>
 * <li>Meshing ({@link #build}): a compute shader turns the voxels into faces, one quad per cloud voxel side that is not
 * covered by an opaque neighbour, in an opaque list per chunk and a translucent list per row of voxels (in X order),
 * with an indirect draw command each. It counts the faces first, places the lists after each other, then writes
 * them. The face buffer follows the need ({@link #checkFaces}) up to a budget ({@link #FACE_BUDGET_BYTES}), not the
 * worst case: the lists past its end are cut (see mesh_scan.comp).</li>
 * <li>Drawing ({@link #draw}): the opaque faces, then the translucent ones back to front with alpha blending: compute
 * shaders list the visible ones in an order that follows from the camera's voxel (see order.comp and
 * face_list.comp).</li>
 * </ol>
 */
final class CloudMesh {

    private static final FloatBuffer MODELVIEW = GLAllocation.createDirectFloatBuffer(16);
    /** One zero uint, for clearing buffers on the GPU. */
    private static final ByteBuffer ZERO = GLAllocation.createDirectByteBuffer(4);
    private static final FloatBuffer PROJECTION = GLAllocation.createDirectFloatBuffer(16);
    /**
     * The largest face buffer, for all levels together: 128 million faces of 8 bytes. The worst case, 6 faces per
     * voxel, is about 190 MB at a field of 32 voxels and grows with its height, but real clouds have faces only on
     * their surfaces and translucent shells.
     */
    private static final long FACE_BUDGET_BYTES = 1024L << 20;
    /** The size of the face buffer: whole steps of 32 MB, at first 256 MB. */
    private static final long FACE_BUFFER_STEP = (32L << 20) / 8L;
    private static final long FIRST_FACE_CAPACITY = 8L * FACE_BUFFER_STEP;
    /**
     * It grows when a build asks for more than this share of it, so usually before faces are missing, and shrinks when
     * that leaves less than the other share of it. Either way to the need and the reserve.
     */
    private static final double GROW_ABOVE = 0.9D;
    private static final double SHRINK_BELOW = 0.75D;
    private static final double FACE_RESERVE = 1.25D;
    /** How often the face buffer may shrink, to what the most faces since then need. */
    private static final long SHRINK_INTERVAL_MS = 10000L;
    private static final long FACE_LOG_INTERVAL_MS = 10000L;
    /**
     * Stretches per workgroup of face_list.comp, the most workgroups it and face_cull.comp can handle, and their draw
     * commands.
     */
    private static final int LIST_BLOCK = 1024;
    /**
     * Faces per translucent draw command, 4 vertices each: as many as 16-bit indices reach. Must match face_list.comp
     * and face_cull.comp.
     */
    private static final int DRAW_FACES = 16384;
    /** Invocations per workgroup of face_cull.comp, each with {@link #CULL_MASK_BYTES} for its faces. */
    private static final int CULL_INVOCATIONS = 256;
    private static final int CULL_MASK_BYTES = 8;
    /** Bytes of {@link #listBlockBuffer}, and where face_cull.comp's dispatch is in it; see face_list.comp. */
    private static final long LIST_BLOCK_BYTES = (5L + LIST_BLOCK) * 4L;
    private static final long CULL_DISPATCH_OFFSET = 4L;
    /** Bytes per translucent draw command (DrawElementsIndirectCommand). */
    private static final int DRAW_ELEMENTS_BYTES = 20;
    /**
     * The most translucent faces drawn per frame: 16 million, 4 bytes each in {@link #faceListBuffer}. The heaviest
     * benchmark camera sees about 6 million; past it, the farthest are left out.
     */
    private static final int MAX_LISTED_FACES = LIST_BLOCK * DRAW_FACES;
    /** Commands per workgroup of mesh_scan.comp, and the most workgroups it can handle. */
    private static final int SCAN_BLOCK = 1024;
    /** Voxels along X per workgroup of mesh.comp; must match its GROUP. */
    private static final int GROUP = 64;
    /** Bytes per dispatch in {@link #dispatchBuffer}, which has two per level: the count and the write pass's. */
    private static final int DISPATCH_BYTES = 16;

    /** The levels, finest first (index = level). */
    private final CloudLodLevel[] levels;
    /** Chunks of all levels; level L's start at {@code chunkBases[L]}. The last level may be of another size. */
    private final int chunks;
    private final int[] chunkBases;
    /**
     * Rows of voxels along X (one per layer and Z) of all levels, each with its own translucent list; level L's start
     * at {@code rowBases[L]}.
     */
    private final int rows;
    private final int[] rowBases;
    /** Groups of {@link #GROUP} voxels, several per row, of all levels; level L's start at {@code groupBases[L]}. */
    private final int groups;
    private final int[] groupBases;
    /**
     * Blocks of {@link CloudLodLevel#CELL} groups along Z (see mesh_select.comp) of all levels; level L's start at
     * {@code blockBases[L]}.
     */
    private final int blocks;
    private final int[] blockBases;
    /**
     * DrawArraysIndirectCommands (count, instanceCount, first, baseInstance) with zero counts: all levels' chunks'
     * opaque commands, then all levels' rows' translucent commands. The mesher's count pass adds to the counts, and
     * mesh_scan.comp sets the first vertices.
     */
    private final IntBuffer commands;
    /** The vertex array of the face draws: no attributes, only {@link #indexBuffer} (see mesh.vsh). */
    private int faceVao;
    private int indexBuffer;
    /**
     * Faces (uvec2 each; all opaque lists, then all translucent lists), their indirect draw commands, and the
     * mesher's write cursors (one uint per command); see mesh.comp.
     */
    private int faceBuffer;
    private int drawBuffer;
    private int cursorBuffer;
    /** The blocks the count pass runs for, written by mesh_select.comp. */
    private int blockListBuffer;
    /**
     * Written by the mesher's count pass for its write pass (see mesh.comp): the translucent faces per group and the
     * list of the groups with faces. Then per level both passes' indirect dispatches and how long their lists are.
     */
    private int groupFaceBuffer;
    private int groupListBuffer;
    private int dispatchBuffer;
    /** Zeros for {@link #dispatchBuffer}, uploaded before every build. */
    private final IntBuffer dispatches;
    /** One entry per block of {@link #SCAN_BLOCK} commands for mesh_scan.comp: its sum, then its first vertex. */
    private int scanBlockBuffer;
    private final int scanBlocks;
    /** The most faces the face buffer may grow to: the budget, or the worst case if that is smaller. */
    private final long maxFaces;
    /** The faces the face buffer has room for, the size the next build gives it, and the largest so far. */
    private long faceCapacity;
    private long wantedCapacity;
    private long largestCapacity;
    /** The most faces a build asked for since the last look at shrinking, and when that was. */
    private long recentFaces;
    private long lastShrinkMs = System.currentTimeMillis();
    /**
     * The vertices all lists and the opaque lists alone asked for in the last build, before the budget cut them
     * (written by mesh_scan.comp), and the fence after that build: read once the GPU has passed it, so reporting never
     * stalls.
     */
    private int statsBuffer;
    private long statsFence;
    private final IntBuffer stats = GLAllocation.createDirectIntBuffer(2);
    private long lastFaceLogMs;
    /** The camera and margin of the current {@link #build}, for mesh.comp's back faces. */
    private double[] cullCamera;
    private double cullMargin;
    /** The faces and opaque faces the last reported build asked for; -1 before the first. */
    private long lastFaces = -1L;
    private long lastOpaqueFaces = -1L;
    /**
     * The translucent faces in back-to-front order, written every frame: order.comp writes two stretches of faces per
     * row, face_list.comp the visible faces one by one (indices into {@link #faceBuffer}, at most {@link #listedFaces})
     * and the {@link #LIST_BLOCK} commands that draw them. Its own buffer holds the number of visible faces, then one
     * entry per block of stretches.
     */
    private int stretchBuffer;
    private int faceListBuffer;
    private int listDrawBuffer;
    private int listBlockBuffer;
    /**
     * With occlusion culling: the faces of the list that can be seen, drawn instead of it, and a bit per face of the
     * list (see face_cull.comp).
     */
    private int culledListBuffer;
    private int cullMaskBuffer;
    private final int listBlocks;
    private final int listedFaces;

    /** One {@link CloudChunk} record per chunk; see mesh.vsh. Rewritten with every build, since the levels move. */
    private int chunkBuffer;
    private final IntBuffer chunkRecords;
    /**
     * Per level and region (level * 256 + region), the displacement of the faces of moving regions and how its cloud
     * type is shaded, written every frame ({@link #writeFaceRegions}); see mesh.vsh.
     */
    private int faceRegionBuffer;
    private final FloatBuffer faceRegions;
    /**
     * GPU memory in bytes, for the profile ({@link CloudRenderer#logMemory}): everything but the face buffer
     * ({@link #faceBytes}), so draw commands, cursors, the mesher's groups, the translucent order and face lists, chunk
     * records and stats.
     */
    final long commandBytes;

    /** Creates the mesh's GPU objects for the levels' chunks; needs a current GL 4.3 context. */
    CloudMesh(CloudLodLevel[] levels) {
        this.levels = levels;
        chunkBases = new int[levels.length];
        rowBases = new int[levels.length];
        groupBases = new int[levels.length];
        blockBases = new int[levels.length];
        int chunkCount = 0;
        int rowCount = 0;
        int groupCount = 0;
        int blockCount = 0;
        int voxelCount = 0;
        for (int i = 0; i < levels.length; i++) {
            chunkBases[i] = chunkCount;
            rowBases[i] = rowCount;
            groupBases[i] = groupCount;
            blockBases[i] = blockCount;
            chunkCount += levels[i].chunkCount;
            rowCount += levels[i].layers * levels[i].size;
            int levelGroups = levels[i].layers * levels[i].size * groupsPerRow(levels[i]);
            groupCount += levelGroups;
            blockCount += levelGroups / CloudLodLevel.CELL;
            voxelCount += levels[i].layers * levels[i].size * levels[i].size;
        }
        chunks = chunkCount;
        rows = rowCount;
        groups = groupCount;
        blocks = blockCount;
        chunkRecords = GLAllocation.createDirectIntBuffer(chunks * CloudChunk.RECORD_BYTES / 4);
        // Faces in both lists together, 8 bytes each. A voxel has at most 6 faces and is in only one list.
        maxFaces = Math.min((long) voxelCount * 6L, FACE_BUDGET_BYTES / 8L);
        wantedCapacity = Math.min(maxFaces, FIRST_FACE_CAPACITY);
        commands = GLAllocation.createDirectIntBuffer((chunks + rows) * 4);
        for (int i = 0; i < chunks + rows; i++) {
            commands.put(0).put(1).put(0).put(0);
        }
        commands.flip();
        faceBuffer = GL15.glGenBuffers();
        resizeFaceBuffer();
        // No initial data: mesh_scan.comp resets the cursors before every write pass.
        cursorBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, cursorBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, (chunks + rows) * 4L, GL15.GL_DYNAMIC_DRAW);
        groupFaceBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, groupFaceBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, groups * 4L, GL15.GL_DYNAMIC_DRAW);
        groupListBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, groupListBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, groups * 4L, GL15.GL_DYNAMIC_DRAW);
        blockListBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, blockListBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, blocks * 4L, GL15.GL_DYNAMIC_DRAW);
        dispatches = GLAllocation.createDirectIntBuffer(2 * levels.length * DISPATCH_BYTES / 4);
        dispatchBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, dispatchBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, dispatches, GL15.GL_DYNAMIC_DRAW);
        scanBlocks = (chunks + rows + SCAN_BLOCK - 1) / SCAN_BLOCK;
        if (scanBlocks > SCAN_BLOCK) {
            throw new IllegalStateException("Too many draw commands for mesh_scan.comp: " + (chunks + rows));
        }
        scanBlockBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, scanBlockBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, scanBlocks * 4L, GL15.GL_DYNAMIC_DRAW);
        statsBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, statsBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, 8L, GL15.GL_DYNAMIC_READ);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        drawBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, drawBuffer);
        GL15.glBufferData(GL40.GL_DRAW_INDIRECT_BUFFER, commands, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
        chunkBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, chunkBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, (long) chunks * CloudChunk.RECORD_BYTES, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        stretchBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, stretchBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, 2L * rows * 8L, GL15.GL_DYNAMIC_DRAW);
        listedFaces = (int) Math.min(maxFaces, MAX_LISTED_FACES);
        faceListBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, faceListBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, listedFaces * 4L, GL15.GL_DYNAMIC_DRAW);
        listDrawBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, listDrawBuffer);
        GL15.glBufferData(
                GL43.GL_SHADER_STORAGE_BUFFER,
                (long) LIST_BLOCK * DRAW_ELEMENTS_BYTES,
                GL15.GL_DYNAMIC_DRAW);
        listBlocks = (2 * rows + LIST_BLOCK - 1) / LIST_BLOCK;
        if (listBlocks > LIST_BLOCK) {
            throw new IllegalStateException("Too many rows for face_list.comp: " + rows);
        }
        listBlockBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, listBlockBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, LIST_BLOCK_BYTES, GL15.GL_DYNAMIC_DRAW);
        culledListBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, culledListBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, listedFaces * 4L, GL15.GL_DYNAMIC_DRAW);
        // Whole workgroups.
        long cullMaskBytes = (long) ((listedFaces + DRAW_FACES - 1) / DRAW_FACES) * CULL_INVOCATIONS * CULL_MASK_BYTES;
        cullMaskBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, cullMaskBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, cullMaskBytes, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        faceRegions = GLAllocation.createDirectFloatBuffer(levels.length * 256 * CloudLodLevel.FACE_REGION_FLOATS);
        faceRegionBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, faceRegionBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, faceRegions.capacity() * 4L, GL15.GL_STREAM_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        faceVao = createFaceVao();
        commandBytes = (chunks + rows) * (16L + 4L) + 2L * rows * 8L + 2L * listedFaces * 4L
                + cullMaskBytes + (long) LIST_BLOCK * DRAW_ELEMENTS_BYTES + LIST_BLOCK_BYTES + DRAW_FACES * 6L * 2L
                + (long) chunks * CloudChunk.RECORD_BYTES + 8L + scanBlocks * 4L
                + 2L * groups * 4L + blocks * 4L + 2L * levels.length * DISPATCH_BYTES;
    }

    /** A vertex array without attributes: the faces come from storage buffers, only the indices from here. */
    private int createFaceVao() {
        indexBuffer = GL15.glGenBuffers();
        int vao = GL30.glGenVertexArrays();
        GL30.glBindVertexArray(vao);
        // The vertex array keeps the index buffer.
        GL15.glBindBuffer(GL15.GL_ELEMENT_ARRAY_BUFFER, indexBuffer);
        GL15.glBufferData(GL15.GL_ELEMENT_ARRAY_BUFFER, createIndices(), GL15.GL_STATIC_DRAW);
        GL30.glBindVertexArray(0);
        return vao;
    }

    /** The two triangles of each face of a translucent draw command, whose corners are 4 vertices (see mesh.vsh). */
    private static ShortBuffer createIndices() {
        ShortBuffer indices = GLAllocation.createDirectByteBuffer(DRAW_FACES * 6 * 2).asShortBuffer();
        int[] triangles = { 0, 1, 2, 0, 2, 3 };
        for (int face = 0; face < DRAW_FACES; face++) {
            for (int corner : triangles) {
                indices.put((short) (face * 4 + corner));
            }
        }
        indices.flip();
        return indices;
    }

    /** Writes the chunk records of all levels, in the levels' order; the levels move with the camera. */
    private void writeChunkBuffer() {
        chunkRecords.clear();
        for (CloudLodLevel level : levels) {
            for (CloudChunk chunk : level.chunks()) {
                chunk.writeRecord(chunkRecords);
            }
        }
        chunkRecords.flip();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, chunkBuffer);
        GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, chunkRecords);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
    }

    /**
     * Builds the face buffer and the draw commands from the levels' voxel textures (see mesh.comp), with the distance
     * fade around the camera (world blocks). Leaves out the faces that face away from {@code cullCamera} (x, y above
     * the field bottom, z; blocks), keeping those whose plane is within {@code cullMargin} blocks of it; null keeps all
     * faces.
     */
    void build(double cameraX, double cameraZ, double[] cullCamera, double cullMargin) {
        this.cullCamera = cullCamera;
        this.cullMargin = cullMargin;
        checkFaces();
        // The stats buffer is written again.
        if (statsFence != 0L) {
            GL32.glDeleteSync(statsFence);
            statsFence = 0L;
        }
        if (wantedCapacity != faceCapacity) {
            resizeFaceBuffer();
        }
        writeChunkBuffer();
        // Start both lists empty again.
        CloudRenderer.MESH_CLEAR_TIMER.begin();
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, drawBuffer);
        GL15.glBufferSubData(GL40.GL_DRAW_INDIRECT_BUFFER, 0L, commands);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, dispatchBuffer);
        GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, dispatches);
        // The count pass leaves out the groups that have no faces for sure.
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, groupFaceBuffer);
        GL43.glClearBufferData(
                GL43.GL_SHADER_STORAGE_BUFFER,
                GL30.GL_R32UI,
                GL30.GL_RED_INTEGER,
                GL11.GL_UNSIGNED_INT,
                ZERO);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        CloudRenderer.MESH_CLEAR_TIMER.end();

        // List the blocks that can have faces.
        CloudRenderer.MESH_SELECT_TIMER.begin();
        selectBlocks(cameraX, cameraZ);
        CloudRenderer.MESH_SELECT_TIMER.end();

        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, faceBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, drawBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, cursorBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, blockListBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 4, statsBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 5, groupFaceBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 6, groupListBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 7, dispatchBuffer);

        // Count the faces of each list, and list the groups that have some.
        CloudRenderer.MESH_COUNT_TIMER.begin();
        meshLevels(true, cameraX, cameraZ);
        CloudRenderer.MESH_COUNT_TIMER.end();

        // Place the lists after each other, cut them to the face buffer and reset the cursors.
        CloudRenderer.MESH_SCAN_TIMER.begin();
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, scanBlockBuffer);
        int scanProgram = CloudRenderer.meshScanProgram;
        GL20.glUseProgram(scanProgram);
        GL30.glUniform1ui(GL20.glGetUniformLocation(scanProgram, "uMaxVertices"), (int) (faceCapacity * 6L));
        GL30.glUniform1ui(GL20.glGetUniformLocation(scanProgram, "uOpaqueCommands"), chunks);
        int passLocation = GL20.glGetUniformLocation(scanProgram, "uPass");
        for (int pass = 0; pass < 3; pass++) {
            if (pass > 0) {
                // The block sums or offsets from the pass before.
                GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);
            }
            GL20.glUniform1i(passLocation, pass);
            GL43.glDispatchCompute(pass == 1 ? 1 : scanBlocks, 1, 1);
        }
        // The write pass reads the lists' places and its own dispatch sizes, the CPU the stats.
        GL42.glMemoryBarrier(
                GL43.GL_SHADER_STORAGE_BARRIER_BIT | GL42.GL_COMMAND_BARRIER_BIT | GL42.GL_BUFFER_UPDATE_BARRIER_BIT);
        statsFence = GL32.glFenceSync(GL32.GL_SYNC_GPU_COMMANDS_COMPLETE, 0);
        CloudRenderer.MESH_SCAN_TIMER.end();

        // Write the faces into their lists, only for the listed groups.
        CloudRenderer.MESH_WRITE_TIMER.begin();
        meshLevels(false, cameraX, cameraZ);
        // The faces are read by the vertex shader, the draw commands by the indirect draws.
        GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT | GL42.GL_COMMAND_BARRIER_BIT);
        CloudRenderer.MESH_WRITE_TIMER.end();
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 4, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 5, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 6, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 7, 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE2);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
    }

    /** Gives the face buffer its wanted size. Its faces are lost, so only before they are all written again. */
    private void resizeFaceBuffer() {
        faceCapacity = wantedCapacity;
        largestCapacity = Math.max(largestCapacity, faceCapacity);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, faceBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, faceCapacity * 8L, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
    }

    /** The size of a face buffer for this many faces, in faces: with the reserve, whole steps, within the budget. */
    private long capacityFor(long faces) {
        long steps = Math.max(1L, (long) Math.ceil(faces * FACE_RESERVE / FACE_BUFFER_STEP));
        return Math.min(maxFaces, steps * FACE_BUFFER_STEP);
    }

    /**
     * Reads how many faces the last build asked for, once the GPU is done with it, and decides on the face buffer's
     * size: larger as soon as it gets tight, smaller at most every {@link #SHRINK_INTERVAL_MS}. Returns whether the
     * size has to change, which takes a new {@link #build}. Cheap enough for every frame.
     */
    boolean checkFaces() {
        readFaces();
        if (lastFaces < 0L) {
            return false;
        }
        if (lastFaces > faceCapacity * GROW_ABOVE) {
            wantedCapacity = Math.max(faceCapacity, capacityFor(lastFaces));
        }
        long now = System.currentTimeMillis();
        if (now - lastShrinkMs >= SHRINK_INTERVAL_MS) {
            lastShrinkMs = now;
            long enough = capacityFor(recentFaces);
            if (enough <= faceCapacity * SHRINK_BELOW) {
                wantedCapacity = enough;
            }
            recentFaces = lastFaces;
        }
        return wantedCapacity != faceCapacity;
    }

    /**
     * Reads the last build's stats if they are there. Warns when it asked for more faces than the budget, and logs them
     * while profiling ({@code /clouds profile}).
     */
    private void readFaces() {
        if (statsFence == 0L) {
            return;
        }
        int status = GL32.glClientWaitSync(statsFence, 0, 0L);
        if (status != GL32.GL_ALREADY_SIGNALED && status != GL32.GL_CONDITION_SATISFIED) {
            return;
        }
        GL32.glDeleteSync(statsFence);
        statsFence = 0L;
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, statsBuffer);
        GL15.glGetBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, stats);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        long faces = Integer.toUnsignedLong(stats.get(0)) / 6L;
        long opaqueFaces = Integer.toUnsignedLong(stats.get(1)) / 6L;
        lastFaces = faces;
        lastOpaqueFaces = opaqueFaces;
        recentFaces = Math.max(recentFaces, faces);
        long now = System.currentTimeMillis();
        boolean overBudget = faces > maxFaces;
        if ((overBudget || GpuTimer.enabled) && now - lastFaceLogMs >= FACE_LOG_INTERVAL_MS) {
            lastFaceLogMs = now;
            String message = "Cloud faces: " + faces
                    + " ("
                    + opaqueFaces
                    + " opaque, "
                    + (faces - opaqueFaces)
                    + " translucent), face buffer "
                    + CloudRenderer.megabytes(faceBytes());
            if (overBudget) {
                CloudedHorizons.LOG.warn(message + ", over the face budget: " + (faces - maxFaces) + " not drawn");
            } else {
                CloudedHorizons.LOG.info(message);
            }
        }
    }

    /** The number of faces the last reported build asked for; -1 before the first. */
    long faces() {
        return lastFaces;
    }

    /** The faces the last reported build asked for, for the benchmark's report. */
    String faceLine() {
        if (lastFaces < 0L) {
            return "Cloud faces: none reported yet";
        }
        return "Cloud faces: " + lastFaces
                + " ("
                + lastOpaqueFaces
                + " opaque, "
                + (lastFaces - lastOpaqueFaces)
                + " translucent), face buffer "
                + CloudRenderer.megabytes(faceBytes());
    }

    /** GPU memory of the face buffer in bytes, now and at its largest. */
    long faceBytes() {
        return faceCapacity * 8L;
    }

    long largestFaceBytes() {
        return largestCapacity * 8L;
    }

    /** Groups of {@link #GROUP} voxels per row; the last one may reach past the level. */
    private static int groupsPerRow(CloudLodLevel level) {
        return (level.size + GROUP - 1) / GROUP;
    }

    /** Lists the blocks of every level that can have faces and sizes the count pass's dispatches (mesh_select.comp). */
    private void selectBlocks(double cameraX, double cameraZ) {
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, blockListBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 7, dispatchBuffer);
        for (int i = 0; i < levels.length; i++) {
            CloudLodLevel level = levels[i];
            int program = CloudRenderer.meshSelectPrograms[i];
            GL20.glUseProgram(program);
            GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, level.cellBuffer());
            setLevelUniforms(program, i, cameraX, cameraZ);
            int sizeDispatch = GL20.glGetUniformLocation(program, "uSizeDispatch");
            GL20.glUniform1i(sizeDispatch, 0);
            int cells = level.size / CloudLodLevel.CELL;
            // Workgroups of 8 x 8 block columns, each for 32 layers.
            GL43.glDispatchCompute((groupsPerRow(level) + 7) / 8, (cells + 7) / 8, (level.layers + 31) / 32);
            GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);
            GL20.glUniform1i(sizeDispatch, 1);
            GL43.glDispatchCompute(1, 1, 1);
        }
        GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT | GL42.GL_COMMAND_BARRIER_BIT);
    }

    /** The uniforms mesh.comp and mesh_select.comp share: what of the level is drawn, and where its blocks start. */
    private void setLevelUniforms(int program, int index, double cameraX, double cameraZ) {
        CloudLodLevel level = levels[index];
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uLevel"), index);
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uBlockBase"), blockBases[index]);
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uLayers"), level.layers);
        GL20.glUniform2i(GL20.glGetUniformLocation(program, "uWrap"), level.wrapX(), level.wrapZ());
        GL20.glUniform2f(
                GL20.glGetUniformLocation(program, "uFadeCentre"),
                (float) ((cameraX - level.originX) / level.voxelSize),
                (float) ((cameraZ - level.originZ) / level.voxelSize));
        float blocksPerVoxel = (float) level.voxelSize / CloudLodLevel.VOXEL_SIZE;
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uFadeEnd"), Config.renderDistance / blocksPerVoxel);
        GL20.glUniform2f(
                GL20.glGetUniformLocation(program, "uBlendOut"),
                (float) (level.blendOutEnd / level.voxelSize),
                (float) Math.max(1e-6D, level.blendOutWidth / level.voxelSize));
        GL20.glUniform2f(
                GL20.glGetUniformLocation(program, "uBlendIn"),
                (float) (level.blendInStart / level.voxelSize),
                (float) Math.max(1e-6D, level.blendInWidth / level.voxelSize));
        GL20.glUniform4i(
                GL20.glGetUniformLocation(program, "uRegion"),
                level.regionX0(),
                level.regionZ0(),
                level.regionX1(),
                level.regionZ1());
    }

    /** One mesh.comp pass (count or write) over every level, each into its ranges of the shared buffers. */
    private void meshLevels(boolean count, double cameraX, double cameraZ) {
        GL15.glBindBuffer(GL43.GL_DISPATCH_INDIRECT_BUFFER, dispatchBuffer);
        for (int i = 0; i < levels.length; i++) {
            CloudLodLevel level = levels[i];
            // Compiled for the level's size.
            int meshProgram = CloudRenderer.meshPrograms[i];
            GL20.glUseProgram(meshProgram);
            GL20.glUniform1i(GL20.glGetUniformLocation(meshProgram, "uCount"), count ? 1 : 0);
            GL13.glActiveTexture(GL13.GL_TEXTURE2);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, level.regionMapTexture());
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
            GL11.glBindTexture(GL12.GL_TEXTURE_3D, level.voxelTexture());
            setLevelUniforms(meshProgram, i, cameraX, cameraZ);
            GL20.glUniform1i(GL20.glGetUniformLocation(meshProgram, "uChunkBase"), chunkBases[i]);
            GL20.glUniform1i(GL20.glGetUniformLocation(meshProgram, "uRowCommandBase"), chunks + rowBases[i]);
            GL20.glUniform1i(GL20.glGetUniformLocation(meshProgram, "uGroupBase"), groupBases[i]);
            GL20.glUniform1i(GL20.glGetUniformLocation(meshProgram, "uCullBackFaces"), cullCamera != null ? 1 : 0);
            if (cullCamera != null) {
                GL20.glUniform3f(
                        GL20.glGetUniformLocation(meshProgram, "uCamera"),
                        (float) ((cullCamera[0] - level.originX) / level.voxelSize),
                        (float) (cullCamera[1] / level.voxelSize),
                        (float) ((cullCamera[2] - level.originZ) / level.voxelSize));
                // Moving regions displace their faces by up to their margin too.
                GL20.glUniform1f(
                        GL20.glGetUniformLocation(meshProgram, "uCullMargin"),
                        (float) (cullMargin / level.voxelSize + level.displacementMargin()));
            }
            float blocksPerVoxel = (float) level.voxelSize / CloudLodLevel.VOXEL_SIZE;
            GL20.glUniform1f(
                    GL20.glGetUniformLocation(meshProgram, "uFadeWidth"),
                    Math.max(
                            1e-6F,
                            (float) (Config.distanceFade * CloudLodLevel.DISTANCE_OPACITY_SHARE) / blocksPerVoxel));
            // Only the listed blocks, or groups; none of a level outside the region.
            GL43.glDispatchComputeIndirect((2L * i + (count ? 0L : 1L)) * DISPATCH_BYTES);
        }
        GL15.glBindBuffer(GL43.GL_DISPATCH_INDIRECT_BUFFER, 0);
        GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);
    }

    /**
     * Draws the faces with the current matrices; the camera in field coordinates (Y from the field's bottom). The
     * frame's tick, with the partial tick, places the moving regions ({@link #writeFaceRegions}).
     */
    void draw(Vec3 colour, double cameraX, double fieldY, double cameraZ, double frameTick) {
        writeFaceRegions(frameTick);
        int drawProgram = CloudRenderer.drawProgram;
        GL11.glGetFloatv(GL11.GL_MODELVIEW_MATRIX, MODELVIEW);
        GL11.glGetFloatv(GL11.GL_PROJECTION_MATRIX, PROJECTION);

        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthFunc(GL11.GL_LEQUAL);
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_CULL_FACE);

        GL20.glUseProgram(drawProgram);
        GL20.glUniform1i(GL20.glGetUniformLocation(drawProgram, "uListed"), 0);
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(drawProgram, "uProj"), false, PROJECTION);
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(drawProgram, "uView"), false, MODELVIEW);
        setCamera(drawProgram, cameraX, fieldY, cameraZ);
        GL20.glUniform3f(
                GL20.glGetUniformLocation(drawProgram, "uColour"),
                (float) colour.xCoord,
                (float) colour.yCoord,
                (float) colour.zCoord);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, faceBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, chunkBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, faceRegionBuffer);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, drawBuffer);
        GL30.glBindVertexArray(faceVao);
        // The opaque commands, 16 bytes each: all of them, or with culling only the stretches of chunks in view.
        CloudRenderer.OPAQUE_TIMER.begin();
        if (Config.frustumCulling) {
            drawVisibleChunks(cameraX, fieldY, cameraZ);
        } else {
            GL43.glMultiDrawArraysIndirect(GL11.GL_TRIANGLES, 0L, chunks, 16);
        }
        CloudRenderer.OPAQUE_TIMER.end();

        // Translucent faces: back to front (see order.comp), alpha blending, tested against the terrain and the opaque
        // faces but not writing depth.
        // The depth pyramid for occlusion culling, from the terrain and the opaque faces now in the depth buffer.
        CloudRenderer.OCCLUSION_TIMER.begin();
        boolean occlusion = CloudOcclusion.build();
        CloudRenderer.OCCLUSION_TIMER.end();
        CloudRenderer.ORDER_TIMER.begin();
        listTranslucentFaces(cameraX, fieldY, cameraZ, occlusion);
        CloudRenderer.ORDER_TIMER.end();
        // For face_cull.comp and mesh.vsh; the order had other buffers there.
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, chunkBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, faceRegionBuffer);
        if (occlusion) {
            CloudRenderer.CULL_TIMER.begin();
            cullFaceList(cameraX, fieldY, cameraZ);
            CloudRenderer.CULL_TIMER.end();
        }
        GL20.glUseProgram(drawProgram);
        GL20.glUniform1i(GL20.glGetUniformLocation(drawProgram, "uListed"), 1);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, occlusion ? culledListBuffer : faceListBuffer);
        GL11.glEnable(GL11.GL_BLEND);
        GL14.glBlendFuncSeparate(
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDepthMask(false);
        CloudRenderer.TRANSLUCENT_TIMER.begin();
        // At half resolution, composited afterwards (Config.halfResolutionTranslucent).
        boolean halfResolution = CloudHalfResolution.begin();
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, listDrawBuffer);
        GL43.glMultiDrawElementsIndirect(
                GL11.GL_TRIANGLES,
                GL11.GL_UNSIGNED_SHORT,
                0L,
                LIST_BLOCK,
                DRAW_ELEMENTS_BYTES);
        if (halfResolution) {
            CloudHalfResolution.end();
        }
        CloudRenderer.TRANSLUCENT_TIMER.end();
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, 0);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
    }

    /**
     * Writes every level's regions for the frame's tick into the buffer mesh.vsh reads (see
     * {@link CloudLodLevel#writeFaceRegions}).
     */
    private void writeFaceRegions(double frameTick) {
        faceRegions.clear();
        for (CloudLodLevel level : levels) {
            level.writeFaceRegions(faceRegions, frameTick);
        }
        faceRegions.flip();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, faceRegionBuffer);
        GL15.glBufferSubData(GL43.GL_SHADER_STORAGE_BUFFER, 0L, faceRegions);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
    }

    /**
     * Draws the opaque lists of the chunks that can be in view: tests each chunk's box (its columns over the whole
     * field height) against the frustum of the current matrices, and draws each stretch of visible chunks in command
     * order with one indirect multi-draw. The camera in field coordinates.
     */
    private void drawVisibleChunks(double cameraX, double fieldY, double cameraZ) {
        double[][] planes = frustumPlanes();
        int runStart = 0;
        int index = 0;
        for (CloudLodLevel level : levels) {
            double height = level.heightUnits * CloudLodLevel.VOXEL_SIZE;
            double width = CloudLodLevel.CHUNK_SIZE * level.voxelSize;
            // Wider by how far moving regions displace their faces.
            double margin = level.displacementMargin() * level.voxelSize;
            for (CloudChunk chunk : level.chunks()) {
                double x = chunk.originX - cameraX - margin;
                double y = chunk.originY - fieldY;
                double z = chunk.originZ - cameraZ - margin;
                double boxWidth = width + 2.0D * margin;
                if (!boxVisible(planes, x, y, z, x + boxWidth, y + height, z + boxWidth)) {
                    drawRun(runStart, index);
                    runStart = index + 1;
                }
                index++;
            }
        }
        drawRun(runStart, index);
    }

    /** Draws the opaque commands [start, end), if any. */
    private static void drawRun(int start, int end) {
        if (end > start) {
            GL43.glMultiDrawArraysIndirect(GL11.GL_TRIANGLES, start * 16L, end - start, 16);
        }
    }

    /**
     * The frustum planes (a, b, c, d; inside where a x + b y + c z + d >= 0) of the projection times the view matrix,
     * in camera-relative positions (Gribb and Hartmann): left, right, bottom and top are row 3 plus or minus rows 0 and
     * 1, near is row 3 plus row 2. The far plane is left out: it is moved to cover the clouds anyway
     * (MixinEntityRenderer), and a shader pack may set it differently. Must match order.comp.
     */
    private static double[][] frustumPlanes() {
        // Column-major, like the GL matrices: m[column * 4 + row].
        double[] m = new double[16];
        for (int column = 0; column < 4; column++) {
            for (int row = 0; row < 4; row++) {
                double sum = 0.0D;
                for (int k = 0; k < 4; k++) {
                    sum += PROJECTION.get(k * 4 + row) * MODELVIEW.get(column * 4 + k);
                }
                m[column * 4 + row] = sum;
            }
        }
        double[][] planes = new double[5][4];
        for (int p = 0; p < 5; p++) {
            // p = 0, 1: left, right (row 0); 2, 3: bottom, top (row 1); 4: near (row 2).
            double sign = p % 2 == 0 ? 1.0D : -1.0D;
            int row = p / 2;
            for (int column = 0; column < 4; column++) {
                planes[p][column] = m[column * 4 + 3] + sign * m[column * 4 + row];
            }
        }
        return planes;
    }

    /** Whether the box can be in the frustum: false only if it lies entirely behind one of the planes. */
    private static boolean boxVisible(
            double[][] planes, double x0, double y0, double z0, double x1, double y1, double z1) {
        for (double[] plane : planes) {
            // The box corner furthest along the plane's normal.
            double x = plane[0] > 0.0D ? x1 : x0;
            double y = plane[1] > 0.0D ? y1 : y0;
            double z = plane[2] > 0.0D ? z1 : z0;
            if (plane[0] * x + plane[1] * y + plane[2] * z + plane[3] < 0.0D) {
                return false;
            }
        }
        return true;
    }

    /**
     * Lists the visible translucent faces in back-to-front order for the camera and writes the commands that draw them
     * (see order.comp and face_list.comp), level by level, the coarsest level's at the start; with {@code occlusion},
     * trimmed by the depth pyramid ({@link CloudOcclusion}).
     */
    private void listTranslucentFaces(double cameraX, double fieldY, double cameraZ, boolean occlusion) {
        if (occlusion) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + CloudOcclusion.TEXTURE_UNIT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, CloudOcclusion.pyramidTexture());
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
        }
        // The faces stay bound at 0 from {@link #draw}.
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, drawBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, stretchBuffer);
        int slotBase = 0;
        for (int i = levels.length - 1; i >= 0; i--) {
            CloudLodLevel level = levels[i];
            int levelRows = level.layers * level.size;
            // Compiled for the level's size.
            int orderProgram = CloudRenderer.orderPrograms[i];
            GL20.glUseProgram(orderProgram);
            GL20.glUniform1i(GL20.glGetUniformLocation(orderProgram, "uLayers"), level.layers);
            GL20.glUniform1i(GL20.glGetUniformLocation(orderProgram, "uRowCommandBase"), chunks + rowBases[i]);
            GL20.glUniform1i(GL20.glGetUniformLocation(orderProgram, "uChunkBase"), chunkBases[i]);
            GL20.glUniform1i(GL20.glGetUniformLocation(orderProgram, "uSlotBase"), slotBase);
            GL20.glUniform3i(
                    GL20.glGetUniformLocation(orderProgram, "uCameraVoxel"),
                    MathHelper.floor_double((cameraX - level.originX) / level.voxelSize),
                    MathHelper.floor_double(fieldY / level.voxelSize),
                    MathHelper.floor_double((cameraZ - level.originZ) / level.voxelSize));
            GL20.glUniform1i(GL20.glGetUniformLocation(orderProgram, "uCull"), Config.frustumCulling ? 1 : 0);
            GL20.glUniform1i(GL20.glGetUniformLocation(orderProgram, "uOcclusion"), occlusion ? 1 : 0);
            GL20.glUniform1i(GL20.glGetUniformLocation(orderProgram, "uHiZLevels"), CloudOcclusion.levels());
            GL20.glUniform2i(
                    GL20.glGetUniformLocation(orderProgram, "uHiZViewport"),
                    CloudOcclusion.width(),
                    CloudOcclusion.height());
            GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(orderProgram, "uProj"), false, PROJECTION);
            GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(orderProgram, "uView"), false, MODELVIEW);
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(orderProgram, "uOrigin"),
                    (float) (level.originX - cameraX),
                    (float) -fieldY,
                    (float) (level.originZ - cameraZ));
            GL20.glUniform1f(GL20.glGetUniformLocation(orderProgram, "uVoxelSize"), level.voxelSize);
            GL20.glUniform1f(GL20.glGetUniformLocation(orderProgram, "uMargin"), level.displacementMargin());
            GL43.glDispatchCompute((levelRows + 63) / 64, 1, 1);
            slotBase += 2 * levelRows;
        }
        writeFaceList();
        if (occlusion) {
            GL13.glActiveTexture(GL13.GL_TEXTURE0 + CloudOcclusion.TEXTURE_UNIT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
            GL13.glActiveTexture(GL13.GL_TEXTURE0);
        }
        // The commands are read by the indirect draw, the list by the vertex shader.
        GL42.glMemoryBarrier(GL42.GL_COMMAND_BARRIER_BIT | GL43.GL_SHADER_STORAGE_BARRIER_BIT);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, 0);
    }

    /** Lists the faces of the stretches from order.comp one by one and writes the draw commands (face_list.comp). */
    private void writeFaceList() {
        int program = CloudRenderer.faceListProgram;
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 4, listDrawBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 5, faceListBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 6, listBlockBuffer);
        GL20.glUseProgram(program);
        GL30.glUniform1ui(GL20.glGetUniformLocation(program, "uStretches"), 2 * rows);
        GL30.glUniform1ui(GL20.glGetUniformLocation(program, "uMaxFaces"), listedFaces);
        int passLocation = GL20.glGetUniformLocation(program, "uPass");
        for (int pass = 0; pass < 3; pass++) {
            // The stretches from order.comp, then the block offsets from the pass before.
            GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);
            GL20.glUniform1i(passLocation, pass);
            GL43.glDispatchCompute(pass == 1 ? 1 : listBlocks, 1, 1);
        }
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 4, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 5, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 6, 0);
    }

    /**
     * Copies the faces of the list that are not hidden behind the depth pyramid ({@link CloudOcclusion}) into
     * {@link #culledListBuffer}, and replaces the draw commands (face_cull.comp). The faces, chunks and regions are
     * bound as for the draw.
     */
    private void cullFaceList(double cameraX, double fieldY, double cameraZ) {
        int program = CloudRenderer.faceCullProgram;
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + CloudOcclusion.TEXTURE_UNIT);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, CloudOcclusion.pyramidTexture());
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, faceListBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 4, listDrawBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 5, culledListBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 6, listBlockBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 7, cullMaskBuffer);
        GL20.glUseProgram(program);
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program, "uProj"), false, PROJECTION);
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program, "uView"), false, MODELVIEW);
        setCamera(program, cameraX, fieldY, cameraZ);
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uHiZLevels"), CloudOcclusion.levels());
        GL20.glUniform2i(
                GL20.glGetUniformLocation(program, "uHiZViewport"),
                CloudOcclusion.width(),
                CloudOcclusion.height());
        // Half-size pixels have their centres at the corners of the full-size ones, and the depth of one beside it.
        GL20.glUniform1f(
                GL20.glGetUniformLocation(program, "uWiden"),
                Config.halfResolutionTranslucent ? 1.0F : 0.01F);
        int passLocation = GL20.glGetUniformLocation(program, "uPass");
        GL15.glBindBuffer(GL43.GL_DISPATCH_INDIRECT_BUFFER, listBlockBuffer);
        for (int pass = 0; pass < 3; pass++) {
            GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT);
            GL20.glUniform1i(passLocation, pass);
            if (pass == 1) {
                GL43.glDispatchCompute(1, 1, 1);
            } else {
                // As many workgroups as the list has faces for; written by face_list.comp.
                GL43.glDispatchComputeIndirect(CULL_DISPATCH_OFFSET);
            }
        }
        GL15.glBindBuffer(GL43.GL_DISPATCH_INDIRECT_BUFFER, 0);
        GL42.glMemoryBarrier(GL42.GL_COMMAND_BARRIER_BIT | GL43.GL_SHADER_STORAGE_BARRIER_BIT);
        for (int binding = 3; binding < 8; binding++) {
            GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, binding, 0);
        }
        GL13.glActiveTexture(GL13.GL_TEXTURE0 + CloudOcclusion.TEXTURE_UNIT);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
    }

    /** Sets the camera uniforms of mesh.vsh and face_cull.comp: split into whole blocks and the remainder. */
    private static void setCamera(int program, double cameraX, double fieldY, double cameraZ) {
        int blockX = MathHelper.floor_double(cameraX);
        int blockY = MathHelper.floor_double(fieldY);
        int blockZ = MathHelper.floor_double(cameraZ);
        GL20.glUniform3i(GL20.glGetUniformLocation(program, "uCameraBlock"), blockX, blockY, blockZ);
        GL20.glUniform3f(
                GL20.glGetUniformLocation(program, "uCameraFraction"),
                (float) (cameraX - blockX),
                (float) (fieldY - blockY),
                (float) (cameraZ - blockZ));
    }

    /** Frees the mesh's buffers and vertex array. */
    void delete() {
        if (statsFence != 0L) {
            GL32.glDeleteSync(statsFence);
        }
        GL30.glDeleteVertexArrays(faceVao);
        GL15.glDeleteBuffers(faceBuffer);
        GL15.glDeleteBuffers(drawBuffer);
        GL15.glDeleteBuffers(cursorBuffer);
        GL15.glDeleteBuffers(blockListBuffer);
        GL15.glDeleteBuffers(groupFaceBuffer);
        GL15.glDeleteBuffers(groupListBuffer);
        GL15.glDeleteBuffers(dispatchBuffer);
        GL15.glDeleteBuffers(scanBlockBuffer);
        GL15.glDeleteBuffers(statsBuffer);
        GL15.glDeleteBuffers(stretchBuffer);
        GL15.glDeleteBuffers(faceListBuffer);
        GL15.glDeleteBuffers(listDrawBuffer);
        GL15.glDeleteBuffers(listBlockBuffer);
        GL15.glDeleteBuffers(culledListBuffer);
        GL15.glDeleteBuffers(cullMaskBuffer);
        GL15.glDeleteBuffers(indexBuffer);
        GL15.glDeleteBuffers(chunkBuffer);
        GL15.glDeleteBuffers(faceRegionBuffer);
    }
}
