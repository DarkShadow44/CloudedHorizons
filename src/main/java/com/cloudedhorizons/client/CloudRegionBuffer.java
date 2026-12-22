package com.cloudedhorizons.client;

import java.nio.ByteBuffer;
import java.util.List;

import net.minecraft.client.renderer.GLAllocation;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL43;

import com.cloudedhorizons.CloudRegion;

/**
 * The cloud regions for resolve.comp and generate.comp, in one storage buffer, in priority order: each region's
 * rectangle and the index of its type among the uploaded types ({@link CloudTypeBuffers}). Written only when the
 * regions or the types change. The layout is std430 with only vec4/ivec4 fields; it must match both shaders.
 */
final class CloudRegionBuffer {

    /** Storage buffer binding of the regions in resolve.comp and generate.comp. */
    static final int BINDING = 2;
    /** At most 255 regions: the region map stores a region's index in 8 bits, 255 meaning none (see resolve.comp). */
    static final int MAX_REGIONS = 255;

    /** Bytes per region: rectangle (min x, min z, max x, max z, in voxels) and type (index, unused, unused, unused). */
    private static final int REGION_BYTES = 32;

    private final int buffer = GL15.glGenBuffers();

    /**
     * Replaces the buffer's contents with the regions, in their order, each with the index of its type in
     * {@code typeIds} (the ids of the uploaded types, in their order). Regions whose type is not among them are left
     * out, and so are those past {@link #MAX_REGIONS}.
     */
    void upload(List<CloudRegion> regions, List<String> typeIds) {
        // At least one entry: an empty buffer cannot be bound. The unused entries stay 0, an empty rectangle.
        ByteBuffer data = GLAllocation.createDirectByteBuffer(Math.max(1, regions.size()) * REGION_BYTES);
        int count = 0;
        for (CloudRegion region : regions) {
            int type = typeIds.indexOf(region.typeId);
            if (type < 0 || count >= MAX_REGIONS) {
                continue;
            }
            data.putFloat(region.minX).putFloat(region.minZ).putFloat(region.maxX()).putFloat(region.maxZ());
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
