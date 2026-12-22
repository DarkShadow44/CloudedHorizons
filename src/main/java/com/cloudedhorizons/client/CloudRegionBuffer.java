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
 * The cloud regions for resolve.comp, generate.comp and interpolate.comp, in one storage buffer, in priority order, as
 * they are at one tick for one level: each region's rectangle, the offset its noise has moved by, the index of its
 * type among the uploaded types ({@link CloudTypeBuffers}), and for the current tick the shifts to the snapshots.
 * <p>
 * A region's offset is rounded to whole voxels of the level ({@link #snap}): moving a region then only moves the same
 * field by whole voxels, instead of sampling the noise anew between the voxels, so its shapes stay the same while it
 * moves. Written before each pass whose regions, tick or level differ from the last upload. The layout is std430 with
 * only vec4/ivec4 fields; it must match the shaders.
 */
final class CloudRegionBuffer {

    /** Storage buffer binding of the regions in the shaders. */
    static final int BINDING = 2;
    /** At most 255 regions: the region map stores a region's index in 8 bits, 255 meaning none (see resolve.comp). */
    static final int MAX_REGIONS = 255;

    /**
     * Bytes per region: rectangle (min x, min z, max x, max z, in level-0 voxels), noise offset (x, z, unused, unused,
     * in level-0 voxels), type (index, unused, unused, unused) and shifts (to the first snapshot x, z, to the second
     * x, z, in the level's voxels; only for the current tick, else 0).
     */
    private static final int REGION_BYTES = 64;

    private final int buffer = GL15.glGenBuffers();
    /** What the last upload was for, to skip the same one again; null regions for none or after a type change. */
    private List<CloudRegion> uploadedRegions;
    private double uploadedTick;
    private double uploadedUnits;
    private double uploadedFromTick;
    private double uploadedToTick;
    /** The regions of the last upload in buffer order: buffer index i is region i of this list. */
    private List<CloudRegion> uploaded = new ArrayList<>();

    /** The next upload writes the buffer even for the same regions and tick: the types changed. */
    void invalidate() {
        uploadedRegions = null;
    }

    /**
     * Fills the buffer with the regions as they are at a snapshot's tick, for a level with voxels of
     * {@code voxelUnits} level-0 voxels; for resolve.comp and generate.comp.
     */
    void uploadAt(List<CloudRegion> regions, List<String> typeIds, double tick, double voxelUnits) {
        upload(regions, typeIds, tick, voxelUnits, Double.NaN, Double.NaN);
    }

    /**
     * Fills the buffer with the regions as they are at the current tick, with each region's shifts to the two
     * snapshots in use (at {@code fromTick} and {@code toTick}); for resolve.comp and interpolate.comp. Returns the
     * uploaded regions in buffer order, which the region map's indices (and so the faces) refer to.
     */
    List<CloudRegion> uploadNow(List<CloudRegion> regions, List<String> typeIds, double tick, double voxelUnits,
            double fromTick, double toTick) {
        upload(regions, typeIds, tick, voxelUnits, fromTick, toTick);
        return uploaded;
    }

    /**
     * Fills the buffer with the regions as they are at the given tick ({@link CloudRenderer#regionAgeAt}), in their
     * order, each with the index of its type in {@code typeIds} (the ids of the uploaded types, in their order), and
     * with shifts when the snapshot ticks are numbers. Regions whose lifetime is over at that tick are left out, and so
     * are those whose type is not uploaded and those past {@link #MAX_REGIONS}.
     */
    private void upload(List<CloudRegion> regions, List<String> typeIds, double tick, double voxelUnits,
            double fromTick, double toTick) {
        if (regions == uploadedRegions && tick == uploadedTick
                && voxelUnits == uploadedUnits
                && Double.compare(fromTick, uploadedFromTick) == 0
                && Double.compare(toTick, uploadedToTick) == 0) {
            return;
        }
        uploadedRegions = regions;
        uploadedTick = tick;
        uploadedUnits = voxelUnits;
        uploadedFromTick = fromTick;
        uploadedToTick = toTick;
        uploaded = new ArrayList<>();
        // At least one entry: an empty buffer cannot be bound. The unused entries stay 0, an empty rectangle.
        ByteBuffer data = GLAllocation.createDirectByteBuffer(Math.max(1, regions.size()) * REGION_BYTES);
        int count = 0;
        for (CloudRegion region : regions) {
            int type = typeIds.indexOf(region.typeId);
            double age = CloudRenderer.regionAgeAt(region, tick);
            if (type < 0 || count >= MAX_REGIONS || region.expiredAt(age)) {
                continue;
            }
            double offsetX = snap(region.offsetXAt(age), voxelUnits);
            double offsetZ = snap(region.offsetZAt(age), voxelUnits);
            double centreX = region.minX + region.sizeX / 2.0D + offsetX;
            double centreZ = region.minZ + region.sizeZ / 2.0D + offsetZ;
            double scale = region.scaleAt(age);
            double halfX = region.sizeX * scale / 2.0D;
            double halfZ = region.sizeZ * scale / 2.0D;
            data.putFloat((float) (centreX - halfX)).putFloat((float) (centreZ - halfZ))
                    .putFloat((float) (centreX + halfX)).putFloat((float) (centreZ + halfZ));
            data.putFloat((float) offsetX).putFloat((float) offsetZ).putFloat(0.0F).putFloat(0.0F);
            data.putInt(type).putInt(0).putInt(0).putInt(0);
            if (Double.isNaN(fromTick)) {
                data.putInt(0).putInt(0).putInt(0).putInt(0);
            } else {
                data.putInt(shift(region, fromTick, offsetX, true, voxelUnits))
                        .putInt(shift(region, fromTick, offsetZ, false, voxelUnits))
                        .putInt(shift(region, toTick, offsetX, true, voxelUnits))
                        .putInt(shift(region, toTick, offsetZ, false, voxelUnits));
            }
            uploaded.add(region);
            count++;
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

    /**
     * How many of the level's voxels the region's field lies further along X (or Z) in the snapshot at
     * {@code snapshotTick} than now, given its offset now ({@code offsetNow}, already snapped): where interpolate.comp
     * reads that snapshot for a column now.
     */
    private static int shift(CloudRegion region, double snapshotTick, double offsetNow, boolean x, double voxelUnits) {
        double age = CloudRenderer.regionAgeAt(region, snapshotTick);
        double offset = snap(x ? region.offsetXAt(age) : region.offsetZAt(age), voxelUnits);
        return (int) Math.round((offset - offsetNow) / voxelUnits);
    }

    void bind() {
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING, buffer);
    }

    void unbind() {
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING, 0);
    }
}
