package com.cloudedhorizons;

import java.util.ArrayList;
import java.util.List;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

/**
 * Settings of one type of cloud: what its clouds look like. Stored as JSON (see {@link Config}). There is one type
 * for now.
 */
public final class CloudType {

    /** Cutoff limits, the noise's range. */
    public static final double MIN_CUTOFF = -1.0D;
    public static final double MAX_CUTOFF = 1.0D;
    /** Storminess limits. */
    public static final double MIN_STORMINESS = 0.0D;
    public static final double MAX_STORMINESS = 1.0D;
    /** Maximum number of noise layers; must match MAX_NOISE_LAYERS in generate.comp. */
    public static final int MAX_NOISE_LAYERS = 8;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** Threshold for the summed noise layers, -1 to 1: a voxel is cloud where the sum is above it. */
    public double cutoff = 0.0D;
    /**
     * How stormy the clouds are, 0 to 1: fair-weather clouds at 0, darker clouds towards 1. Meant to also decide how
     * heavily they rain and whether they thunder; for now it only darkens them.
     */
    public double storminess = 0.0D;
    /** Noise layers, summed before the cutoff test. Always holds 1 to {@link #MAX_NOISE_LAYERS} layers. */
    public List<NoiseLayer> noiseLayers = new ArrayList<>();

    /** Gson also creates types through this, so keys missing in the JSON keep these defaults. */
    public CloudType() {
        noiseLayers.add(new NoiseLayer());
    }

    public CloudType copy() {
        CloudType c = new CloudType();
        c.cutoff = cutoff;
        c.storminess = storminess;
        c.noiseLayers.clear();
        for (NoiseLayer layer : noiseLayers) {
            c.noiseLayers.add(layer.copy());
        }
        return c;
    }

    /** Bottom of the lowest layer band, in voxels above the global cloud height: no cloud below it. */
    public double bottom() {
        double bottom = Double.POSITIVE_INFINITY;
        for (NoiseLayer layer : noiseLayers) {
            bottom = Math.min(bottom, layer.bottom);
        }
        return bottom;
    }

    /** Top of the highest layer band, in voxels above the global cloud height: no cloud above it. */
    public double top() {
        double top = Double.NEGATIVE_INFINITY;
        for (NoiseLayer layer : noiseLayers) {
            top = Math.max(top, layer.bottom + layer.height);
        }
        return top;
    }

    public String toJson() {
        return GSON.toJson(this);
    }

    /**
     * Parses and checks a type. Keys missing in the JSON keep their defaults.
     *
     * @throws IllegalArgumentException with a message saying what is wrong
     */
    public static CloudType fromJson(String json) {
        CloudType type;
        try {
            type = GSON.fromJson(json, CloudType.class);
        } catch (JsonParseException e) {
            throw new IllegalArgumentException("invalid JSON: " + e.getMessage(), e);
        }
        if (type == null) {
            throw new IllegalArgumentException("empty file");
        }
        if (!inRange(type.cutoff, MIN_CUTOFF, MAX_CUTOFF)) {
            throw new IllegalArgumentException("cutoff must be " + MIN_CUTOFF + " to " + MAX_CUTOFF);
        }
        if (!inRange(type.storminess, MIN_STORMINESS, MAX_STORMINESS)) {
            throw new IllegalArgumentException("storminess must be " + MIN_STORMINESS + " to " + MAX_STORMINESS);
        }
        if (type.noiseLayers == null || type.noiseLayers.isEmpty() || type.noiseLayers.size() > MAX_NOISE_LAYERS) {
            throw new IllegalArgumentException("needs 1 to " + MAX_NOISE_LAYERS + " noise layers");
        }
        for (NoiseLayer layer : type.noiseLayers) {
            if (layer == null) {
                throw new IllegalArgumentException("empty noise layer");
            }
            if (!(inRange(layer.scaleX, NoiseLayer.MIN_SCALE, NoiseLayer.MAX_SCALE)
                    && inRange(layer.scaleY, NoiseLayer.MIN_SCALE, NoiseLayer.MAX_SCALE)
                    && inRange(layer.scaleZ, NoiseLayer.MIN_SCALE, NoiseLayer.MAX_SCALE))) {
                throw new IllegalArgumentException(
                        "noise layer scales must be " + NoiseLayer.MIN_SCALE + " to " + NoiseLayer.MAX_SCALE);
            }
            if (!inRange(layer.multiplier, NoiseLayer.MIN_MULTIPLIER, NoiseLayer.MAX_MULTIPLIER)) {
                throw new IllegalArgumentException(
                        "noise layer multiplier must be " + NoiseLayer.MIN_MULTIPLIER
                                + " to "
                                + NoiseLayer.MAX_MULTIPLIER);
            }
            if (!inRange(layer.offset, NoiseLayer.MIN_OFFSET, NoiseLayer.MAX_OFFSET)) {
                throw new IllegalArgumentException(
                        "noise layer offset must be " + NoiseLayer.MIN_OFFSET + " to " + NoiseLayer.MAX_OFFSET);
            }
            if (!inRange(layer.bottom, NoiseLayer.MIN_BOTTOM, NoiseLayer.MAX_BOTTOM)) {
                throw new IllegalArgumentException(
                        "noise layer bottom must be " + NoiseLayer.MIN_BOTTOM + " to " + NoiseLayer.MAX_BOTTOM);
            }
            if (!inRange(layer.height, NoiseLayer.MIN_HEIGHT, NoiseLayer.MAX_HEIGHT)) {
                throw new IllegalArgumentException(
                        "noise layer height must be " + NoiseLayer.MIN_HEIGHT + " to " + NoiseLayer.MAX_HEIGHT);
            }
            if (!(inRange(layer.fadeBottom, NoiseLayer.MIN_FADE, NoiseLayer.MAX_FADE)
                    && inRange(layer.fadeTop, NoiseLayer.MIN_FADE, NoiseLayer.MAX_FADE))) {
                throw new IllegalArgumentException(
                        "noise layer fades must be " + NoiseLayer.MIN_FADE + " to " + NoiseLayer.MAX_FADE);
            }
        }
        return type;
    }

    /** False for NaN. */
    private static boolean inRange(double v, double min, double max) {
        return v >= min && v <= max;
    }
}
