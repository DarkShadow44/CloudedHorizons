package com.cloudedhorizons;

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

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** Threshold for the noise, -1 to 1: a voxel is cloud where the noise is above it. */
    public double cutoff = 0.0D;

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
        if (!(type.cutoff >= MIN_CUTOFF && type.cutoff <= MAX_CUTOFF)) {
            throw new IllegalArgumentException("cutoff must be " + MIN_CUTOFF + " to " + MAX_CUTOFF);
        }
        return type;
    }
}
