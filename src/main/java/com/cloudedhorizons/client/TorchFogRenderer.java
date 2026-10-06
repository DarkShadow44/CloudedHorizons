package com.cloudedhorizons.client;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.client.renderer.entity.RenderManager;
import net.minecraft.init.Blocks;
import net.minecraft.util.MathHelper;
import net.minecraft.util.Vec3;
import net.minecraft.world.EnumSkyBlock;
import net.minecraft.world.World;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.world.chunk.storage.ExtendedBlockStorage;
import net.minecraftforge.client.event.RenderWorldLastEvent;

import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL33;

import com.cloudedhorizons.CloudedHorizons;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;

/**
 * Temporary effect: every torch spawns a wide, low layer of ground fog with jagged edges, on the ground below it.
 * After the world is drawn (before the hand), a fullscreen pass (torch_fog.fsh) raymarches the fog up to the scene
 * depth: the fog hides what is behind it, takes a dim ambient light from the sky, and is lit by the torches, whose light the fog absorbs within
 * a few blocks. Torches are found by scanning the loaded chunk sections around the player every
 * {@link #RESCAN_TICKS} ticks. Walls do not block the fog or the torch light.
 */
public final class TorchFogRenderer {

    /** Must match MAX_LIGHTS in torch_fog.fsh. */
    private static final int MAX_LIGHTS = 16;
    private static final int RANGE_XZ = 48;
    private static final int RANGE_Y = 24;
    private static final long RESCAN_TICKS = 10L;
    /** Warm flame colour times the torch's light power. */
    private static final float LIGHT_RED = 6.0F;
    private static final float LIGHT_GREEN = 3.7F;
    private static final float LIGHT_BLUE = 1.8F;
    /** How far below a torch to look for the ground its fog lies on. */
    private static final int MAX_GROUND_DROP = 16;
    /** Ambient fog light at night or out of the sky's reach, as a fraction of full daylight. */
    private static final float MIN_AMBIENT = 0.04F;

    private final List<Torch> torches = new ArrayList<>();
    private World scannedWorld;
    private long lastScan;

    private boolean failed;
    private int program;
    private int vao;
    private int depthTexture;
    private int depthWidth;
    private int depthHeight;

    private final FloatBuffer view = GLAllocation.createDirectFloatBuffer(16);
    private final FloatBuffer projection = GLAllocation.createDirectFloatBuffer(16);
    private final FloatBuffer lights = GLAllocation.createDirectFloatBuffer(MAX_LIGHTS * 4);
    private final FloatBuffer grounds = GLAllocation.createDirectFloatBuffer(MAX_LIGHTS);
    private final IntBuffer viewport = GLAllocation.createDirectIntBuffer(4);
    private final int[] blendValues = new int[6];
    private final int[] blendKeys = {
            GL14.GL_BLEND_SRC_RGB,
            GL14.GL_BLEND_DST_RGB,
            GL14.GL_BLEND_SRC_ALPHA,
            GL14.GL_BLEND_DST_ALPHA,
            GL20.GL_BLEND_EQUATION_RGB,
            GL20.GL_BLEND_EQUATION_ALPHA };

    private static final class Torch {

        final double x;
        final double y;
        final double z;
        final float seed;
        /** Top of the first solid block below the torch. */
        final int ground;
        double distanceSq;

        Torch(double x, double y, double z, float seed, int ground) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.seed = seed;
            this.ground = ground;
        }
    }

    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        World world = mc.theWorld;
        if (failed || world == null || mc.renderViewEntity == null) {
            return;
        }
        long now = world.getTotalWorldTime();
        if (world != scannedWorld || now < lastScan || now - lastScan >= RESCAN_TICKS) {
            scannedWorld = world;
            lastScan = now;
            scan(world, RenderManager.renderPosX, RenderManager.renderPosY, RenderManager.renderPosZ);
        }
        if (torches.isEmpty()) {
            return;
        }
        if (program == 0) {
            try {
                if (!GL.getCapabilities().OpenGL33) {
                    throw new IllegalStateException("OpenGL 3.3 is required");
                }
                program = CloudRenderer.createProgram("torch_fog.vsh", "torch_fog.fsh");
                vao = GL30.glGenVertexArrays();
                depthTexture = GL11.glGenTextures();
            } catch (RuntimeException e) {
                failed = true;
                CloudedHorizons.LOG.error("Torch fog initialisation failed, torch fog disabled", e);
                return;
            }
        }
        draw(world, event.partialTicks, now);
    }

    /** Collects the {@link #MAX_LIGHTS} torches nearest to the given position. */
    private void scan(World world, double px, double py, double pz) {
        torches.clear();
        int bx = MathHelper.floor_double(px);
        int by = MathHelper.floor_double(py);
        int bz = MathHelper.floor_double(pz);
        IChunkProvider provider = world.getChunkProvider();
        for (int cx = (bx - RANGE_XZ) >> 4; cx <= (bx + RANGE_XZ) >> 4; cx++) {
            for (int cz = (bz - RANGE_XZ) >> 4; cz <= (bz + RANGE_XZ) >> 4; cz++) {
                if (!provider.chunkExists(cx, cz)) {
                    continue;
                }
                ExtendedBlockStorage[] sections = world.getChunkFromChunkCoords(cx, cz).getBlockStorageArray();
                int maxSection = Math.min(sections.length - 1, (by + RANGE_Y) >> 4);
                for (int sy = Math.max(0, (by - RANGE_Y) >> 4); sy <= maxSection; sy++) {
                    ExtendedBlockStorage section = sections[sy];
                    if (section == null || section.isEmpty()) {
                        continue;
                    }
                    for (int ly = 0; ly < 16; ly++) {
                        for (int lz = 0; lz < 16; lz++) {
                            for (int lx = 0; lx < 16; lx++) {
                                if (section.getBlockByExtId(lx, ly, lz) == Blocks.torch) {
                                    addTorch(
                                            world,
                                            (cx << 4) + lx,
                                            (sy << 4) + ly,
                                            (cz << 4) + lz,
                                            section.getExtBlockMetadata(lx, ly, lz));
                                }
                            }
                        }
                    }
                }
            }
        }
        for (Torch torch : torches) {
            double dx = torch.x - px;
            double dy = torch.y - py;
            double dz = torch.z - pz;
            torch.distanceSq = dx * dx + dy * dy + dz * dz;
        }
        torches.sort(Comparator.comparingDouble(torch -> torch.distanceSq));
        if (torches.size() > MAX_LIGHTS) {
            torches.subList(MAX_LIGHTS, torches.size()).clear();
        }
    }

    /** Adds a torch at its flame position, using the same offsets as BlockTorch.randomDisplayTick. */
    private void addTorch(World world, int x, int y, int z, int metadata) {
        double fx = x + 0.5D;
        double fy = y + 0.7D;
        double fz = z + 0.5D;
        double up = 0.22D;
        double side = 0.27D;
        switch (metadata) {
            case 1:
                fx -= side;
                fy += up;
                break;
            case 2:
                fx += side;
                fy += up;
                break;
            case 3:
                fz -= side;
                fy += up;
                break;
            case 4:
                fz += side;
                fy += up;
                break;
            default:
                break;
        }
        int hash = (x * 73856093) ^ (y * 19349663) ^ (z * 83492791);
        torches.add(new Torch(fx, fy, fz, (hash & 0xffff) / 1000.0F, findGround(world, x, y, z)));
    }

    /** Top of the first solid block at or below the torch's own block; the torch's level if none is close. */
    private static int findGround(World world, int x, int y, int z) {
        for (int top = y; top > y - MAX_GROUND_DROP && top > 0; top--) {
            if (world.getBlock(x, top - 1, z).getMaterial().blocksMovement()) {
                return top;
            }
        }
        return y;
    }

    private void draw(World world, float partialTicks, long worldTime) {
        GL11.glGetFloatv(GL11.GL_MODELVIEW_MATRIX, view);
        GL11.glGetFloatv(GL11.GL_PROJECTION_MATRIX, projection);
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
        int width = viewport.get(2);
        int height = viewport.get(3);

        // Ambient: a desaturated sky fog colour, bright grey on a foggy day, nearly black at night or underground.
        float day = MathHelper.clamp_float((world.getSunBrightness(partialTicks) - 0.2F) / 0.8F, 0.0F, 1.0F);
        int skyLight = world.getSavedLightValue(
                EnumSkyBlock.Sky,
                MathHelper.floor_double(RenderManager.renderPosX),
                MathHelper.floor_double(RenderManager.renderPosY),
                MathHelper.floor_double(RenderManager.renderPosZ));
        float ambient = MIN_AMBIENT + (1.0F - MIN_AMBIENT) * day * skyLight / 15.0F;
        Vec3 fog = world.getFogColor(partialTicks);
        float grey = (float) (fog.xCoord + fog.yCoord + fog.zCoord) / 3.0F;
        float ambientRed = ambient * (grey + (float) fog.xCoord) * 0.5F;
        float ambientGreen = ambient * (grey + (float) fog.yCoord) * 0.5F;
        float ambientBlue = ambient * (grey + (float) fog.zCoord) * 0.5F;

        lights.clear();
        grounds.clear();
        for (Torch torch : torches) {
            lights.put((float) (torch.x - RenderManager.renderPosX));
            lights.put((float) (torch.y - RenderManager.renderPosY));
            lights.put((float) (torch.z - RenderManager.renderPosZ));
            lights.put(torch.seed);
            grounds.put((float) (torch.ground - RenderManager.renderPosY));
        }
        lights.flip();
        grounds.flip();

        int drawFbo = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        int readFbo = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        int previousProgram = GL11.glGetInteger(GL20.GL_CURRENT_PROGRAM);
        int previousVao = GL11.glGetInteger(GL30.GL_VERTEX_ARRAY_BINDING);
        int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        GL13.glActiveTexture(GL13.GL_TEXTURE0);
        int texture2D = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        int sampler = GL30.glGetIntegeri(GL33.GL_SAMPLER_BINDING, 0);
        boolean depthTest = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        boolean depthMask = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        boolean alpha = GL11.glIsEnabled(GL11.GL_ALPHA_TEST);
        boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        for (int i = 0; i < blendKeys.length; i++) {
            blendValues[i] = GL11.glGetInteger(blendKeys[i]);
        }
        try {
            // Copy the scene depth so the haze stops at the first surface.
            ensureDepthTexture(width, height);
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, drawFbo);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTexture);
            GL33.glBindSampler(0, 0);
            GL11.glCopyTexSubImage2D(GL11.GL_TEXTURE_2D, 0, 0, 0, viewport.get(0), viewport.get(1), width, height);

            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDepthMask(false);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glDisable(GL11.GL_ALPHA_TEST);
            GL11.glEnable(GL11.GL_BLEND);
            GL20.glBlendEquationSeparate(GL14.GL_FUNC_ADD, GL14.GL_FUNC_ADD);
            // Premultiplied: scene * transmittance + fog light; the destination alpha is kept.
            GL14.glBlendFuncSeparate(GL11.GL_ONE, GL11.GL_ONE_MINUS_SRC_ALPHA, GL11.GL_ZERO, GL11.GL_ONE);

            GL20.glUseProgram(program);
            GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program, "uProj"), false, projection);
            GL20.glUniformMatrix4fv(GL20.glGetUniformLocation(program, "uView"), false, view);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uSceneDepth"), 0);
            GL20.glUniform2i(
                    GL20.glGetUniformLocation(program, "uViewportOrigin"), viewport.get(0), viewport.get(1));
            GL20.glUniform2i(GL20.glGetUniformLocation(program, "uViewportSize"), width, height);
            GL20.glUniform1i(GL20.glGetUniformLocation(program, "uLightCount"), torches.size());
            GL20.glUniform4fv(GL20.glGetUniformLocation(program, "uLights"), lights);
            GL20.glUniform1fv(GL20.glGetUniformLocation(program, "uGround"), grounds);
            // Wrapped to keep float precision; the noise jumps only at the rare wrap.
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(program, "uNoiseOrigin"),
                    (float) (RenderManager.renderPosX % 1024.0D),
                    (float) (RenderManager.renderPosY % 1024.0D),
                    (float) (RenderManager.renderPosZ % 1024.0D));
            GL20.glUniform1f(
                    GL20.glGetUniformLocation(program, "uTime"),
                    (float) (((worldTime % 20000L) + partialTicks) / 20.0D));
            GL20.glUniform3f(GL20.glGetUniformLocation(program, "uLightColour"), LIGHT_RED, LIGHT_GREEN, LIGHT_BLUE);
            GL20.glUniform3f(GL20.glGetUniformLocation(program, "uAmbient"), ambientRed, ambientGreen, ambientBlue);
            GL30.glBindVertexArray(vao);
            GL11.glDrawArrays(GL11.GL_TRIANGLES, 0, 3);
        } finally {
            GL30.glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readFbo);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, texture2D);
            GL33.glBindSampler(0, sampler);
            GL13.glActiveTexture(activeTexture);
            GL14.glBlendFuncSeparate(blendValues[0], blendValues[1], blendValues[2], blendValues[3]);
            GL20.glBlendEquationSeparate(blendValues[4], blendValues[5]);
            setEnabled(GL11.GL_BLEND, blend);
            GL11.glDepthMask(depthMask);
            setEnabled(GL11.GL_DEPTH_TEST, depthTest);
            setEnabled(GL11.GL_CULL_FACE, cull);
            setEnabled(GL11.GL_ALPHA_TEST, alpha);
            GL20.glUseProgram(previousProgram);
            GL30.glBindVertexArray(previousVao);
        }
    }

    /** Expects texture unit 0 to be active; leaves the depth texture bound. */
    private void ensureDepthTexture(int width, int height) {
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, depthTexture);
        if (depthWidth == width && depthHeight == height) {
            return;
        }
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexImage2D(
                GL11.GL_TEXTURE_2D,
                0,
                GL30.GL_DEPTH_COMPONENT32F,
                width,
                height,
                0,
                GL11.GL_DEPTH_COMPONENT,
                GL11.GL_FLOAT,
                (ByteBuffer) null);
        depthWidth = width;
        depthHeight = height;
    }

    private static void setEnabled(int capability, boolean enabled) {
        if (enabled) {
            GL11.glEnable(capability);
        } else {
            GL11.glDisable(capability);
        }
    }
}
