package com.cloudedhorizons.client;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.renderer.GLAllocation;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL43;

import com.cloudedhorizons.CloudRegion;

/**
 * The cloud regions for resolve.comp and combine.comp, in one storage buffer, in priority order, as they are at the
 * current tick for one level: each region's rectangle, the index of its type among the uploaded types
 * ({@link CloudTypeBuffers}), where the level lies in its own coordinates, and its noise tiles
 * ({@link CloudNoiseTiles}). Written by each level before its passes. The layout is std430 with only vec4/ivec4 fields;
 * it must match the shaders.
 */
final class CloudRegionBuffer {

    /** Storage buffer binding of the regions in the shaders. */
    static final int BINDING = 2;
    /** At most 255 regions: the region map stores a region's index in 8 bits, 255 meaning none (see resolve.comp). */
    static final int MAX_REGIONS = 255;

    /**
     * Bytes per region: rectangle (min x, min z, max x, max z, in level-0 voxels), type (index, the level's voxel 0 in
     * the region's coordinates x, z, tiles along Z) and tiles (first tile x, z, tiles along X, index of the first
     * slot).
     */
    private static final int REGION_BYTES = 48;

    /**
     * A region as it is at one tick, for one level. Its offset is rounded to whole voxels of the level ({@link #snap}):
     * moving a region then only moves the same field by whole voxels, instead of sampling the noise anew between the
     * voxels, so its shapes and its noise tiles stay the same while it moves.
     */
    static final class Placed {

        final CloudRegion region;
        /** Index of its type among the uploaded types. */
        final int type;
        /** How far it has moved, in the level's voxels. */
        final int offsetX;
        final int offsetZ;
        /** Its rectangle in level-0 voxels. */
        final double minX;
        final double minZ;
        final double maxX;
        final double maxZ;
        /** The level's voxel 0 in the region's own coordinates; set by {@link CloudNoiseTiles}, like the tiles. */
        int homeX;
        int homeZ;
        /** Its first tile, its number of tiles, and the index of the first one's slot. */
        int tileX;
        int tileZ;
        int tilesX;
        int tilesZ;
        int firstEntry;

        Placed(CloudRegion region, int type, double age, int voxelUnits) {
            this.region = region;
            this.type = type;
            double movedX = snap(region.offsetXAt(age), voxelUnits);
            double movedZ = snap(region.offsetZAt(age), voxelUnits);
            offsetX = (int) Math.round(movedX / voxelUnits);
            offsetZ = (int) Math.round(movedZ / voxelUnits);
            double centreX = region.minX + region.sizeX / 2.0D + movedX;
            double centreZ = region.minZ + region.sizeZ / 2.0D + movedZ;
            double scale = region.scaleAt(age);
            double halfX = region.sizeX * scale / 2.0D;
            double halfZ = region.sizeZ * scale / 2.0D;
            minX = centreX - halfX;
            minZ = centreZ - halfZ;
            maxX = centreX + halfX;
            maxZ = centreZ + halfZ;
        }
    }

    private final int buffer = GL15.glGenBuffers();

    /**
     * The regions as they are at the given tick ({@link CloudRenderer#regionAgeAt}), in their order, for a level with
     * voxels of {@code voxelUnits} level-0 voxels. {@code typeIds} are the ids of the uploaded types, in their order.
     * Regions whose lifetime is over are left out, and so are those whose type is not uploaded and those past
     * {@link #MAX_REGIONS}.
     */
    static List<Placed> place(List<CloudRegion> regions, List<String> typeIds, double tick, int voxelUnits) {
        List<Placed> placed = new ArrayList<>();
        for (CloudRegion region : regions) {
            int type = typeIds.indexOf(region.typeId);
            double age = CloudRenderer.regionAgeAt(region, tick);
            if (type >= 0 && placed.size() < MAX_REGIONS && !region.expiredAt(age)) {
                placed.add(new Placed(region, type, age, voxelUnits));
            }
        }
        return placed;
    }

    /** Fills the buffer; the region map's indices (and so the faces') refer to this list. */
    void upload(List<Placed> regions) {
        // At least one entry: an empty buffer cannot be bound. The unused entry stays 0, an empty rectangle.
        ByteBuffer data = GLAllocation.createDirectByteBuffer(Math.max(1, regions.size()) * REGION_BYTES);
        for (Placed region : regions) {
            data.putFloat((float) region.minX).putFloat((float) region.minZ).putFloat((float) region.maxX)
                    .putFloat((float) region.maxZ);
            data.putInt(region.type).putInt(region.homeX).putInt(region.homeZ).putInt(region.tilesZ);
            data.putInt(region.tileX).putInt(region.tileZ).putInt(region.tilesX).putInt(region.firstEntry);
        }
        data.rewind();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, data, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
    }

    /** An offset in level-0 voxels rounded to whole voxels of a level with voxels of {@code voxelUnits}. */
    static double snap(double offset, double voxelUnits) {
        return Math.round(offset / voxelUnits) * voxelUnits;
    }

    void bind() {
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING, buffer);
    }

    void unbind() {
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING, 0);
    }
}
