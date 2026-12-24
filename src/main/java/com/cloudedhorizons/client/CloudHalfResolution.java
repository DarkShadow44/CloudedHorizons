package com.cloudedhorizons.client;

import java.nio.IntBuffer;

import net.minecraft.client.renderer.GLAllocation;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;

import com.cloudedhorizons.CloudedHorizons;
import com.cloudedhorizons.Config;

/**
 * Draws the translucent faces at half the resolution and composites them onto the scene, while
 * {@link Config#halfResolutionTranslucent} is on (a debug switch, on by default). It saved 1.4 of 10.9 ms in the
 * benchmark, with no visible difference.
 * <p>
 * {@link #begin} copies the scene's depth into a half-size framebuffer (so the terrain and the opaque faces still hide
 * the translucent faces) and clears its colour to transparent black. The translucent faces then blend into it as they
 * would into the scene, which leaves their colour premultiplied by their coverage. {@link #end} draws it over the
 * scene with (ONE, ONE_MINUS_SRC_ALPHA) and linear filtering, which gives the same result as drawing them directly,
 * apart from the lower resolution.
 * <p>
 * The depth copy is a blit, which needs the same depth format on both sides: the half-size depth buffer takes the
 * format of the scene's. Without a framebuffer of its own (the default one), the scene's format is unknown, and the
 * faces are drawn directly.
 */
final class CloudHalfResolution {

    private static final IntBuffer VIEWPORT = GLAllocation.createDirectIntBuffer(16);

    private static int program;
    /** An empty vertex array for the composite's triangle, which has no vertex data. */
    private static int emptyVao;
    private static int framebuffer;
    private static int colourTexture;
    private static int depthBuffer;
    /** Size and depth format the half-size framebuffer was made for. */
    private static int width;
    private static int height;
    private static int depthFormat;
    private static boolean warned;

    /** The scene's framebuffer and viewport, restored by {@link #end}. */
    private static int sceneFramebuffer;

    private CloudHalfResolution() {}

    /**
     * Redirects the following draws to the half-size framebuffer, if switched on and possible. Returns whether it
     * did; then {@link #end} must follow.
     */
    static boolean begin() {
        if (!Config.halfResolutionTranslucent) {
            return false;
        }
        sceneFramebuffer = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int format = sceneFramebuffer == 0 ? 0 : sceneDepthFormat();
        if (format == 0) {
            if (!warned) {
                warned = true;
                CloudedHorizons.LOG.warn("Half-resolution clouds need a scene framebuffer with a depth buffer");
            }
            return false;
        }
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, VIEWPORT);
        int sceneX = VIEWPORT.get(0);
        int sceneY = VIEWPORT.get(1);
        int sceneWidth = VIEWPORT.get(2);
        int sceneHeight = VIEWPORT.get(3);
        prepare(Math.max(1, sceneWidth / 2), Math.max(1, sceneHeight / 2), format);
        GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, sceneFramebuffer);
        GL30.glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, framebuffer);
        // Depth can only be blitted with nearest filtering: each half-size pixel takes one of its four.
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
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        GL11.glViewport(0, 0, width, height);
        // The preview's scissor is for the scene; the viewport alone keeps the composite inside it.
        GL11.glDisable(GL11.GL_SCISSOR_TEST);
        GL11.glClearColor(0.0F, 0.0F, 0.0F, 0.0F);
        GL11.glClear(GL11.GL_COLOR_BUFFER_BIT);
        return true;
    }

    /** Composites the half-size translucent faces onto the scene and restores its framebuffer and viewport. */
    static void end() {
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, sceneFramebuffer);
        GL11.glViewport(VIEWPORT.get(0), VIEWPORT.get(1), VIEWPORT.get(2), VIEWPORT.get(3));
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glDisable(GL11.GL_CULL_FACE);
        GL11.glDisable(GL11.GL_ALPHA_TEST);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL20.glUseProgram(program);
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uClouds"), 0);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, colourTexture);
        GL30.glBindVertexArray(emptyVao);
        GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
        GL11.glEnable(GL11.GL_DEPTH_TEST);
        GL11.glEnable(GL11.GL_CULL_FACE);
    }

    /**
     * The internal format of the bound draw framebuffer's depth attachment, 0 if it has none; also for
     * {@link CloudOcclusion}.
     */
    static int sceneDepthFormat() {
        int type = GL30.glGetFramebufferAttachmentParameteri(
                GL30.GL_DRAW_FRAMEBUFFER,
                GL30.GL_DEPTH_ATTACHMENT,
                GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_TYPE);
        int name = GL30.glGetFramebufferAttachmentParameteri(
                GL30.GL_DRAW_FRAMEBUFFER,
                GL30.GL_DEPTH_ATTACHMENT,
                GL30.GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME);
        if (type == GL30.GL_RENDERBUFFER) {
            int previous = GL11.glGetInteger(GL30.GL_RENDERBUFFER_BINDING);
            GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, name);
            int format = GL30.glGetRenderbufferParameteri(GL30.GL_RENDERBUFFER, GL30.GL_RENDERBUFFER_INTERNAL_FORMAT);
            GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, previous);
            return format;
        }
        if (type == GL11.GL_TEXTURE) {
            int previous = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, name);
            int format = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_INTERNAL_FORMAT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, previous);
            return format;
        }
        return 0;
    }

    /** Creates the program on first use, and the half-size framebuffer whenever its size or depth format changes. */
    private static void prepare(int newWidth, int newHeight, int newDepthFormat) {
        if (program == 0) {
            program = Shaders.createProgram("composite.vsh", "composite.fsh");
            emptyVao = GL30.glGenVertexArrays();
        }
        if (framebuffer != 0 && newWidth == width && newHeight == height && newDepthFormat == depthFormat) {
            return;
        }
        if (framebuffer != 0) {
            GL30.glDeleteFramebuffers(framebuffer);
            GL11.glDeleteTextures(colourTexture);
            GL30.glDeleteRenderbuffers(depthBuffer);
        }
        width = newWidth;
        height = newHeight;
        depthFormat = newDepthFormat;
        int previousTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        colourTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, colourTexture);
        GL11.glTexImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                GL11.GL_RGBA8,
                width,
                height,
                0,
                GL11.GL_RGBA,
                GL11.GL_UNSIGNED_BYTE,
                (IntBuffer) null);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, previousTexture);
        int previousRenderbuffer = GL11.glGetInteger(GL30.GL_RENDERBUFFER_BINDING);
        depthBuffer = GL30.glGenRenderbuffers();
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, depthBuffer);
        GL30.glRenderbufferStorage(GL30.GL_RENDERBUFFER, depthFormat, width, height);
        GL30.glBindRenderbuffer(GL30.GL_RENDERBUFFER, previousRenderbuffer);
        framebuffer = GL30.glGenFramebuffers();
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, framebuffer);
        GL30.glFramebufferTexture2D(
                GL30.GL_FRAMEBUFFER,
                GL30.GL_COLOR_ATTACHMENT0,
                GL11.GL_TEXTURE_2D,
                colourTexture,
                0);
        // A depth-stencil format goes to both attachment points, a plain depth format to the depth one.
        int attachment = depthFormat == GL30.GL_DEPTH24_STENCIL8 || depthFormat == GL30.GL_DEPTH32F_STENCIL8
                ? GL30.GL_DEPTH_STENCIL_ATTACHMENT
                : GL30.GL_DEPTH_ATTACHMENT;
        GL30.glFramebufferRenderbuffer(GL30.GL_FRAMEBUFFER, attachment, GL30.GL_RENDERBUFFER, depthBuffer);
        GL30.glBindFramebuffer(GL30.GL_FRAMEBUFFER, sceneFramebuffer);
    }
}
