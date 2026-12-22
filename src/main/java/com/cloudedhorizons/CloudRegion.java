package com.cloudedhorizons;

/**
 * The area of the world that has clouds: a rectangle in X and Z, in units (8 blocks). The clouds are cut off at its
 * edge, and only the voxels inside it are generated, meshed and drawn. There is one region for now, centred on the
 * world origin with the size from the config ({@link Config#regionSizeX}, {@link Config#regionSizeZ}).
 */
public final class CloudRegion {

    /** Minimum corner in units. */
    public final int minX;
    public final int minZ;
    /** Size in units. */
    public final int sizeX;
    public final int sizeZ;

    public CloudRegion(int minX, int minZ, int sizeX, int sizeZ) {
        this.minX = minX;
        this.minZ = minZ;
        this.sizeX = sizeX;
        this.sizeZ = sizeZ;
    }

    /** The region of the given size, centred on the world origin. */
    public static CloudRegion centred(int sizeX, int sizeZ) {
        return new CloudRegion(-sizeX / 2, -sizeZ / 2, sizeX, sizeZ);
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
        return minX == other.minX && minZ == other.minZ && sizeX == other.sizeX && sizeZ == other.sizeZ;
    }

    @Override
    public int hashCode() {
        return ((minX * 31 + minZ) * 31 + sizeX) * 31 + sizeZ;
    }
}
