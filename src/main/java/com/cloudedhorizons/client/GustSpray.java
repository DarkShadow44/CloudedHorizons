package com.cloudedhorizons.client;

import java.nio.FloatBuffer;
import java.util.Random;

import net.minecraft.client.renderer.GLAllocation;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL31;

/** World-space patches for webdemo/gusts.html preset 12, Broken gusts. */
final class GustSpray {

    // Two vec4 arrays plus matrices fit the GL 3.3 minimum vertex uniform budget (1024 components).
    private static final int BATCH_SIZE = 96;
    private static final int CAPACITY = 1024;
    private static final Random RANDOM = new Random();
    private static final Patch[] PATCHES = new Patch[CAPACITY];
    private static final FloatBuffer POSITIONS = GLAllocation.createDirectFloatBuffer(BATCH_SIZE * 4);
    private static final FloatBuffer DETAILS = GLAllocation.createDirectFloatBuffer(BATCH_SIZE * 4);
    private static int next;

    private GustSpray() {}

    static void clear() {
        for (int i = 0; i < CAPACITY; i++) {
            PATCHES[i] = null;
        }
        next = 0;
    }

    static void spawn(Packet packet) {
        for (int i = 0; i < packet.count; i++) {
            Patch p = new Patch();
            float along = between(-packet.halfDepth, packet.halfDepth);
            float across = between(-packet.halfWidth, packet.halfWidth);
            p.x = packet.x + packet.dirX * along - packet.dirZ * across;
            p.y = packet.y + packet.lowAltitude + between(0.0F, packet.heightSpread);
            p.z = packet.z + packet.dirZ * along + packet.dirX * across;
            p.dirX = packet.dirX;
            p.dirZ = packet.dirZ;
            p.speedFactor = packet.speedFactor;
            p.delay = between(0.0F, packet.delay);
            p.scale = packet.thickness * between(0.45F, 1.55F);
            p.seed = RANDOM.nextInt(20);
            p.phase = between(0.0F, (float) (Math.PI * 2.0));
            p.opacity = packet.opacity;
            p.travelLimit = packet.travelLimit;
            p.fadeIn = packet.fadeIn;
            p.fadeOut = packet.fadeOut;
            p.drift = packet.drift;
            p.driftFrequency = packet.driftFrequency;
            PATCHES[next] = p;
            next = (next + 1) % CAPACITY;
        }
    }

    static void update(float dt, float windDrivenSpeed) {
        for (int i = 0; i < CAPACITY; i++) {
            Patch p = PATCHES[i];
            if (p == null) {
                continue;
            }
            // Only integrate the part of this frame after emission, including on slow frames.
            float active = Math.max(0.0F, dt - p.delay);
            p.delay = Math.max(0.0F, p.delay - dt);
            p.age += active;
            float distance = windDrivenSpeed * p.speedFactor * active;
            p.travel += distance;
            p.x += p.dirX * distance;
            p.z += p.dirZ * distance;
            p.y += Math.sin(p.age * p.driftFrequency + p.phase) * active * p.drift;
            if (p.travel >= p.travelLimit) {
                PATCHES[i] = null;
            }
        }
    }

    /** Called inside RainRenderer's state guard, with premultiplied blending and scene depth/height textures bound. */
    static void draw(int program, double camX, double camY, double camZ) {
        POSITIONS.clear();
        DETAILS.clear();
        int count = 0;
        for (Patch p : PATCHES) {
            if (p == null || p.delay > 0.0F) {
                continue;
            }
            float fade = smooth(0.0F, p.fadeIn, p.travel)
                    * (1.0F - smooth(p.travelLimit - p.fadeOut, p.travelLimit, p.travel));
            POSITIONS.put((float) (p.x - camX)).put((float) (p.y - camY)).put((float) (p.z - camZ)).put(p.scale);
            DETAILS.put(p.dirX).put(p.dirZ).put(0.075F * p.opacity * fade).put(p.seed);
            count++;
            if (count == BATCH_SIZE) {
                drawBatch(program, count);
                POSITIONS.clear();
                DETAILS.clear();
                count = 0;
            }
        }
        drawBatch(program, count);
    }

    private static void drawBatch(int program, int count) {
        if (count == 0) {
            return;
        }
        POSITIONS.flip();
        DETAILS.flip();
        GL20.glUniform4fv(GL20.glGetUniformLocation(program, "uPatchPosition"), POSITIONS);
        GL20.glUniform4fv(GL20.glGetUniformLocation(program, "uPatchDetail"), DETAILS);
        // Every patch has the same scattering colour, so premultiplied alpha composition is order independent.
        GL31.glDrawArraysInstanced(GL11.GL_TRIANGLES, 0, 6, count);
    }

    private static float smooth(float a, float b, float x) {
        float t = Math.max(0.0F, Math.min(1.0F, (x - a) / (b - a)));
        return t * t * (3.0F - 2.0F * t);
    }

    private static float between(float a, float b) {
        return a + RANDOM.nextFloat() * (b - a);
    }

    static final class Packet {
        double x, y, z;
        float dirX, dirZ, speedFactor, opacity, thickness, halfDepth, halfWidth;
        float lowAltitude, heightSpread, delay, travelLimit, fadeIn, fadeOut, drift, driftFrequency;
        int count;
    }

    private static final class Patch {
        double x, y, z;
        float dirX, dirZ, speedFactor, delay, scale, seed, phase, opacity, age, travel;
        float travelLimit, fadeIn, fadeOut, drift, driftFrequency;
    }
}
