package com.cloudedhorizons.client;

import java.nio.IntBuffer;

import net.minecraft.client.renderer.GLAllocation;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;

import com.cloudedhorizons.CloudedHorizons;
import com.cloudedhorizons.Config;

/**
 * The depth pyramid for occlusion culling ({@link Config#occlusionCulling}, see order.comp), built every frame after
 * the opaque draw, when the scene's depth buffer holds the terrain and the opaque faces.
 * <p>
 * The scene's depth is blitted into a texture of the same size and format (a depth blit needs the same format on both
 * sides, see {@link CloudHalfResolution#sceneDepthFormat}), then hiz.comp reduces it level by level into an R32F mip
 * chain: level 0 is half the viewport, and each texel holds the farthest depth of the texels below it. Without a scene
 * framebuffer of its own (the default one), the format is unknown, and there is no occlusion culling.
 */
final class CloudOcclusion {

    /** Texture unit order.comp and face_cull.comp read the pyramid from (their {@code uHiZ}). */
    static final int TEXTURE_UNIT = 3;

    private static final IntBuffer VIEWPORT = GLAllocation.createDirectIntBuffer(16);

    private static int program;
    private static int depthFramebuffer;
    private static int depthTexture;
    private static int pyramidTexture;
    /** Viewport size and depth format the textures were made for, and the pyramid's levels. */
    private static int width;
    private static int height;
    private static int depthFormat;
    private static int levels;
    private static boolean warned;

    private CloudOcclusion() {}

    /** The pyramid's texture, valid after {@link #build} returned true. */
    static int pyramidTexture() {
        return pyramidTexture;
    }

    /** The pyramid's levels. */
    static int levels() {
        return levels;
    }

    /** The size in pixels of the viewport the pyramid was built from. */
    static int width() {
        return width;
    }

    static int height() {
        return height;
    }

    /**
     * Builds the pyramid from the bound scene framebuffer's depth in the current viewport, if
     * {@link Config#occlusionCulling} is on and the depth can be copied. Returns whether it did. Leaves the scene
     * framebuffer bound; changes the program and the image bindings.
     */
    static boolean build() {
        if (!Config.occlusionCulling) {
            return false;
        }
        int sceneFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int format = sceneFramebuffer == 0 ? 0 : CloudHalfResolution.sceneDepthFormat();
        if (format == 0) {
            if (!warned) {
                warned = true;
                CloudedHorizons.LOG.warn("Cloud occlusion culling needs a scene framebuffer with a depth buffer");
            }
            return false;
        }
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, VIEWPORT);
        int sceneX = VIEWPORT.get(0);
        int sceneY = VIEWPORT.get(1);
        int sceneWidth = VIEWPORT.get(2);
        int sceneHeight = VIEWPORT.get(3);
        if (sceneWidth < 2 || sceneHeight < 2) {
            return false;
        }
        prepare(sceneWidth, sceneHeight, format);
        int previousRead = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, sceneFramebuffer);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, depthFramebuffer);
        GL30.glBlitFramebuffer(
                sceneX,
                sceneY,
                sceneX + sceneWidth,
                sceneY + sceneHeight,
                0,
                0,
                width,
                height,
                GL11.GL_DEPTH_BUFFER_BIT,
                GL11.GL_NEAREST);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, sceneFramebuffer);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, previousRead);

        GL20.glUseProgram(program);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTexture);
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uDepth"), 0);
        int sourceWidth = width;
        int sourceHeight = height;
        for (int level = 0; level < levels; level++) {
            int levelWidth = Math.max(1, (width / 2) >> level);
            int levelHeight = Math.max(1, (height / 2) >> level);
            GL42.glBindImageTexture(0, pyramidTexture, level, false, 0, GL15.GL_WRITE_ONLY, GL30.GL_R32F);
            if (level > 0) {
                GL42.glBindImageTexture(1, pyramidTexture, level - 1, false, 0, GL15.GL_READ_ONLY, GL30.GL_R32F);
            }
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uLevel"), level);
            GL20.glUniform2i(GL20.glGetUniformLocation(program, "uSourceSize"), sourceWidth, sourceHeight);
            GL20.glUniform2i(GL20.glGetUniformLocation(program, "uDestinationSize"), levelWidth, levelHeight);
            GL43.glDispatchCompute((levelWidth + 7) / 8, (levelHeight + 7) / 8, 1);
            // The next level reads this one; order.comp fetches the whole pyramid.
            GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
            sourceWidth = levelWidth;
            sourceHeight = levelHeight;
        }
        GL42.glBindImageTexture(0, 0, 0, false, 0, GL15.GL_WRITE_ONLY, GL30.GL_R32F);
        GL42.glBindImageTexture(1, 0, 0, false, 0, GL15.GL_READ_ONLY, GL30.GL_R32F);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
        return true;
    }

    /** Creates the program on first use, and the textures whenever the viewport's size or the depth format changes. */
    private static void prepare(int newWidth, int newHeight, int newDepthFormat) {
        if (program == 0) {
            program = Shaders.createComputeProgram("hiz.comp");
        }
        if (depthFramebuffer != 0 && newWidth == width && newHeight == height && newDepthFormat == depthFormat) {
            return;
        }
        if (depthFramebuffer != 0) {
            GL30.glDeleteFramebuffers(depthFramebuffer);
            GL11.glDeleteTextures(depthTexture);
            GL11.glDeleteTextures(pyramidTexture);
        }
        width = newWidth;
        height = newHeight;
        depthFormat = newDepthFormat;
        int pyramidWidth = Math.max(1, width / 2);
        int pyramidHeight = Math.max(1, height / 2);
        levels = 32 - Integer.numberOfLeadingZeros(Math.max(pyramidWidth, pyramidHeight));
        int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        depthTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTexture);
        GL42.glTexStorage2D(GL11.GL_TEXTURE_2D, 1, depthFormat, width, height);
        // texelFetch only, but without mipmaps the default minifying filter would leave the texture incomplete.
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        pyramidTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, pyramidTexture);
        GL42.glTexStorage2D(GL11.GL_TEXTURE_2D, levels, GL30.GL_R32F, pyramidWidth, pyramidHeight);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST_MIPMAP_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
        int previousDraw = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        depthFramebuffer = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, depthFramebuffer);
        // A depth-stencil format goes to both attachment points, a plain depth format to the depth one.
        int attachment = depthFormat == GL30.GL_DEPTH24_STENCIL8 || depthFormat == GL30.GL_DEPTH32F_STENCIL8
                ? GL30.GL_DEPTH_STENCIL_ATTACHMENT
                : GL30.GL_DEPTH_ATTACHMENT;
        GL30.glFramebufferTexture2D(GL30.GL_DRAW_FRAMEBUFFER, attachment, GL11.GL_TEXTURE_2D, depthTexture, 0);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, previousDraw);
    }
}
