package com.cloudedhorizons;

/**
 * One noise layer of a cloud type. The noise is the sum over all layers of
 * {@code snoise(position / scale, time) * multiplier + offset}, with the position in voxels; the cutoff is
 * applied to that sum. Each layer has its own height band, {@link #bottom} to {@code bottom + height} in voxels above
 * the global cloud height ({@link Config#cloudHeight}), which moves all layers together. Within {@link #fadeBottom}
 * and {@link #fadeTop} inside the band's edges, the layer's value is lowered linearly by its range above 0
 * ({@code abs(multiplier) + max(offset, 0)}), reached at the edge; outside the band the layer adds nothing.
 * Below the lowest band and above the highest one there is no cloud, whatever the cutoff
 * ({@link CloudType#bottom}, {@link CloudType#top}).
 */
public final class NoiseLayer {

    /** Scale limits in voxels. */
    public static final double MIN_SCALE = 0.1D;
    public static final double MAX_SCALE = 100000.0D;
    /** Multiplier and offset limits. */
    public static final double MIN_MULTIPLIER = -100.0D;
    public static final double MAX_MULTIPLIER = 100.0D;
    public static final double MIN_OFFSET = -100.0D;
    public static final double MAX_OFFSET = 100.0D;
    /** Band limits in voxels. */
    public static final double MIN_BOTTOM = -1000.0D;
    public static final double MAX_BOTTOM = 1000.0D;
    public static final double MIN_HEIGHT = 0.0D;
    public static final double MAX_HEIGHT = 1000.0D;
    /** Fade limits in voxels. */
    public static final double MIN_FADE = 0.0D;
    public static final double MAX_FADE = 1000.0D;

    /** Noise feature size along each axis, in voxels. */
    public double scaleX = 32.0D;
    public double scaleY = 32.0D;
    public double scaleZ = 32.0D;
    public double multiplier = 1.0D;
    public double offset = 0.0D;
    /** The layer's height band: bottom above the global cloud height and thickness, in voxels. */
    public double bottom = 0.0D;
    public double height = 32.0D;
    /** Distance inside the band's edges over which the layer is lowered, in voxels; 0 = cut off flat. */
    public double fadeBottom = 0.0D;
    public double fadeTop = 0.0D;

    public NoiseLayer copy() {
        NoiseLayer c = new NoiseLayer();
        c.scaleX = scaleX;
        c.scaleY = scaleY;
        c.scaleZ = scaleZ;
        c.multiplier = multiplier;
        c.offset = offset;
        c.bottom = bottom;
        c.height = height;
        c.fadeBottom = fadeBottom;
        c.fadeTop = fadeTop;
        return c;
    }
}
