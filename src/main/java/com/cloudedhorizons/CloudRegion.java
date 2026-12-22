package com.cloudedhorizons;

/**
 * An area of the world with clouds of one type: a rectangle in X and Z, in voxels. The clouds thin out towards its
 * edge, and outside all regions there are none. Regions come in a list whose order is their priority: where several
 * overlap, the last one wins. The server keeps them per dimension ({@link CloudRegions}); without the mod on the
 * server, the client has one, centred on the world origin with the type and size from its config
 * ({@link CloudState#fromConfig}).
 * <p>
 * A region moves and lives by its age, in region ticks: the server adds {@link Config#regionSpeed} to it every tick.
 * It moves from its spawn rectangle along its direction at its speed, and its noise moves with it (the offset), so
 * its clouds keep their shape while it travels. Over its grow time it grows from its centre to full size, and shrinks
 * back over the same time before its lifetime ends. Not changed after it is created: {@link #aged} makes an older copy.
 */
public final class CloudRegion {

    /** World coordinates per voxel: a level-0 voxel's width, which regions are measured in (as CloudLodLevel). */
    public static final int VOXEL_SIZE = 8;

    /** The id of the region's cloud type (see {@link CloudTypes}). */
    public final String typeId;
    /** Minimum corner in voxels when spawned. */
    public final int minX;
    public final int minZ;
    /** Full size in voxels. */
    public final int sizeX;
    public final int sizeZ;
    /** Region ticks lived. */
    public final double age;
    /** Direction it moves in, in degrees like an entity's yaw: 0 towards +Z, 90 towards -X. */
    public final double direction;
    /** Voxels per region tick. */
    public final double speed;
    /** Region ticks it lives; 0 for ever. */
    public final double lifetime;
    /** Region ticks it takes to grow to full size, and to shrink at the end; 0 for neither. */
    public final double growTime;

    public CloudRegion(String typeId, int minX, int minZ, int sizeX, int sizeZ, double age, double direction,
            double speed, double lifetime, double growTime) {
        this.typeId = typeId;
        this.minX = minX;
        this.minZ = minZ;
        this.sizeX = sizeX;
        this.sizeZ = sizeZ;
        this.age = age;
        this.direction = direction;
        this.speed = speed;
        this.lifetime = lifetime;
        this.growTime = growTime;
    }

    /** The region of the given type and size, centred on the world origin; it stays there for ever. */
    public static CloudRegion centred(String typeId, int sizeX, int sizeZ) {
        return new CloudRegion(typeId, -sizeX / 2, -sizeZ / 2, sizeX, sizeZ, 0.0D, 0.0D, 0.0D, 0.0D, 0.0D);
    }

    /**
     * A new region of the given type around a centre, both in world coordinates, rounded to whole voxels and at least
     * one voxel wide. The speed is in world coordinates per tick; lifetime and grow time in ticks.
     */
    public static CloudRegion spawn(String typeId, double centreX, double centreZ, int sizeX, int sizeZ,
            double lifetime, double growTime, double direction, double speed) {
        int voxelsX = Math.max(1, Math.round((float) sizeX / VOXEL_SIZE));
        int voxelsZ = Math.max(1, Math.round((float) sizeZ / VOXEL_SIZE));
        int minX = (int) Math.round(centreX / VOXEL_SIZE - voxelsX / 2.0D);
        int minZ = (int) Math.round(centreZ / VOXEL_SIZE - voxelsZ / 2.0D);
        return new CloudRegion(
                typeId,
                minX,
                minZ,
                voxelsX,
                voxelsZ,
                0.0D,
                direction,
                speed / VOXEL_SIZE,
                lifetime,
                growTime);
    }

    /** The same region, older by the given region ticks. */
    public CloudRegion aged(double ticks) {
        return new CloudRegion(typeId, minX, minZ, sizeX, sizeZ, age + ticks, direction, speed, lifetime, growTime);
    }

    /** Whether the region's lifetime is over at the given age. */
    public boolean expiredAt(double atAge) {
        return lifetime > 0.0D && atAge >= lifetime;
    }

    /** How far it has moved along X at the given age, in voxels: also its noise's offset. */
    public double offsetXAt(double atAge) {
        return -Math.sin(Math.toRadians(direction)) * speed * atAge;
    }

    /** How far it has moved along Z at the given age, in voxels. */
    public double offsetZAt(double atAge) {
        return Math.cos(Math.toRadians(direction)) * speed * atAge;
    }

    /** Its size at the given age as a share of the full size: growing at the start, shrinking at the end. */
    public double scaleAt(double atAge) {
        if (growTime <= 0.0D) {
            return 1.0D;
        }
        double scale = Math.min(1.0D, Math.max(0.0D, atAge / growTime));
        if (lifetime > 0.0D) {
            scale = Math.min(scale, Math.max(0.0D, (lifetime - atAge) / growTime));
        }
        return scale;
    }

    /** Its rectangle at the given age in voxels (min x, min z, max x, max z); {@code full} ignores the growing. */
    public double[] rectAt(double atAge, boolean full) {
        double centreX = minX + sizeX / 2.0D + offsetXAt(atAge);
        double centreZ = minZ + sizeZ / 2.0D + offsetZAt(atAge);
        double scale = full ? 1.0D : scaleAt(atAge);
        double halfX = sizeX * scale / 2.0D;
        double halfZ = sizeZ * scale / 2.0D;
        return new double[] { centreX - halfX, centreZ - halfZ, centreX + halfX, centreZ + halfZ };
    }

    /** Whether the point (x, z) in voxels is inside it now: on the minimum edge, but not on the maximum one. */
    public boolean contains(double x, double z) {
        double[] rect = rectAt(age, false);
        return x >= rect[0] && x < rect[2] && z >= rect[1] && z < rect[3];
    }

    /** Equal when all but the age are: the age changes every tick, which alone does not make another region. */
    @Override
    public boolean equals(Object o) {
        if (!(o instanceof CloudRegion)) {
            return false;
        }
        CloudRegion other = (CloudRegion) o;
        return typeId.equals(other.typeId) && minX == other.minX
                && minZ == other.minZ
                && sizeX == other.sizeX
                && sizeZ == other.sizeZ
                && direction == other.direction
                && speed == other.speed
                && lifetime == other.lifetime
                && growTime == other.growTime;
    }

    @Override
    public int hashCode() {
        return (((typeId.hashCode() * 31 + minX) * 31 + minZ) * 31 + sizeX) * 31 + sizeZ;
    }
}
