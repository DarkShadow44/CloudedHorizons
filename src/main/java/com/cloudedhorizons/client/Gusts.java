package com.cloudedhorizons.client;

import java.nio.FloatBuffer;
import java.util.Random;

import net.minecraft.client.renderer.GLAllocation;
import net.minecraft.world.World;

import org.lwjgl.opengl.GL20;

import com.cloudedhorizons.Config;

/**
 * Short gust packets shared by spray, plant sway, rain and sound. Visible spray uses HTML preset 12,
 * Broken gusts; the Gaussian here is only the wind influence, not a rendered fog volume.
 * Per gust: A = (centre x, bottom y, centre z, envelope), B = (direction x/z, half depth/width),
 * C = (height, extra wind speed, 0, 0). Shader profiles must match {@link #profileAt}.
 */
final class Gusts {

    /** Must match MAX_GUSTS in the shaders. */
    static final int MAX_GUSTS = 24;
    /** Visible at medium wind; full wind triples the number of short packets. */
    private static final float EVENT_RATE = 120.0F / 60.0F;

    private static final Random RANDOM = new Random();
    private static final double[] X = new double[MAX_GUSTS];
    private static final double[] Z = new double[MAX_GUSTS];
    private static final double[] BOTTOM = new double[MAX_GUSTS];
    private static final float[] DIR_X = new float[MAX_GUSTS];
    private static final float[] DIR_Z = new float[MAX_GUSTS];
    private static final float[] HALF_DEPTH = new float[MAX_GUSTS];
    private static final float[] HALF_WIDTH = new float[MAX_GUSTS];
    private static final float[] HEIGHT = new float[MAX_GUSTS];
    private static final float[] SPEED_FACTOR = new float[MAX_GUSTS];
    private static final float[] FORCE_FACTOR = new float[MAX_GUSTS];
    private static final float[] TRAVEL_LIMIT = new float[MAX_GUSTS];
    private static final float[] FADE_IN = new float[MAX_GUSTS];
    private static final float[] FADE_OUT = new float[MAX_GUSTS];
    /** Distance left before the gust ends; 0 for a free slot. */
    private static final float[] LIFE = new float[MAX_GUSTS];
    private static double lastTime = Double.NaN;
    private static World lastWorld;
    private static double nextEvent = 1.0;

    private static final FloatBuffer A = GLAllocation.createDirectFloatBuffer(4 * MAX_GUSTS);
    private static final FloatBuffer B = GLAllocation.createDirectFloatBuffer(4 * MAX_GUSTS);
    private static final FloatBuffer C = GLAllocation.createDirectFloatBuffer(4 * MAX_GUSTS);
    private static int count;

    /** How much the camera is inside a gust, 0..1, from the last {@link #update}. */
    static float atCamera;
    /** Kept at zero: spray patches do not obscure nearby rain as the old fog veil did. */
    static float veilAtCamera;

    private Gusts() {}

    /**
     * Moves the gusts, ends old ones, maybe starts one, and packs the live gusts relative to the camera. Stops while
     * the game is paused.
     */
    static void update(World world, float partialTicks, double camX, double camY, double camZ, boolean canSpawn) {
        double now = world.getTotalWorldTime() + partialTicks;
        if (world != lastWorld || now < lastTime || now - lastTime > 10.0D) {
            for (int i = 0; i < MAX_GUSTS; i++) {
                LIFE[i] = 0.0F;
            }
            GustSpray.clear();
            lastWorld = world;
            lastTime = now;
            nextEvent = -Math.log(1.0 - RANDOM.nextDouble());
        }
        double seconds = (now - lastTime) / 20.0D;
        lastTime = now;
        if (!(seconds > 0.0D && seconds <= 0.5D)) {
            seconds = 0.0D;
        }
        float dt = (float) seconds;
        float speed = travelSpeed();
        GustSpray.update(dt, speed);
        for (int i = 0; i < MAX_GUSTS; i++) {
            if (LIFE[i] <= 0.0F) {
                continue;
            }
            float distance = Math.min(LIFE[i], speed * SPEED_FACTOR[i] * dt);
            X[i] += DIR_X[i] * distance;
            Z[i] += DIR_Z[i] * distance;
            LIFE[i] -= distance;
        }

        // Visibility has its own single gate. Physical gust strength used to suppress both frequency and
        // opacity, making medium rain/wind almost invisible. Keep the >0.4 threshold, fully visible at 0.5.
        float activation = smoothstep(0.4F, 0.5F, Math.min((float) Config.rainIntensity, Wind.speed / 15.0F));
        float severity = windSeverity();
        float rate = EVENT_RATE * activation * (1.0F + 2.0F * severity);
        if (canSpawn && rate > 0.0F && dt > 0.0F) {
            nextEvent -= rate * dt;
            while (nextEvent <= 0.0) {
                spawn(world, camX, camY, camZ, severity);
                nextEvent += Math.max(1.0e-6, -Math.log(1.0 - RANDOM.nextDouble()) * variation());
            }
        }

        A.clear();
        B.clear();
        C.clear();
        count = 0;
        atCamera = 0.0F;
        veilAtCamera = 0.0F;
        for (int i = 0; i < MAX_GUSTS; i++) {
            if (LIFE[i] <= 0.0F) {
                continue;
            }
            float travel = TRAVEL_LIMIT[i] - LIFE[i];
            float envelope = smoothstep(0.0F, FADE_IN[i], travel)
                    * (1.0F - smoothstep(TRAVEL_LIMIT[i] - FADE_OUT[i], TRAVEL_LIMIT[i], travel));
            float relX = (float) (X[i] - camX);
            float relZ = (float) (Z[i] - camZ);
            float bottom = (float) (BOTTOM[i] - camY);
            A.put(relX).put(bottom).put(relZ).put(envelope);
            B.put(DIR_X[i]).put(DIR_Z[i]).put(HALF_DEPTH[i]).put(HALF_WIDTH[i]);
            // Visual travel speed is separate from the extra physical wind on rain.
            C.put(HEIGHT[i]).put(Wind.gustStrength * FORCE_FACTOR[i]).put(0.0F).put(0.0F);
            float profile = profileAt(i, -relX, -bottom, -relZ, envelope);
            atCamera += profile;
            count++;
        }
        A.flip();
        B.flip();
        C.flip();
        atCamera = Math.min(atCamera, 1.0F);
    }

    /** Gust i's profile at an offset from its centre (x, z) and bottom (y); the shaders' gustProfile. */
    private static float profileAt(int i, float dx, float dy, float dz, float envelope) {
        float along = (dx * DIR_X[i] + dz * DIR_Z[i]) / HALF_DEPTH[i];
        float across = (-dx * DIR_Z[i] + dz * DIR_X[i]) / HALF_WIDTH[i];
        float bottomFade = smoothstep(-1.0F, 1.0F, dy);
        float topFade = 1.0F - smoothstep(HEIGHT[i] - 3.0F, HEIGHT[i], dy);
        return envelope * (float) Math.exp(-along * along - across * across) * bottomFade * topFade;
    }

    private static float smoothstep(float edge0, float edge1, float x) {
        float t = Math.max(0.0F, Math.min(1.0F, (x - edge0) / (edge1 - edge0)));
        return t * t * (3.0F - 2.0F * t);
    }

    /** Increase coverage above wind 0.5. */
    private static float windSeverity() {
        return Math.max(0.0F, Math.min(1.0F, (Wind.speed / 15.0F - 0.5F) / 0.5F));
    }

    /** Wind.speed is 0..15 blocks/s. Base travel is 21 at wind 0.5 and 30 at wind 1. */
    private static float travelSpeed() {
        return 12.0F + 1.2F * Wind.speed;
    }

    /** Independent per-event variation, within 22 percent of the wind-scaled baseline. */
    private static float variation() {
        return 0.78F + 0.44F * RANDOM.nextFloat();
    }

    /** Opacity factor 0.25..1.2, skewed low: most gusts are faint, a few are strong. */
    private static float opacityVariation() {
        float r = RANDOM.nextFloat();
        return 0.25F + 0.95F * r * r;
    }

    /** A short packet starts about 30 blocks upwind, with about five blocks of lateral offset, all varied per event. */
    private static void spawn(World world, double camX, double camY, double camZ, float severity) {
        int slot = -1;
        for (int i = 0; i < MAX_GUSTS; i++) {
            if (LIFE[i] <= 0.0F) {
                slot = i;
                break;
            }
        }
        if (slot < 0) {
            return;
        }
        double angle = Math.atan2(Wind.dirZ, Wind.dirX) + Math.toRadians((RANDOM.nextFloat() * 2.0F - 1.0F) * 12.0F);
        float dirX = (float) Math.cos(angle);
        float dirZ = (float) Math.sin(angle);
        float halfDepth = (1.5F + severity) * variation();
        float halfWidth = 8.0F * variation();
        float upwind = 30.0F * variation();
        float lateral = (RANDOM.nextFloat() * 2.0F - 1.0F) * 5.0F * variation();
        double x = camX - dirX * upwind - dirZ * lateral;
        double z = camZ - dirZ * upwind + dirX * lateral;
        // Spawn at terrain level, only under open sky. The spray shader cuts each fragment out of full blocks.
        int groundX = (int) Math.floor(camX);
        int groundZ = (int) Math.floor(camZ);
        double bottom = Math.min(world.getPrecipitationHeight(groundX, groundZ), camY);
        if (!world.canBlockSeeTheSky((int) Math.floor(x), (int) Math.floor(bottom), (int) Math.floor(z))) {
            return;
        }
        X[slot] = x;
        Z[slot] = z;
        BOTTOM[slot] = bottom;
        DIR_X[slot] = dirX;
        DIR_Z[slot] = dirZ;
        HALF_DEPTH[slot] = halfDepth;
        HALF_WIDTH[slot] = halfWidth;
        HEIGHT[slot] = 4.3F * variation();
        SPEED_FACTOR[slot] = variation();
        FORCE_FACTOR[slot] = variation();
        TRAVEL_LIMIT[slot] = 65.0F * variation();
        FADE_IN[slot] = 4.0F * variation();
        FADE_OUT[slot] = 13.0F * variation();
        LIFE[slot] = TRAVEL_LIMIT[slot];

        GustSpray.Packet packet = new GustSpray.Packet();
        packet.x = X[slot];
        packet.y = BOTTOM[slot];
        packet.z = Z[slot];
        packet.dirX = dirX;
        packet.dirZ = dirZ;
        packet.speedFactor = SPEED_FACTOR[slot];
        packet.opacity = (1.0F + 0.2F * severity) * opacityVariation();
        packet.thickness = (1.1F + 0.3F * severity) * variation();
        packet.halfDepth = halfDepth;
        packet.halfWidth = halfWidth;
        packet.lowAltitude = 0.5F * variation();
        packet.heightSpread = 3.3F * variation();
        packet.delay = 0.06F * variation();
        packet.travelLimit = TRAVEL_LIMIT[slot];
        packet.fadeIn = FADE_IN[slot];
        packet.fadeOut = FADE_OUT[slot];
        packet.drift = 0.04F * variation();
        packet.driftFrequency = 0.7F * variation();
        packet.count = Math.max(1, Math.round((16.0F + 16.0F * severity) * variation()));
        GustSpray.spawn(packet);
    }

    /** Uploads the live gusts to the given uniform locations (arrays A, B, C and the count); -1 locations are skipped. */
    static void upload(int locationA, int locationB, int locationC, int locationCount) {
        if (locationCount >= 0) {
            GL20.glUniform1i(locationCount, count);
        }
        if (count == 0) {
            return;
        }
        if (locationA >= 0) {
            GL20.glUniform4fv(locationA, A);
        }
        if (locationB >= 0) {
            GL20.glUniform4fv(locationB, B);
        }
        if (locationC >= 0) {
            GL20.glUniform4fv(locationC, C);
        }
    }

    /** Uploads the gusts to a program that names them uGustA, uGustB, uGustC and uGustCount. */
    static void upload(int program) {
        upload(
                GL20.glGetUniformLocation(program, "uGustA"),
                GL20.glGetUniformLocation(program, "uGustB"),
                GL20.glGetUniformLocation(program, "uGustC"),
                GL20.glGetUniformLocation(program, "uGustCount"));
    }
}
