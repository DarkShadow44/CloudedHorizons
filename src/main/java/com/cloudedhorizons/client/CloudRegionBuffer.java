package com.cloudedhorizons.client;

import java.nio.ByteBuffer;
import java.util.List;

import net.minecraft.client.renderer.GLAllocation;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL43;

import com.cloudedhorizons.CloudRegion;

/**
 * The cloud regions for resolve.comp and generate.comp, in one storage buffer, in priority order, as they are at one
 * tick (a snapshot's): each region's rectangle, the offset its noise has moved by, and the index of its type among
 * the uploaded types ({@link CloudTypeBuffers}). Written before each generation whose tick or regions differ from the
 * last upload. The layout is std430 with only vec4/ivec4 fields; it must match both shaders.
 */
final class CloudRegionBuffer {

    /** Storage buffer binding of the regions in resolve.comp and generate.comp. */
    static final int BINDING = 2;
    /** At most 255 regions: the region map stores a region's index in 8 bits, 255 meaning none (see resolve.comp). */
    static final int MAX_REGIONS = 255;

    /**
     * Bytes per region: rectangle (min x, min z, max x, max z, in voxels), noise offset (x, z, unused, unused, in
     * voxels) and type (index, unused, unused, unused).
     */
    private static final int REGION_BYTES = 48;

    private final int buffer = GL15.glGenBuffers();
    /** The regions and tick of the last upload, to skip the same one again; null for none or after a type change. */
    private List<CloudRegion> uploadedRegions;
    private double uploadedTick;

    /** The next {@link #upload} writes the buffer even for the same regions and tick: the types changed. */
    void invalidate() {
        uploadedRegions = null;
    }

    /**
     * Fills the buffer with the regions as they are at the given tick ({@link CloudRenderer#regionAgeAt}), in their
     * order, each with the index of its type in {@code typeIds} (the ids of the uploaded types, in their order).
     * Regions whose lifetime is over at that tick are left out, and so are those whose type is not uploaded and those
     * past {@link #MAX_REGIONS}.
     */
    void upload(List<CloudRegion> regions, List<String> typeIds, double tick) {
        if (regions == uploadedRegions && tick == uploadedTick) {
            return;
        }
        uploadedRegions = regions;
        uploadedTick = tick;
        // At least one entry: an empty buffer cannot be bound. The unused entries stay 0, an empty rectangle.
        ByteBuffer data = GLAllocation.createDirectByteBuffer(Math.max(1, regions.size()) * REGION_BYTES);
        int count = 0;
        for (CloudRegion region : regions) {
            int type = typeIds.indexOf(region.typeId);
            double age = CloudRenderer.regionAgeAt(region, tick);
            if (type < 0 || count >= MAX_REGIONS || region.expiredAt(age)) {
                continue;
            }
            double[] rect = region.rectAt(age, false);
            data.putFloat((float) rect[0]).putFloat((float) rect[1]).putFloat((float) rect[2]).putFloat((float) rect[3]);
            data.putFloat((float) region.offsetXAt(age)).putFloat((float) region.offsetZAt(age)).putFloat(0.0F)
                    .putFloat(0.0F);
            data.putInt(type).putInt(0).putInt(0).putInt(0);
            count++;
        }
        data.rewind();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, buffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, data, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
    }

    void bind() {
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING, buffer);
    }

    void unbind() {
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, BINDING, 0);
    }
}
