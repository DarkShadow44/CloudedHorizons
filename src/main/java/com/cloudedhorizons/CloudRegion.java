package com.cloudedhorizons;

import java.util.List;

/**
 * An area of the world with clouds of one type: a rectangle in X and Z, in voxels. The clouds thin out towards its
 * edge, and outside all regions there are none. Regions come in a list whose order is their priority: where several
 * overlap, the last one wins. There is one region for now, centred on the world origin with the type and size from
 * the config ({@link Config#cloudTypeId}, {@link Config#regionSizeX}, {@link Config#regionSizeZ}).
 */
public final class CloudRegion {

    /** The id of the region's cloud type (see {@link CloudTypes}). */
    public final String typeId;
    /** Minimum corner in voxels. */
    public final int minX;
    public final int minZ;
    /** Size in voxels. */
    public final int sizeX;
    public final int sizeZ;

    public CloudRegion(String typeId, int minX, int minZ, int sizeX, int sizeZ) {
        this.typeId = typeId;
        this.minX = minX;
        this.minZ = minZ;
        this.sizeX = sizeX;
        this.sizeZ = sizeZ;
    }

    /** The region of the given type and size, centred on the world origin. */
    public static CloudRegion centred(String typeId, int sizeX, int sizeZ) {
        return new CloudRegion(typeId, -sizeX / 2, -sizeZ / 2, sizeX, sizeZ);
    }

    /** The smallest rectangle around all the regions in voxels (min x, min z, max x, max z); null for none. */
    public static int[] bounds(List<CloudRegion> regions) {
        if (regions.isEmpty()) {
            return null;
        }
        int[] bounds = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE };
        for (CloudRegion region : regions) {
            bounds[0] = Math.min(bounds[0], region.minX);
            bounds[1] = Math.min(bounds[1], region.minZ);
            bounds[2] = Math.max(bounds[2], region.maxX());
            bounds[3] = Math.max(bounds[3], region.maxZ());
        }
        return bounds;
    }

    public int maxX() {
        return minX + sizeX;
    }

    public int maxZ() {
        return minZ + sizeZ;
    }

    @Override
    public boolean equals(Object o) {
        if (!(o instanceof CloudRegion)) {
            return false;
        }
        CloudRegion other = (CloudRegion) o;
        return typeId.equals(other.typeId) && minX == other.minX
                && minZ == other.minZ
                && sizeX == other.sizeX
                && sizeZ == other.sizeZ;
    }

    @Override
    public int hashCode() {
        return (((typeId.hashCode() * 31 + minX) * 31 + minZ) * 31 + sizeX) * 31 + sizeZ;
    }
}
