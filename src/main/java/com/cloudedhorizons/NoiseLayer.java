package com.cloudedhorizons;

/**
 * One noise layer of a cloud type. The noise is the sum over all layers of
 * {@code snoise(position / scale, time) * multiplier + offset}, with the position in units (8 blocks); the cutoff is
 * applied to that sum.
 */
public final class NoiseLayer {

    /** Scale limits in units. */
    public static final double MIN_SCALE = 0.1D;
    public static final double MAX_SCALE = 100000.0D;
    /** Multiplier and offset limits. */
    public static final double MIN_MULTIPLIER = -100.0D;
    public static final double MAX_MULTIPLIER = 100.0D;
    public static final double MIN_OFFSET = -100.0D;
    public static final double MAX_OFFSET = 100.0D;

    /** Noise feature size along each axis, in units. */
    public double scaleX = 32.0D;
    public double scaleY = 32.0D;
    public double scaleZ = 32.0D;
    public double multiplier = 1.0D;
    public double offset = 0.0D;

    public NoiseLayer copy() {
        NoiseLayer c = new NoiseLayer();
        c.scaleX = scaleX;
        c.scaleY = scaleY;
        c.scaleZ = scaleZ;
        c.multiplier = multiplier;
        c.offset = offset;
        return c;
    }
}
