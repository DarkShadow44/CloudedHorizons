package com.cloudedhorizons.client;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.cloudedhorizons.CloudRegion;
import com.cloudedhorizons.CloudType;
import com.cloudedhorizons.Config;

/**
 * What shapes the clouds, which every player must share to see the same clouds: the regions, the cloud types they
 * use, and the settings that change the noise and its snapshots. The renderer reads these only from here, so they can
 * come from the server later; for now they come from the local config ({@link #fromConfig}). Rendering settings (LOD
 * size, render distance, fades) are not part of it and stay per client in {@link Config}; so does the morph time,
 * which has its own sync.
 */
final class CloudState {

    /** The regions, in priority order (see {@link CloudRegion}). */
    final List<CloudRegion> regions;
    /** The cloud types by id, at least those the regions use; their order is the order on the GPU. */
    final Map<String, CloudType> types;
    final int seed;
    final boolean psrdNoise;
    final double softness;
    final double dropOff;
    final int interpolationTicks;

    CloudState(List<CloudRegion> regions, Map<String, CloudType> types, int seed, boolean psrdNoise, double softness,
            double dropOff, int interpolationTicks) {
        this.regions = regions;
        this.types = types;
        this.seed = seed;
        this.psrdNoise = psrdNoise;
        this.softness = softness;
        this.dropOff = dropOff;
        this.interpolationTicks = interpolationTicks;
    }

    /**
     * The state from the local config: one region of the config's type and size, centred on the world origin. The
     * type is {@link Config#cloudType} itself, the draft the config screen edits, so edits show live.
     */
    static CloudState fromConfig() {
        Map<String, CloudType> types = new LinkedHashMap<>();
        types.put(Config.cloudTypeId, Config.cloudType);
        return new CloudState(
                Collections
                        .singletonList(CloudRegion.centred(Config.cloudTypeId, Config.regionSizeX, Config.regionSizeZ)),
                types,
                Config.seed,
                Config.psrdNoise,
                Config.softness,
                Config.dropOff,
                Config.interpolationTicks);
    }

    /**
     * The storminess the clouds are drawn with: one value for all of them until it comes per column (see Todo), the
     * first region's type's; 0 without regions.
     */
    double storminess() {
        if (regions.isEmpty()) {
            return 0.0D;
        }
        CloudType type = types.get(regions.get(0).typeId);
        return type == null ? 0.0D : type.storminess;
    }
}
