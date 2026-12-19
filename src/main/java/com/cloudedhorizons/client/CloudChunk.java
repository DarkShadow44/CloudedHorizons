package com.cloudedhorizons.client;

import java.nio.IntBuffer;

/**
 * A chunk of {@link CloudRenderer#CHUNK_SIZE} x {@link CloudRenderer#CHUNK_SIZE} voxel columns. Faces store their voxel
 * position inside the chunk and the chunk's index; the chunk's record in the chunk buffer turns that into a world
 * position (see mesh.vsh).
 */
final class CloudChunk {

    /** Bytes per record in the chunk buffer (ivec4). */
    static final int RECORD_BYTES = 16;

    /** World position of the chunk's minimum corner in blocks; Y from the bottom of the cloud field. */
    final int originX;
    final int originY;
    final int originZ;
    /** Voxel size in blocks. */
    final int voxelSize;

    CloudChunk(int originX, int originY, int originZ, int voxelSize) {
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.voxelSize = voxelSize;
    }

    /** Writes the chunk's record: origin (x, y, z) and voxel size. */
    void writeRecord(IntBuffer buffer) {
        buffer.put(originX).put(originY).put(originZ).put(voxelSize);
    }
}
