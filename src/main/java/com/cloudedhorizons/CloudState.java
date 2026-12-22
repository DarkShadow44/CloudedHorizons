package com.cloudedhorizons;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import cpw.mods.fml.common.network.ByteBufUtils;
import io.netty.buffer.ByteBuf;

/**
 * What shapes the clouds, which every player must share to see the same clouds: the regions, the cloud types they
 * use, and the settings that change the noise. The server sends it to the clients
 * ({@link com.cloudedhorizons.network.CloudStateMessage}); the renderer reads these only from here. Rendering settings
 * (LOD size, render distance, fades, interpolation ticks, cloud height) are not part of it and stay per client in
 * {@link Config}; so does the morph time, which has its own sync. Not changed after it is created.
 */
public final class CloudState {

    /** The regions, in priority order (see {@link CloudRegion}). */
    public final List<CloudRegion> regions;
    /** The cloud types by id, at least those the regions use; their order is the order on the GPU. */
    public final Map<String, CloudType> types;
    public final int seed;
    public final boolean psrdNoise;
    public final double softness;
    public final double dropOff;

    public CloudState(List<CloudRegion> regions, Map<String, CloudType> types, int seed, boolean psrdNoise,
            double softness, double dropOff) {
        this.regions = regions;
        this.types = types;
        this.seed = seed;
        this.psrdNoise = psrdNoise;
        this.softness = softness;
        this.dropOff = dropOff;
    }

    /**
     * The state of the given regions and seed, with this side's types and settings. The config's type is
     * {@link Config#cloudType} itself, the draft the config screen edits, so edits show live; the other types are the
     * saved ones ({@link CloudTypes}). A type that does not exist is left out, and its regions are not drawn.
     */
    public static CloudState of(List<CloudRegion> regions, int seed) {
        Map<String, CloudType> types = new LinkedHashMap<>();
        for (CloudRegion region : regions) {
            if (types.containsKey(region.typeId)) {
                continue;
            }
            boolean draft = region.typeId.equals(Config.cloudTypeId);
            CloudType type = draft ? Config.cloudType : CloudTypes.get(region.typeId);
            if (type != null) {
                types.put(region.typeId, type);
            }
        }
        return new CloudState(regions, types, seed, Config.psrdNoise, Config.softness, Config.dropOff);
    }

    /**
     * The state from this side's config alone, for a server without the mod: one region of the config's type and size,
     * centred on the world origin, and the config's seed.
     */
    public static CloudState fromConfig() {
        return of(
                Collections
                        .singletonList(CloudRegion.centred(Config.cloudTypeId, Config.regionSizeX, Config.regionSizeZ)),
                Config.seed);
    }

    /**
     * The storminess the clouds are drawn with: one value for all of them until it comes per column (see Todo), the
     * first region's type's; 0 without regions.
     */
    public double storminess() {
        if (regions.isEmpty()) {
            return 0.0D;
        }
        CloudType type = types.get(regions.get(0).typeId);
        return type == null ? 0.0D : type.storminess;
    }

    /**
     * Bottom and top of the clouds' bands in voxels above the global cloud height, like {@link #storminess}: the
     * storm darkening runs from the bottom, fully dark, to the top, white (mesh.fsh). 0 and 1 without regions.
     */
    public double cloudBottom() {
        CloudType type = regions.isEmpty() ? null : types.get(regions.get(0).typeId);
        return type == null ? 0.0D : type.bottom();
    }

    public double cloudTop() {
        CloudType type = regions.isEmpty() ? null : types.get(regions.get(0).typeId);
        return type == null ? 1.0D : type.top();
    }

    /** Writes the state for a network message; {@link #read} reads it back. The types go as their JSON. */
    public void write(ByteBuf buf) {
        buf.writeInt(regions.size());
        for (CloudRegion region : regions) {
            ByteBufUtils.writeUTF8String(buf, region.typeId);
            buf.writeInt(region.minX);
            buf.writeInt(region.minZ);
            buf.writeInt(region.sizeX);
            buf.writeInt(region.sizeZ);
            buf.writeDouble(region.age);
            buf.writeDouble(region.direction);
            buf.writeDouble(region.speed);
            buf.writeDouble(region.lifetime);
            buf.writeDouble(region.growTime);
        }
        buf.writeInt(types.size());
        for (Map.Entry<String, CloudType> entry : types.entrySet()) {
            ByteBufUtils.writeUTF8String(buf, entry.getKey());
            ByteBufUtils.writeUTF8String(buf, entry.getValue().toJson());
        }
        buf.writeInt(seed);
        buf.writeBoolean(psrdNoise);
        buf.writeDouble(softness);
        buf.writeDouble(dropOff);
    }

    /** Reads a state written by {@link #write}. Throws if a type is invalid ({@link CloudType#fromJson}). */
    public static CloudState read(ByteBuf buf) {
        int regionCount = buf.readInt();
        List<CloudRegion> regions = new ArrayList<>(regionCount);
        for (int i = 0; i < regionCount; i++) {
            String typeId = ByteBufUtils.readUTF8String(buf);
            int minX = buf.readInt();
            int minZ = buf.readInt();
            int sizeX = buf.readInt();
            int sizeZ = buf.readInt();
            double age = buf.readDouble();
            double direction = buf.readDouble();
            double speed = buf.readDouble();
            double lifetime = buf.readDouble();
            double growTime = buf.readDouble();
            regions.add(new CloudRegion(typeId, minX, minZ, sizeX, sizeZ, age, direction, speed, lifetime, growTime));
        }
        int typeCount = buf.readInt();
        Map<String, CloudType> types = new LinkedHashMap<>();
        for (int i = 0; i < typeCount; i++) {
            String id = ByteBufUtils.readUTF8String(buf);
            types.put(id, CloudType.fromJson(ByteBufUtils.readUTF8String(buf)));
        }
        int seed = buf.readInt();
        boolean psrdNoise = buf.readBoolean();
        double softness = buf.readDouble();
        double dropOff = buf.readDouble();
        return new CloudState(regions, types, seed, psrdNoise, softness, dropOff);
    }

    /** The types as their ids and JSON, in order: CloudType has no equals of its own. */
    private List<String> typesJson() {
        List<String> json = new ArrayList<>(2 * types.size());
        for (Map.Entry<String, CloudType> entry : types.entrySet()) {
            json.add(entry.getKey());
            json.add(entry.getValue().toJson());
        }
        return json;
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof CloudState)) {
            return false;
        }
        CloudState other = (CloudState) o;
        return regions.equals(other.regions) && typesJson().equals(other.typesJson())
                && seed == other.seed
                && psrdNoise == other.psrdNoise
                && softness == other.softness
                && dropOff == other.dropOff;
    }

    @Override
    public int hashCode() {
        return Objects.hash(regions, typesJson(), seed, psrdNoise, softness, dropOff);
    }
}
