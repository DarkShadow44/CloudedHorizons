package com.cloudedhorizons.client;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;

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

/**
 * The cloud mesh, shared by all LOD levels: one face buffer, one array of draw commands and one translucent order, so
 * all levels are drawn with two draws (opaque, translucent). For now it meshes one level, given at creation.
 * <ol>
 * <li>Meshing ({@link #build}): a compute shader turns the voxels into faces, one quad per cloud voxel side that is not
 * covered by an opaque neighbour, in an opaque list per chunk and a translucent list per row of voxels (in X order),
 * with an indirect draw command each. It counts the faces first, places the lists after each other, then writes
 * them.</li>
 * <li>Drawing ({@link #draw}): the opaque faces, then the translucent ones back to front with alpha blending: a
 * compute shader writes their draw commands in an order that follows from the camera's voxel (see order.comp).</li>
 * </ol>
 */
final class CloudMesh {

    private static final FloatBuffer MODELVIEW = GLAllocation.createDirectFloatBuffer(16);
    private static final FloatBuffer PROJECTION = GLAllocation.createDirectFloatBuffer(16);

    /** The level that is meshed and drawn. */
    private final CloudLodLevel level;
    /** Rows of voxels along X (one per layer and Z); each has its own translucent list. */
    private final int rows;
    /**
     * DrawArraysIndirectCommands (count, instanceCount, first, baseInstance) with zero counts: all chunks' opaque
     * commands, then all rows' translucent commands. The mesher's count pass adds to the counts, and mesh_scan.comp
     * sets the first vertices.
     */
    private final IntBuffer commands;
    /** The vertex array of the face draws: only the instanced mirror attribute (see mesh.vsh). */
    private int faceVao;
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
    /** One {@link CloudChunk} record per chunk; see mesh.vsh. */
    private int chunkBuffer;

    /** Creates the mesh's GPU objects for the level's chunks; needs a current GL 4.3 context. */
    CloudMesh(CloudLodLevel level) {
        this.level = level;
        rows = level.layers * CloudLodLevel.SIZE_Z;
        // Mirror values: entry 0 (always forward), then two per row for the back-to-front order.
        int mirrors = 1 + 2 * rows;
        // Faces in both lists together. A voxel has at most 6 faces and is in only one list, so the face buffer can
        // never overflow (8 bytes per face).
        long maxFaces = (long) CloudLodLevel.SIZE_X * CloudLodLevel.SIZE_Z * level.layers * 6L;
        commands = GLAllocation.createDirectIntBuffer((CloudLodLevel.CHUNKS + rows) * 4);
        for (int i = 0; i < CloudLodLevel.CHUNKS + rows; i++) {
            commands.put(0).put(1).put(0).put(0);
        }
        commands.flip();
        faceBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, faceBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, maxFaces * 8L, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        // No initial data: mesh_scan.comp resets the cursors before every write pass.
        cursorBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, cursorBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, (CloudLodLevel.CHUNKS + rows) * 4L, GL15.GL_DYNAMIC_DRAW);
        rowOffsetBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, rowOffsetBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, (long) rows * CloudLodLevel.SIZE_X * 4L, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        drawBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, drawBuffer);
        GL15.glBufferData(GL40.GL_DRAW_INDIRECT_BUFFER, commands, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
        chunkBuffer = createChunkBuffer(level.chunks());
        orderedBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, orderedBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, 2L * rows * 16L, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        mirrorBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, mirrorBuffer);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, GLAllocation.createDirectIntBuffer(mirrors), GL15.GL_DYNAMIC_DRAW);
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

    private static int createChunkBuffer(CloudChunk[] chunks) {
        IntBuffer records = GLAllocation.createDirectIntBuffer(chunks.length * CloudChunk.RECORD_BYTES / 4);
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

    /** Builds the face buffer and the draw commands from the level's voxel texture (see mesh.comp). */
    void build() {
        int meshProgram = CloudRenderer.meshProgram;
        // Start both lists empty again.
        CloudRenderer.MESH_CLEAR_TIMER.begin();
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, drawBuffer);
        GL15.glBufferSubData(GL40.GL_DRAW_INDIRECT_BUFFER, 0L, commands);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
        CloudRenderer.MESH_CLEAR_TIMER.end();
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, level.voxelTexture());
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, faceBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, drawBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, cursorBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, rowOffsetBuffer);
        int count = GL20.glGetUniformLocation(meshProgram, "uCount");

        // Count the faces of each list. One workgroup per row.
        CloudRenderer.MESH_COUNT_TIMER.begin();
        GL20.glUseProgram(meshProgram);
        GL20.glUniform1i(GL20.glGetUniformLocation(meshProgram, "uLayers"), level.layers);
        GL20.glUniform1i(count, 1);
        GL43.glDispatchCompute(1, CloudLodLevel.SIZE_Z, level.layers);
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
        GL43.glDispatchCompute(1, CloudLodLevel.SIZE_Z, level.layers);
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
        float fieldHeight = CloudLodLevel.HEIGHT_UNITS * CloudLodLevel.VOXEL_SIZE;
        GL20.glUniform1f(GL20.glGetUniformLocation(drawProgram, "uFieldHeight"), fieldHeight);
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
        GL43.glMultiDrawArraysIndirect(GL11.GL_TRIANGLES, 0L, CloudLodLevel.CHUNKS, 16);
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
        GL43.glMultiDrawArraysIndirect(GL11.GL_TRIANGLES, 0L, 2 * rows, 16);
        CloudRenderer.TRANSLUCENT_TIMER.end();
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, 0);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
    }

    private void writeOrderedCommands(double cameraX, double fieldY, double cameraZ) {
        int orderProgram = CloudRenderer.orderProgram;
        GL20.glUseProgram(orderProgram);
        GL20.glUniform1i(GL20.glGetUniformLocation(orderProgram, "uLayers"), level.layers);
        GL20.glUniform3i(
                GL20.glGetUniformLocation(orderProgram, "uCameraVoxel"),
                MathHelper.floor_double((cameraX - level.originX) / level.voxelSize),
                MathHelper.floor_double(fieldY / level.voxelSize),
                MathHelper.floor_double((cameraZ - level.originZ) / level.voxelSize));
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, drawBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, rowOffsetBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, orderedBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 4, mirrorBuffer);
        GL43.glDispatchCompute((rows + 63) / 64, 1, 1);
        // The commands are read by the indirect draw, the mirror values as a vertex attribute.
        GL42.glMemoryBarrier(GL42.GL_COMMAND_BARRIER_BIT | GL42.GL_VERTEX_ATTRIB_ARRAY_BARRIER_BIT);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 2, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 3, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 4, 0);
    }
}
