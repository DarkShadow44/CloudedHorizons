package com.cloudedhorizons.client;

import net.minecraft.world.World;

import com.cloudedhorizons.Config;

/**
 * The wind shared by the rain and the swaying plants, updated once per frame by {@link RainRenderer} (also without
 * rain). The wind blows towards {@code Config.windDirection}; gusts add up to {@link #gustStrength} along it. Gusts
 * only form when both the rain and the wind are above 0.4 (full from 0.7). Broad gust fronts move downwind past the
 * camera; they set the plant waves' phase. Visible gusts are separate local events ({@link Gusts}).
 * <p>
 * The gust field is tiled value noise in the wind's frame (GUST_ALONG x GUST_ACROSS block cells, GUST_CELLS per
 * tile in the shaders); {@link #gustAlong}/{@link #gustAcross} are the camera's position in that frame minus the
 * front travel, wrapped here in double so the shaders stay precise and continuous.
 */
public final class Wind {

    /** Wind speed at {@code Config.windSpeed} 1, in blocks per second. */
    private static final float MAX_WIND = 15.0F;
    /** Gust tile in blocks along and across the wind; must match GUST_ALONG/ACROSS x GUST_CELLS in the shaders. */
    static final double GUST_PERIOD_ALONG = 40.0D * 16.0D;
    static final double GUST_PERIOD_ACROSS = 50.0D * 16.0D;
    /** Wrap of the front travel: a multiple of both gust tiles (640, 800). */
    private static final double FRONT_PERIOD = 64000.0D;

    /** Unit direction the wind blows towards. */
    static float dirX;
    static float dirZ;
    /** Steady wind speed, blocks per second. */
    static float speed;
    /** Extra wind speed at a gust's peak, blocks per second. */
    static float gustStrength;
    static float gustAlong;
    static float gustAcross;
    /** Seconds of game time, wrapped hourly for float precision. */
    static float time;
    /**
     * Distance the gust fronts have travelled, accumulated so that changing the wind or the intensity changes their
     * speed without making the field jump. Stops while the game is paused.
     */
    private static double frontTravel;
    private static double lastTime = Double.NaN;

    private Wind() {}

    static void update(World world, float partialTicks, double camX, double camZ, float intensity) {
        double yaw = Math.toRadians(Config.windDirection);
        dirX = (float) -Math.sin(yaw);
        dirZ = (float) Math.cos(yaw);
        speed = MAX_WIND * (float) Config.windSpeed;
        float gate = ramp(intensity) * ramp((float) Config.windSpeed);
        gustStrength = gate * (speed * (0.4F + 0.8F * intensity) + 4.0F * intensity * intensity);
        double frontSpeed = 1.0D + 0.3D * speed + 0.2D * gustStrength;
        double now = world.getTotalWorldTime() + partialTicks;
        double seconds = (now - lastTime) / 20.0D;
        if (seconds > 0.0D && seconds <= 5.0D) {
            frontTravel = wrap(frontTravel + seconds * frontSpeed, FRONT_PERIOD);
        }
        lastTime = now;
        double along = camX * dirX + camZ * dirZ - frontTravel;
        double across = -camX * dirZ + camZ * dirX;
        gustAlong = (float) wrap(along, GUST_PERIOD_ALONG);
        gustAcross = (float) wrap(across, GUST_PERIOD_ACROSS);
        time = (float) ((world.getTotalWorldTime() % 72000L + partialTicks) / 20.0D);
    }

    /** 0 up to 0.4, rising smoothly to 1 at 0.7. */
    private static float ramp(float value) {
        float t = Math.max(0.0F, Math.min(1.0F, (value - 0.4F) / 0.3F));
        return t * t * (3.0F - 2.0F * t);
    }

    /** {@code value} modulo {@code period}, in [0, period). */
    static double wrap(double value, double period) {
        double m = value % period;
        return m < 0.0D ? m + period : m;
    }
}
