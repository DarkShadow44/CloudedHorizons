package com.cloudedhorizons.client;

import java.nio.ByteBuffer;
import java.util.List;

import net.minecraft.client.renderer.GLAllocation;

import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL43;

import com.cloudedhorizons.CloudType;
import com.cloudedhorizons.NoiseLayer;

/**
 * The cloud types for generate.comp, in two storage buffers: the noise layers of all types one after the other, and
 * the types, each pointing at its range of layers. generate.comp picks a type by its index in the uploaded list.
 * Written only when a type changes. The layouts are std430 with only vec4/ivec4 fields, so there is no padding to get
 * wrong; they must match generate.comp. What of a type depends only on the height is in
 * {@link CloudLodLevel#uploadBias} instead.
 */
final class CloudTypeBuffers {

    /** Storage buffer bindings of the layers and the types in generate.comp. */
    static final int LAYER_BINDING = 0;
    static final int TYPE_BINDING = 1;

    /**
     * Bytes per layer: scale (x, y, z, unused), value (multiplier, offset, unused, unused) and band (bottom, height,
     * fade bottom, fade top).
     */
    private static final int LAYER_BYTES = 48;
    /** Bytes per type: extent (cutoff, bottom, top, unused) and layers (first, count, unused, unused). */
    private static final int TYPE_BYTES = 32;

    private final int layerBuffer = GL15.glGenBuffers();
    private final int typeBuffer = GL15.glGenBuffers();

    /** Replaces the buffers' contents with the types, in their order. */
    void upload(List<CloudType> types) {
        int layerCount = 0;
        for (CloudType type : types) {
            layerCount += type.noiseLayers.size();
        }
        ByteBuffer layers = GLAllocation.createDirectByteBuffer(layerCount * LAYER_BYTES);
        ByteBuffer typeData = GLAllocation.createDirectByteBuffer(types.size() * TYPE_BYTES);
        int first = 0;
        for (CloudType type : types) {
            for (NoiseLayer layer : type.noiseLayers) {
                layers.putFloat((float) layer.scaleX).putFloat((float) layer.scaleY).putFloat((float) layer.scaleZ)
                        .putFloat(0.0F);
                layers.putFloat((float) layer.multiplier).putFloat((float) layer.offset).putFloat(0.0F).putFloat(0.0F);
                layers.putFloat((float) layer.bottom).putFloat((float) layer.height).putFloat((float) layer.fadeBottom)
                        .putFloat((float) layer.fadeTop);
            }
            typeData.putFloat((float) type.cutoff).putFloat((float) type.bottom()).putFloat((float) type.top())
                    .putFloat(0.0F);
            typeData.putInt(first).putInt(type.noiseLayers.size()).putInt(0).putInt(0);
            first += type.noiseLayers.size();
        }
        layers.flip();
        typeData.flip();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, layerBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, layers, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, typeBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, typeData, GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
    }

    /** Binds both buffers to their bindings, for generate.comp. */
    void bind() {
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, LAYER_BINDING, layerBuffer);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, TYPE_BINDING, typeBuffer);
    }

    /** Unbinds both bindings again. */
    void unbind() {
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, LAYER_BINDING, 0);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, TYPE_BINDING, 0);
    }
}
