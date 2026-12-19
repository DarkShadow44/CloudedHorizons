package com.cloudedhorizons.client;

import java.io.IOException;
import java.io.InputStream;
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
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL40;
import org.lwjgl.opengl.GL43;

import org.apache.commons.io.IOUtils;

import com.cloudedhorizons.CloudedHorizons;

/**
 * GPU cloud renderer (needs OpenGL 4.3). The clouds are a field of voxels, drawn as faces (one quad per cloud voxel
 * side) from a face buffer with one indirect draw. For now the face buffer holds a few test cubes written on the CPU.
 */
public final class CloudRenderer {

    /** Voxel size in blocks; must match mesh.vsh. */
    private static final int VOXEL_SIZE = 8;
    /** Horizontal field size in voxels. */
    private static final int SIZE_X = 256;
    private static final int SIZE_Z = 256;
    /** World Y of the field's bottom face. */
    private static final double BASE_Y = 160.0D;
    /** World position of the field's minimum corner, centred on the world origin. */
    private static final double ORIGIN_X = -SIZE_X * VOXEL_SIZE / 2.0D;
    private static final double ORIGIN_Z = -SIZE_Z * VOXEL_SIZE / 2.0D;
    /** Test cubes as voxel (x, y, z): one at world X/Z 0 on the field's bottom, one beside and above it. */
    private static final int[][] TEST_CUBES = { { 128, 0, 128 }, { 130, 2, 128 } };

    private static boolean initialized;
    private static boolean failed;

    private static int drawProgram;
    private static int emptyVao;
    /** Faces (uvec2 each, see mesh.vsh) and the indirect draw command. */
    private static int faceBuffer;
    private static int drawBuffer;

    private static final FloatBuffer MODELVIEW = GLAllocation.createDirectFloatBuffer(16);
    private static final FloatBuffer PROJECTION = GLAllocation.createDirectFloatBuffer(16);

    private CloudRenderer() {}

    public static void render(Minecraft mc, World world, float partialTicks) {
        if (failed) {
            return;
        }
        // Initialisation also changes state, so protect the complete render operation. Angelica tracks this state and
        // emulates the attribute stack; the program and vertex array are not part of it.
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_DEPTH_BUFFER_BIT);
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
            throw new IllegalStateException("OpenGL 4.3 is required (storage buffers, indirect draws)");
        }
        drawProgram = createProgram("mesh.vsh", "mesh.fsh");
        emptyVao = GL30.glGenVertexArrays();
        // All 6 faces of every test cube.
        IntBuffer faces = GLAllocation.createDirectIntBuffer(TEST_CUBES.length * 6 * 2);
        for (int[] cube : TEST_CUBES) {
            int pos = cube[0] | (cube[2] << 12) | (cube[1] << 24);
            for (int direction = 0; direction < 6; direction++) {
                faces.put(pos).put(direction);
            }
        }
        faces.flip();
        faceBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, faceBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, faces, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        // DrawArraysIndirectCommand: count (6 vertices per face), instanceCount, first, baseInstance.
        IntBuffer command = GLAllocation.createDirectIntBuffer(4);
        command.put(TEST_CUBES.length * 6 * 6).put(1).put(0).put(0).flip();
        drawBuffer = GL15.glGenBuffers();
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, drawBuffer);
        GL15.glBufferData(GL40.GL_DRAW_INDIRECT_BUFFER, command, GL15.GL_STATIC_DRAW);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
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
                (float) (BASE_Y - cameraY),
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
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, 0, 0);
        GL15.glBindBuffer(GL40.GL_DRAW_INDIRECT_BUFFER, 0);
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
