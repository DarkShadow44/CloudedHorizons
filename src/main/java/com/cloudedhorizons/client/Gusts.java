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
    static final int MAX_GUSTS = 16;
    /** Visible at medium wind; full wind triples the number of short packets. */
    private static final float EVENT_RATE = 120.0F / 60.0F;

    private static final Random RANDOM = new Random();
    private static final double[] X = new double[MAX_GUSTS];
    private static final double[] Z = new double[MAX_GUSTS];
    private static final double[] BOTTOM = new double[MAX_GUSTS];
    private static final float[] DIR_X = new float[MAX_GUSTS];
    private static final float[] DIR_Z = new float[MAX_GUSTS];
    private static final float[] SPEED = new float[MAX_GUSTS];
    private static final float[] HALF_DEPTH = new float[MAX_GUSTS];
    private static final float[] HALF_WIDTH = new float[MAX_GUSTS];
    private static final float[] HEIGHT = new float[MAX_GUSTS];
    private static final float[] AGE = new float[MAX_GUSTS];
    /** Seconds the gust lives; 0 for a free slot. */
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
        GustSpray.update(dt);
        for (int i = 0; i < MAX_GUSTS; i++) {
            if (LIFE[i] <= 0.0F) {
                continue;
            }
            X[i] += DIR_X[i] * SPEED[i] * dt;
            Z[i] += DIR_Z[i] * SPEED[i] * dt;
            AGE[i] += dt;
            if (AGE[i] >= LIFE[i]) {
                LIFE[i] = 0.0F;
            }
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
                nextEvent += Math.max(1.0e-6, -Math.log(1.0 - RANDOM.nextDouble()));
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
            float travel = AGE[i] * SPEED[i];
            float envelope = smoothstep(0.0F, 4.0F, travel) * (1.0F - smoothstep(52.0F, 65.0F, travel));
            float relX = (float) (X[i] - camX);
            float relZ = (float) (Z[i] - camZ);
            float bottom = (float) (BOTTOM[i] - camY);
            A.put(relX).put(bottom).put(relZ).put(envelope);
            B.put(DIR_X[i]).put(DIR_Z[i]).put(HALF_DEPTH[i]).put(HALF_WIDTH[i]);
            // Visual travel speed is separate from the extra physical wind on rain.
            C.put(HEIGHT[i]).put(Wind.gustStrength).put(0.0F).put(0.0F);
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

    /** Increase coverage above wind 0.5, with only a modest increase in travel speed. */
    private static float windSeverity() {
        return Math.max(0.0F, Math.min(1.0F, (Wind.speed / 15.0F - 0.5F) / 0.5F));
    }

    /** A short packet starts 30 blocks upwind, with up to five blocks of lateral offset. */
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
        double angle = Math.atan2(Wind.dirZ, Wind.dirX);
        float dirX = (float) Math.cos(angle);
        float dirZ = (float) Math.sin(angle);
        float speed = 60.0F + 12.0F * severity;
        float halfDepth = 1.5F + severity;
        float upwind = 30.0F;
        float lateral = (RANDOM.nextFloat() * 2.0F - 1.0F) * 5.0F;
        X[slot] = camX - dirX * upwind - dirZ * lateral;
        Z[slot] = camZ - dirZ * upwind + dirX * lateral;
        // Spawn around terrain level. The spray shader clips each fragment to local roofs and ground.
        int groundX = (int) Math.floor(camX);
        int groundZ = (int) Math.floor(camZ);
        BOTTOM[slot] = Math.min(world.getPrecipitationHeight(groundX, groundZ), camY);
        DIR_X[slot] = dirX;
        DIR_Z[slot] = dirZ;
        SPEED[slot] = speed;
        HALF_DEPTH[slot] = halfDepth;
        HALF_WIDTH[slot] = 8.0F;
        HEIGHT[slot] = 4.3F;
        AGE[slot] = 0.0F;
        // Long enough to cross the camera's surroundings and as far again.
        LIFE[slot] = 65.0F / speed;
        GustSpray.spawn(
                X[slot], BOTTOM[slot], Z[slot], dirX, dirZ,
                1.0F + 0.2F * severity, speed, 16 + Math.round(16.0F * severity),
                1.1F + 0.3F * severity, halfDepth);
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
