package com.cloudedhorizons;

/**
 * One noise layer of a cloud type. The noise is the sum over all layers of
 * {@code snoise(position / scale, time) * multiplier + offset}, with the position in units (8 blocks); the cutoff is
 * applied to that sum. Within {@link #fadeBottom} and {@link #fadeTop} of the field's bottom and top, the layer's
 * value falls linearly to its minimum, {@code offset - |multiplier|}, reached at the edge.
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
    /** Fade limits in units. */
    public static final double MIN_FADE = 0.0D;
    public static final double MAX_FADE = 1000.0D;

    /** Noise feature size along each axis, in units. */
    public double scaleX = 32.0D;
    public double scaleY = 32.0D;
    public double scaleZ = 32.0D;
    public double multiplier = 1.0D;
    public double offset = 0.0D;
    /** Distance from the field's bottom and top over which the layer falls off, in units; 0 = no fall-off. */
    public double fadeBottom = 0.0D;
    public double fadeTop = 0.0D;

    public NoiseLayer copy() {
        NoiseLayer c = new NoiseLayer();
        c.scaleX = scaleX;
        c.scaleY = scaleY;
        c.scaleZ = scaleZ;
        c.multiplier = multiplier;
        c.offset = offset;
        c.fadeBottom = fadeBottom;
        c.fadeTop = fadeTop;
        return c;
    }
}
