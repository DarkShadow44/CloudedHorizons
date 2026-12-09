package com.cloudedhorizons.client;

import java.nio.FloatBuffer;

import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import com.cloudedhorizons.CloudedHorizons;
import com.cloudedhorizons.Config;

/**
 * Placeholder rain cloud: one solid box centred on the world origin at the configured cloud height. It stands in for
 * the voxel clouds while the rain is developed; {@link RainRenderer} only rains below it.
 */
public final class RainCloud {

    /** Half the box's width along X and Z, in blocks. */
    public static final double HALF_SIZE = 500.0D;
    public static final double THICKNESS = 64.0D;
    /** Shading of the cloud's base in rain_cloud.fsh: 0.7 overall x 0.55 bottom face x 0.85 lowest ramp. */
    private static final float BASE_SHADE = 0.7F * 0.55F * 0.85F;

    private static int program;
    private static int vao;
    private static boolean failed;

    private static final FloatBuffer VIEW = GLAllocation.createDirectFloatBuffer(16);
    private static final FloatBuffer PROJECTION = GLAllocation.createDirectFloatBuffer(16);

    private RainCloud() {}

    public static double minX() {
        return -HALF_SIZE;
    }

    public static double maxX() {
        return HALF_SIZE;
    }

    public static double minZ() {
        return -HALF_SIZE;
    }

    public static double maxZ() {
        return HALF_SIZE;
    }

    /** The cloud base, where the rain starts. */
    public static double minY() {
        return Config.cloudHeight;
    }

    public static double maxY() {
        return Config.cloudHeight + THICKNESS;
    }

    public static void render(World world, float partialTicks) {
        if (failed) {
            return;
        }
        if (program == 0) {
            try {
                program = CloudRenderer.createProgram("rain_cloud.vsh", "rain_cloud.fsh");
                vao = GL30.glGenVertexArrays();
            } catch (RuntimeException e) {
                failed = true;
                CloudedHorizons.LOG.error("Rain cloud initialisation failed", e);
                return;
            }
        }
        GL11.glGetFloatv(GL11.GL_MODELVIEW_MATRIX, VIEW);
        GL11.glGetFloatv(GL11.GL_PROJECTION_MATRIX, PROJECTION);
        Vec3 colour = world.getCloudColour(partialTicks);

        int previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int previousVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean alpha = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);

        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glDepthMask(true);
        GL11.glDisable(GL11.GL_BLEND);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_ALPHA_TEST);

        GL20.glUseProgram(program);
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program, "uProj"), false, PROJECTION);
        GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program, "uView"), false, VIEW);
        GL20.glUniform3f(
                GL20.glGetUniformLocation(program, "uMin"),
                (float) (minX() - RenderManager.renderPosX),
                (float) (minY() - RenderManager.renderPosY),
                (float) (minZ() - RenderManager.renderPosZ));
        GL20.glUniform3f(
                GL20.glGetUniformLocation(program, "uMax"),
                (float) (maxX() - RenderManager.renderPosX),
                (float) (maxY() - RenderManager.renderPosY),
                (float) (maxZ() - RenderManager.renderPosZ));
        GL20.glUniform3f(
                GL20.glGetUniformLocation(program, "uColour"),
                (float) colour.xCoord,
                (float) colour.yCoord,
                (float) colour.zCoord);
        GL30.glBindVertexArray(vao);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 36);

        GL30.glBindVertexArray(previousVao);
        GL20.glUseProgram(previousProgram);
        setEnabled(GL11.GL_DEPTH_TEST, depth);
        GL11.glDepthMask(depthMask);
        setEnabled(GL11.GL_BLEND, blend);
        setEnabled(GL11.GL_CULL_FACE, cull);
        setEnabled(GL11.GL_ALPHA_TEST, alpha);
        // Keep the old cloud hook's white fixed-function modulation for the hand and GUI.
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
    }

    /** The colour of the cloud's base as rain_cloud.fsh draws it; the storm veil hanging from it takes this colour. */
    static Vec3 baseColour(World world, float partialTicks) {
        Vec3 colour = world.getCloudColour(partialTicks);
        return Vec3.createVectorHelper(
                BASE_SHADE * colour.xCoord,
                BASE_SHADE * colour.yCoord,
                BASE_SHADE * colour.zCoord);
    }

    static void setEnabled(int capability, boolean enabled) {
        if (enabled) {
            GL11.glEnable(capability);
        } else {
            GL11.glDisable(capability);
        }
    }
}
