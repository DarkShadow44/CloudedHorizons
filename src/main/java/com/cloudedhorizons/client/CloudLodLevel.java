package com.cloudedhorizons.client;

import java.nio.ByteBuffer;
import java.util.Random;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;

import com.cloudedhorizons.CloudRegion;
import com.cloudedhorizons.CloudType;
import com.cloudedhorizons.Config;
import com.cloudedhorizons.NoiseLayer;

/**
 * One LOD level of the clouds: a grid of voxels of one size, made of chunks ({@link CloudChunk}), with its textures.
 * The chunks share the textures, so faces are culled across chunk borders. Compute shaders write noise snapshots and
 * interpolate the voxels between them (see {@link #update}); {@link CloudMesh} turns the voxels into faces. The
 * programs, the morph time and the GPU timers are shared ({@link CloudRenderer}).
 */
final class CloudLodLevel {

    /** Voxel size in blocks at level 0: one unit. Level L has voxels of VOXEL_SIZE * 2^L blocks. */
    static final int VOXEL_SIZE = 8;
    /**
     * Thickness of the clouds in units, the same at every level; a level has this many units / its voxel size layers,
     * which must be a multiple of 4 (generator workgroup) and at most 256 (face encoding).
     */
    static final int HEIGHT_UNITS = 32;
    /** Chunk size in voxels along X and Z; must match mesh.comp. Each chunk has its own lists and draw commands. */
    static final int CHUNK_SIZE = 32;

    /** Range of the seed's offset in noise units; both noises repeat every 289 units, so larger adds nothing. */
    private static final double SEED_RANGE = 289.0D;

    /** The level: its voxels are 2^level units. */
    final int level;
    /**
     * Level size in voxels along X and Z, the same at every level: {@link Config#lodSize} chunks. A multiple of 8
     * (generator workgroup), and at most 1024: the mesher's workgroup is one row (SIZE in mesh.comp).
     */
    final int size;
    /** Chunks of the level: (size / {@link #CHUNK_SIZE})^2. */
    final int chunkCount;
    /** Voxel size in units and in blocks. */
    final int voxelUnits;
    final int voxelSize;
    /** Voxel layers: {@link #HEIGHT_UNITS} / voxel size. */
    final int layers;
    /**
     * World position of the level's minimum corner in blocks. The level follows the camera: its centre snaps to whole
     * pairs of its own chunks (see {@link #follow}).
     */
    int originX;
    int originZ;

    /** Set when a setting of the field changes; the snapshots are generated again before the field is drawn next. */
    private boolean dirty = true;
    /** The region of the last {@link #update}; null before the first. */
    private CloudRegion region;
    /**
     * The voxels of the level inside the region, in voxels (x0, z0) to (x1, z1) exclusive: those whose centre is inside
     * it. Only these are meshed; the others count as empty (see mesh.comp).
     */
    private int regionX0;
    private int regionZ0;
    private int regionX1;
    private int regionZ1;
    /**
     * The same area rounded out to whole generator workgroups (8 x 8 columns): only these voxels are generated and
     * interpolated; the rest of the textures is never written.
     */
    private int activeX0;
    private int activeZ0;
    private int activeX1;
    private int activeZ1;
    /** The morph time of the last {@link #update}. */
    private double morphTime;
    /** Voxel field, R8, layout (x, z, y). */
    private int voxelTexture;
    /**
     * Three noise snapshots, R16F, layout (x, z, y): the summed noise at {@link #fromMorphTime} and
     * {@link #toMorphTime}, both complete, which the voxels are interpolated between (see interpolate.comp), and the
     * one after them at {@link #nextMorphTime}, generated a few rows per tick while the clouds morph ({@link #nextRows}
     * done). When the morph time reaches the second, they move on by one: the third must be complete by then.
     */
    private int noiseFromTexture;
    private int noiseToTexture;
    private int noiseNextTexture;
    private double fromMorphTime;
    private double toMorphTime;
    private double nextMorphTime;
    private int nextRows;
    /** The level's chunks, in the mesher's chunk order (row by row along X). */
    private CloudChunk[] chunks;

    /** Creates the level's textures and chunks; needs a current GL 4.3 context (see {@link CloudRenderer}). */
    CloudLodLevel(int level, int size) {
        this.level = level;
        this.size = size;
        chunkCount = (size / CHUNK_SIZE) * (size / CHUNK_SIZE);
        voxelUnits = 1 << level;
        voxelSize = VOXEL_SIZE * voxelUnits;
        layers = HEIGHT_UNITS / voxelUnits;
        if (layers % 4 != 0) {
            throw new IllegalArgumentException(
                    "LOD level " + level + " has " + layers + " layers, needs a multiple of 4");
        }
        originX = -size * voxelSize / 2;
        originZ = -size * voxelSize / 2;
        voxelTexture = createVoxelTexture(GL30.GL_R8);
        noiseFromTexture = createVoxelTexture(GL30.GL_R16F);
        noiseToTexture = createVoxelTexture(GL30.GL_R16F);
        noiseNextTexture = createVoxelTexture(GL30.GL_R16F);
        chunks = createChunks();
    }

    private CloudChunk[] createChunks() {
        int chunksX = size / CHUNK_SIZE;
        CloudChunk[] result = new CloudChunk[chunkCount];
        for (int i = 0; i < chunkCount; i++) {
            int x = originX + i % chunksX * CHUNK_SIZE * voxelSize;
            int z = originZ + i / chunksX * CHUNK_SIZE * voxelSize;
            result[i] = new CloudChunk(x, 0, z, voxelSize);
        }
        return result;
    }

    private int createVoxelTexture(int internalFormat) {
        int texture = GL11.glGenTextures();
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, texture);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GL12.glTexImage3D(
                GL12.GL_TEXTURE_3D,
                0,
                internalFormat,
                size,
                size,
                layers,
                0,
                GL11.GL_RED,
                GL11.GL_UNSIGNED_BYTE,
                (ByteBuffer) null);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
        return texture;
    }

    /** Call after changing a setting that affects the voxel field: both snapshots are generated again. */
    void markDirty() {
        dirty = true;
    }

    /**
     * Moves the level so its centre is the multiple of two of its chunks nearest to the camera (world blocks). The
     * finer level snaps to single chunks of this one, so its area (this level's hole) is always made of whole voxels of
     * this level and inside it. A level that moves is generated again from scratch on the next {@link #update}.
     */
    void follow(double cameraX, double cameraZ) {
        int snap = 2 * CHUNK_SIZE * voxelSize;
        int halfWidth = size * voxelSize / 2;
        int x = (int) Math.round(cameraX / snap) * snap - halfWidth;
        int z = (int) Math.round(cameraZ / snap) * snap - halfWidth;
        if (x == originX && z == originZ) {
            return;
        }
        originX = x;
        originZ = z;
        chunks = createChunks();
        // The region covers other voxels now; update() sets them again and generates from scratch.
        region = null;
    }

    /**
     * Brings the level up to the morph time before it is drawn: after a setting or the region changed, generates the
     * snapshots from scratch; after the morph time advanced ({@code morphed}), continues the snapshots. Either way, the
     * voxels are interpolated. Returns whether they changed, so the mesh must be rebuilt.
     */
    boolean update(double time, boolean morphed, CloudRegion newRegion) {
        morphTime = time;
        if (!newRegion.equals(region)) {
            setRegion(newRegion);
        }
        boolean voxelsChanged = dirty || morphed;
        if (dirty) {
            startSnapshots();
        } else if (morphed) {
            advanceSnapshots();
        }
        dirty = false;
        if (voxelsChanged) {
            CloudRenderer.INTERPOLATE_TIMER.begin();
            interpolate();
            CloudRenderer.INTERPOLATE_TIMER.end();
        }
        return voxelsChanged;
    }

    /** Sets the voxels inside the region and the generated area (see {@link #regionX0}); generates from scratch. */
    private void setRegion(CloudRegion newRegion) {
        region = newRegion;
        regionX0 = regionStart(newRegion.minX, originX);
        regionZ0 = regionStart(newRegion.minZ, originZ);
        regionX1 = Math.max(regionX0, regionStart(newRegion.maxX(), originX));
        regionZ1 = Math.max(regionZ0, regionStart(newRegion.maxZ(), originZ));
        activeX0 = regionX0 / 8 * 8;
        activeZ0 = regionZ0 / 8 * 8;
        activeX1 = (regionX1 + 7) / 8 * 8;
        activeZ1 = (regionZ1 + 7) / 8 * 8;
        dirty = true;
    }

    /**
     * The first voxel along an axis whose centre is at or past {@code edgeUnits}, clamped to the level; the level's
     * origin is in blocks. Voxel i's centre is at origin + (i + 0.5) * voxel size.
     */
    private int regionStart(int edgeUnits, int originBlocks) {
        double voxels = (double) (edgeUnits * VOXEL_SIZE - originBlocks) / voxelSize - 0.5D;
        return Math.max(0, Math.min(size, (int) Math.ceil(voxels)));
    }

    /** The voxels inside the region in voxels (x0, z0, x1, z1), x1 and z1 exclusive; see mesh.comp. */
    int regionX0() {
        return regionX0;
    }

    int regionZ0() {
        return regionZ0;
    }

    int regionX1() {
        return regionX1;
    }

    int regionZ1() {
        return regionZ1;
    }

    /** The voxel texture, R8, layout (x, z, y), read by the mesher. */
    int voxelTexture() {
        return voxelTexture;
    }

    /** The level's chunks, in the mesher's chunk order (row by row along X). */
    CloudChunk[] chunks() {
        return chunks;
    }

    /** Frees the level's textures. */
    void delete() {
        GL11.glDeleteTextures(voxelTexture);
        GL11.glDeleteTextures(noiseFromTexture);
        GL11.glDeleteTextures(noiseToTexture);
        GL11.glDeleteTextures(noiseNextTexture);
    }

    private double interpolationFactor() {
        double span = toMorphTime - fromMorphTime;
        return span == 0.0D ? 0.0D : (morphTime - fromMorphTime) / span;
    }

    /**
     * Generates the first two snapshots completely, around the current morph time, and starts the third; after a
     * setting changed. The snapshots are on a global grid of snapshot steps, not where the morph time happens to be, so
     * every client interpolates between the same snapshots and sees the same clouds.
     */
    private void startSnapshots() {
        double step = CloudRenderer.snapshotStep();
        fromMorphTime = step == 0.0D ? morphTime : Math.floor(morphTime / step) * step;
        toMorphTime = fromMorphTime + step;
        nextMorphTime = toMorphTime + step;
        CloudRenderer.GENERATE_TIMER.begin();
        generate(noiseFromTexture, fromMorphTime, activeZ0, activeZ1);
        generate(noiseToTexture, toMorphTime, activeZ0, activeZ1);
        CloudRenderer.GENERATE_TIMER.end();
        nextRows = activeZ0;
    }

    /**
     * After the morph time advanced: generates the third snapshot as far as the interval has progressed, so it is
     * spread evenly over the interval's ticks, and moves on to the next interval when the morph time reaches the
     * second.
     */
    private void advanceSnapshots() {
        double factor = interpolationFactor();
        if (factor < 0.0D || factor >= 2.0D) {
            // The morph time went backwards past the first snapshot, or jumped ahead by more than a step; start over
            // from here instead of catching up snapshot by snapshot.
            startSnapshots();
            return;
        }
        CloudRenderer.GENERATE_TIMER.begin();
        while (factor >= 1.0D) {
            // Finish the third snapshot and move on by one; the old first one is free for the new third.
            generate(noiseNextTexture, nextMorphTime, nextRows, activeZ1);
            int texture = noiseFromTexture;
            noiseFromTexture = noiseToTexture;
            noiseToTexture = noiseNextTexture;
            noiseNextTexture = texture;
            fromMorphTime = toMorphTime;
            toMorphTime = nextMorphTime;
            nextMorphTime = toMorphTime + CloudRenderer.snapshotStep();
            nextRows = activeZ0;
            factor = interpolationFactor();
        }
        // Whole workgroups of rows (8, see generate.comp).
        int rows = Math.min(activeZ1, activeZ0 + (int) Math.ceil(factor * (activeZ1 - activeZ0) / 8.0D) * 8);
        generate(noiseNextTexture, nextMorphTime, nextRows, rows);
        nextRows = Math.max(nextRows, rows);
        CloudRenderer.GENERATE_TIMER.end();
    }

    /**
     * Writes the noise snapshot for a morph time into a noise texture, for the Z rows from {@code firstRow} up to (not
     * including) {@code endRow}, both multiples of 8 (see generate.comp), and the generated X range.
     */
    private void generate(int texture, double snapshotMorphTime, int firstRow, int endRow) {
        if (endRow <= firstRow || activeX1 <= activeX0) {
            return;
        }
        int program = CloudRenderer.generateProgram;
        // Layered: bind the whole 3D texture, not a single 2D layer, so one dispatch writes every layer.
        GL42.glBindImageTexture(0, texture, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R16F);
        GL20.glUseProgram(program);
        float noiseTime = (float) CloudRenderer.noiseTime(snapshotMorphTime);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uTime"), noiseTime);
        GL20.glUniform2i(GL20.glGetUniformLocation(program, "uOffset"), activeX0, firstRow);
        GL20.glUniform2f(
                GL20.glGetUniformLocation(program, "uOriginUnits"),
                (float) originX / VOXEL_SIZE,
                (float) originZ / VOXEL_SIZE);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uVoxelUnits"), voxelUnits);
        GL20.glUniform4f(
                GL20.glGetUniformLocation(program, "uRegionUnits"),
                region.minX,
                region.minZ,
                region.maxX(),
                region.maxZ());
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uDropOff"), (float) Config.dropOff);
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uPsrdNoise"), Config.psrdNoise ? 1 : 0);
        // java.util.Random's sequence is fixed by its specification, so a seed gives the same offset everywhere.
        Random seedRandom = new Random(Config.seed);
        GL20.glUniform3f(
                GL20.glGetUniformLocation(program, "uSeedOffset"),
                (float) (seedRandom.nextDouble() * SEED_RANGE),
                (float) (seedRandom.nextDouble() * SEED_RANGE),
                (float) (seedRandom.nextDouble() * SEED_RANGE));
        CloudType cloudType = Config.cloudType;
        GL20.glUniform1i(GL20.glGetUniformLocation(program, "uNoiseLayers"), cloudType.noiseLayers.size());
        for (int i = 0; i < cloudType.noiseLayers.size(); i++) {
            NoiseLayer layer = cloudType.noiseLayers.get(i);
            GL20.glUniform3f(
                    GL20.glGetUniformLocation(program, "uLayerScale[" + i + "]"),
                    (float) layer.scaleX,
                    (float) layer.scaleY,
                    (float) layer.scaleZ);
            GL20.glUniform2f(
                    GL20.glGetUniformLocation(program, "uLayerMulOffset[" + i + "]"),
                    (float) layer.multiplier,
                    (float) layer.offset);
            GL20.glUniform2f(
                    GL20.glGetUniformLocation(program, "uLayerBand[" + i + "]"),
                    (float) layer.bottom,
                    (float) layer.height);
            GL20.glUniform2f(
                    GL20.glGetUniformLocation(program, "uLayerFade[" + i + "]"),
                    (float) layer.fadeBottom,
                    (float) layer.fadeTop);
        }
        GL43.glDispatchCompute((activeX1 - activeX0) / 8, (endRow - firstRow) / 8, layers / 4);
        // The noise is read by interpolate.comp through imageLoad.
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT);
        GL42.glBindImageTexture(0, 0, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R16F);
    }

    private void interpolate() {
        if (activeX1 <= activeX0 || activeZ1 <= activeZ0) {
            return;
        }
        int program = CloudRenderer.interpolateProgram;
        GL42.glBindImageTexture(0, noiseFromTexture, 0, true, 0, GL15.GL_READ_ONLY, GL30.GL_R16F);
        GL42.glBindImageTexture(1, noiseToTexture, 0, true, 0, GL15.GL_READ_ONLY, GL30.GL_R16F);
        GL42.glBindImageTexture(2, voxelTexture, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R8);
        GL20.glUseProgram(program);
        float factor = (float) Math.max(0.0D, Math.min(1.0D, interpolationFactor()));
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uFactor"), factor);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uSoftness"), (float) Config.softness);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uCutoff"), (float) Config.cloudType.cutoff);
        GL20.glUniform2i(GL20.glGetUniformLocation(program, "uOffset"), activeX0, activeZ0);
        GL43.glDispatchCompute((activeX1 - activeX0) / 8, (activeZ1 - activeZ0) / 8, layers / 4);
        // The voxels are read by the mesher through texelFetch.
        GL42.glMemoryBarrier(GL42.GL_TEXTURE_FETCH_BARRIER_BIT);
        GL42.glBindImageTexture(0, 0, 0, true, 0, GL15.GL_READ_ONLY, GL30.GL_R16F);
        GL42.glBindImageTexture(1, 0, 0, true, 0, GL15.GL_READ_ONLY, GL30.GL_R16F);
        GL42.glBindImageTexture(2, 0, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_R8);
    }

}
