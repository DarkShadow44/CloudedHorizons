package com.cloudedhorizons.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.charset.StandardCharsets;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.entity.EntityLivingBase;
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
import org.lwjgl.opengl.GL40;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;

import org.apache.commons.io.IOUtils;

import com.cloudedhorizons.CloudedHorizons;
import com.cloudedhorizons.Config;

/**
 * GPU cloud renderer (needs OpenGL 4.3). On the first frame:
 * <ol>
 * <li>Generation: a compute shader writes the voxel field into a 3D texture.</li>
 * <li>Meshing: a compute shader turns the voxels into faces, one quad per cloud voxel side that is not covered by an
 * opaque neighbour, in two lists (opaque and translucent), and writes their vertex counts into two indirect draw
 * commands.</li>
 * </ol>
 * Every frame, the opaque faces are drawn, then the translucent ones with alpha blending.
 */
public final class CloudRenderer {

    /** Voxel size in blocks; must match mesh.vsh. */
    private static final int VOXEL_SIZE = 8;
    /**
     * Field size in voxels; must match the shaders (generate.comp, mesh.comp, mesh.vsh). X and Z must be multiples of
     * 8 and the layers a multiple of 4 (mesher workgroup).
     */
    private static final int SIZE_X = 256;
    private static final int SIZE_Z = 256;
    private static final int LAYERS = 16;
    /** World position of the field's minimum corner, centred on the world origin. */
    private static final double ORIGIN_X = -SIZE_X * VOXEL_SIZE / 2.0D;
    private static final double ORIGIN_Z = -SIZE_Z * VOXEL_SIZE / 2.0D;
    /**
     * Faces per list. A voxel has at most 6 faces, so a list for all of them can never overflow (8 bytes per face).
     */
    private static final long MAX_FACES = (long) SIZE_X * SIZE_Z * LAYERS * 6L;
    /**
     * Two DrawArraysIndirectCommands (count, instanceCount, first, baseInstance), opaque and translucent faces, with
     * zero counts. The translucent list starts after the opaque one. The mesher adds to the counts.
     */
    private static final IntBuffer COMMANDS = GLAllocation.createDirectIntBuffer(8);

    static {
        COMMANDS.put(0).put(1).put(0).put(0);
        COMMANDS.put(0).put(1).put((int) (MAX_FACES * 6L)).put(0);
        COMMANDS.flip();
    }

    private static boolean initialized;
    private static boolean failed;
    /** Set when a setting of the field changes; the field is regenerated and remeshed on the next frame. */
    private static boolean fieldDirty = true;

    private static int generateProgram;
    private static int meshProgram;
    private static int drawProgram;
    private static int emptyVao;
    /** Voxel field, R8, layout (x, z, y). */
    private static int voxelTexture;
    /** Faces (uvec2 each; opaque list, then translucent list) and their two indirect draw commands; see mesh.comp. */
    private static int faceBuffer;
    private static int drawBuffer;

    private static final FloatBuffer MODELVIEW = GLAllocation.createDirectFloatBuffer(16);
    private static final FloatBuffer PROJECTION = GLAllocation.createDirectFloatBuffer(16);

    private CloudRenderer() {}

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
                generate();
                buildMesh();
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
        generateProgram = createComputeProgram("generate.comp", "noise.glsl");
        meshProgram = createComputeProgram("mesh.comp");
        drawProgram = createProgram("mesh.vsh", "mesh.fsh");
        emptyVao = GL30.glGenVertexArrays();
        voxelTexture = createVoxelTexture();
        faceBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, faceBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, 2L * MAX_FACES * 8L, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        drawBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, drawBuffer);
        GL15.glBufferData(GL40.GL_DRAW_INDIRECT_BUFFER, COMMANDS, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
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

    /** Fills the voxel texture (see generate.comp). */
    private static void generate() {
        // Layered: bind the whole 3D texture, not a single 2D layer, so one dispatch writes every voxel.
        GL42.glBindImageTexture(0, voxelTexture, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R8);
        GL20.glUseProgram(generateProgram);
        GL20.glUniform1f(GL20.glGetUniformLocation(generateProgram, "uSoftness"), (float) Config.softness);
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
        GL20.glUseProgram(meshProgram);
        GL43.glDispatchCompute(SIZE_X / 8, SIZE_Z / 8, LAYERS / 4);
        // The faces are read by the vertex shader, the draw commands by the indirect draws.
        GL42.glMemoryBarrier(GL43.GL_SHADER_STORAGE_BARRIER_BIT | GL42.GL_COMMAND_BARRIER_BIT);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 1, 0);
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
        GL20.glUniform3f(
                GL20.glGetUniformLocation(drawProgram, "uBoxMin"),
                (float) (ORIGIN_X - cameraX),
                (float) (Config.cloudHeight - cameraY),
                (float) (ORIGIN_Z - cameraZ));
        GL20.glUniform3f(
                GL20.glGetUniformLocation(drawProgram, "uColour"),
                (float) colour.xCoord,
                (float) colour.yCoord,
                (float) colour.zCoord);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, faceBuffer);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, drawBuffer);
        GL30.glBindVertexArray(emptyVao);
        GL40.glDrawArraysIndirect(GL11.GL_TRIANGLES, 0L);

        // Translucent faces: unsorted alpha blending, tested against the terrain and the opaque faces but not writing
        // depth. All clouds have one colour, so the result barely depends on the order (only through the light).
        GL11.glEnable(GL11.GL_BLEND);
        GL14.glBlendFuncSeparate(
                GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glDepthMask(false);
        // The second command, 16 bytes in.
        GL40.glDrawArraysIndirect(GL11.GL_TRIANGLES, 16L);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, 0);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
    }

    /**
     * Links a program from one or more compute shader objects. Extra shaders hold shared functions (e.g. noise.glsl)
     * that the main one declares as prototypes.
     */
    private static int createComputeProgram(String... names) {
        int[] shaders = new int[names.length];
        for (int i = 0; i < names.length; i++) {
            shaders[i] = compileShader(GL43.GL_COMPUTE_SHADER, names[i]);
        }
        return link(String.join(", ", names), shaders);
    }

    private static int createProgram(String vertexName, String fragmentName) {
        int vertex = compileShader(GL20.GL_VERTEX_SHADER, vertexName);
        int fragment = compileShader(GL20.GL_FRAGMENT_SHADER, fragmentName);
        return link(vertexName + ", " + fragmentName, vertex, fragment);
    }

    private static int link(String names, int... shaders) {
        int program = GL20.glCreateProgram();
        for (int shader : shaders) {
            GL20.glAttachShader(program, shader);
        }
        GL20.glLinkProgram(program);
        for (int shader : shaders) {
            GL20.glDeleteShader(shader);
        }
        if (GL20.glGetProgrami(program, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) {
            throw new IllegalStateException("Link failed (" + names + "): " + GL20.glGetProgramInfoLog(program, 8192));
        }
        return program;
    }

    private static int compileShader(int type, String name) {
        int shader = GL20.glCreateShader(type);
        GL20.glShaderSource(shader, readShader(name));
        GL20.glCompileShader(shader);
        if (GL20.glGetShaderi(shader, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) {
            throw new IllegalStateException("Compile failed (" + name + "): " + GL20.glGetShaderInfoLog(shader, 8192));
        }
        return shader;
    }

    private static String readShader(String name) {
        String path = "/assets/cloudedhorizons/shaders/" + name;
        try (InputStream in = CloudRenderer.class.getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("Missing shader " + path);
            }
            return IOUtils.toString(in, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read shader " + path, e);
        }
    }
}
