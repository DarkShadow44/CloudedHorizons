package com.cloudedhorizons.client;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import net.minecraft.client.renderer.GLAllocation;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.opengl.GL15;
import org.lwjgl.opengl.GL20;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL42;
import org.lwjgl.opengl.GL43;

import com.cloudedhorizons.CloudedHorizons;

/**
 * The noise of one LOD level, in tiles of {@link #TILE_SIZE} x {@link #TILE_SIZE} columns over the level's whole
 * height. A tile holds the noise's two coefficients (see generate.comp), which do not depend on the morph time, and
 * lies in the regions' own coordinates: where its voxels would be if the region had not moved. So a tile is generated
 * once, and stays valid while the clouds morph and the regions move, each in its own direction. A tile's noise only
 * depends on its cloud type and position (and the seed), so regions of the same type share the tiles they have in
 * common.
 * <p>
 * The tiles of all regions lie in one texture, the pool, in any order. {@link #update} finds the tiles the regions need
 * now, generates the missing ones and writes the table combine.comp finds them with. Tiles that are not needed any more
 * keep their slot until another tile takes it, the longest unused first, so coming back to them costs nothing. The pool
 * grows when the needed tiles do not fit, up to {@link #MAX_TILES}.
 */
final class CloudNoiseTiles {

    /** Columns per side of a tile; must match generate.comp and combine.comp. */
    static final int TILE_SIZE = 32;
    /** Tiles along X in the pool; must match generate.comp and combine.comp. */
    private static final int TILES_PER_ROW = 32;
    /** Largest pool: 2048 texels along Z, the size of 3D textures every OpenGL 4.3 driver supports. */
    private static final int MAX_TILES = TILES_PER_ROW * (2048 / TILE_SIZE);

    /** Storage buffer binding of the tiles to generate in generate.comp, and of the slots in combine.comp. */
    private static final int TILE_BINDING = 3;

    /** Range of the seed's offset in noise units; the noise repeats every 289 units, so larger adds nothing. */
    private static final double SEED_RANGE = 289.0D;

    private static final class Tile {

        /** Index of the cloud type among the uploaded types, and the position in tiles, in the regions' coordinates. */
        final int type;
        final int x;
        final int z;
        /** Position in the pool, -1 while it has none. */
        int slot = -1;
        /** The last {@link CloudNoiseTiles#update} that needed it. */
        long lastUpdate;
        /** Squared distance of its centre from the level's centre at that update, in the level's voxels. */
        double distance;

        Tile(int type, int x, int z) {
            this.type = type;
            this.x = x;
            this.z = z;
        }
    }

    /** Voxel layers of the level, and its voxel size in level-0 voxels. */
    private final int layers;
    private final int voxelUnits;
    /** The pool, RG16F, layout (x, z, y); 0 before the first tile. */
    private int texture;
    /** The number of tiles the pool has room for, whole rows of {@link #TILES_PER_ROW}. */
    private int capacity;
    private final ArrayDeque<Integer> freeSlots = new ArrayDeque<>();
    /** The tiles in the pool by {@link #key}, the longest unused first. */
    private final LinkedHashMap<Long, Tile> tiles = new LinkedHashMap<>(64, 0.75F, true);
    private long updates;
    private boolean loggedFull;
    /** The tiles to generate, for generate.comp, and the slots of the regions' tiles, for combine.comp. */
    private final int requestBuffer = GL15.glGenBuffers();
    private final int slotBuffer = GL15.glGenBuffers();

    CloudNoiseTiles(int layers, int voxelUnits) {
        this.layers = layers;
        this.voxelUnits = voxelUnits;
    }

    /** Drops all tiles: the types or the seed changed. */
    void clear() {
        tiles.clear();
        freeSlots.clear();
        for (int slot = 0; slot < capacity; slot++) {
            freeSlots.add(slot);
        }
    }

    /**
     * Makes sure every tile is there that the regions need for the level's voxels in {@code area} outside {@code hole}
     * (x0, z0, x1, z1), sets the regions' tile ranges ({@link CloudRegionBuffer.Placed}) and writes their slots.
     * {@code originX} and {@code originZ} are the world voxels of the level's voxel 0, {@code size} its width.
     */
    void update(List<CloudRegionBuffer.Placed> regions, int[] area, int[] hole, int originX, int originZ, int size) {
        updates++;
        // The regions' tiles, one region after the other, row by row along X; null where none is needed.
        List<Tile> entries = new ArrayList<>();
        List<Tile> needed = new ArrayList<>();
        for (int i = 0; i < regions.size(); i++) {
            CloudRegionBuffer.Placed region = regions.get(i);
            region.firstEntry = entries.size();
            region.homeX = originX - region.offsetX;
            region.homeZ = originZ - region.offsetZ;
            region.tileX = 0;
            region.tileZ = 0;
            region.tilesX = 0;
            region.tilesZ = 0;
            // Every voxel the region touches: resolve.comp decides by the voxels' centres, in floats.
            int x0 = Math.max(area[0], (int) Math.floor(region.minX / voxelUnits - originX));
            int z0 = Math.max(area[1], (int) Math.floor(region.minZ / voxelUnits - originZ));
            int x1 = Math.min(area[2], (int) Math.ceil(region.maxX / voxelUnits - originX));
            int z1 = Math.min(area[3], (int) Math.ceil(region.maxZ / voxelUnits - originZ));
            if (x1 <= x0 || z1 <= z0) {
                continue;
            }
            region.tileX = Math.floorDiv(x0 + region.homeX, TILE_SIZE);
            region.tileZ = Math.floorDiv(z0 + region.homeZ, TILE_SIZE);
            region.tilesX = Math.floorDiv(x1 - 1 + region.homeX, TILE_SIZE) - region.tileX + 1;
            region.tilesZ = Math.floorDiv(z1 - 1 + region.homeZ, TILE_SIZE) - region.tileZ + 1;
            for (int j = 0; j < region.tilesX * region.tilesZ; j++) {
                int tileX = region.tileX + j % region.tilesX;
                int tileZ = region.tileZ + j / region.tilesX;
                // The tile's voxels in the level, as far as the region covers them.
                int left = tileX * TILE_SIZE - region.homeX;
                int top = tileZ * TILE_SIZE - region.homeZ;
                int fromX = Math.max(x0, left);
                int fromZ = Math.max(z0, top);
                int toX = Math.min(x1, left + TILE_SIZE);
                int toZ = Math.min(z1, top + TILE_SIZE);
                boolean inHole = fromX >= hole[0] && fromZ >= hole[1] && toX <= hole[2] && toZ <= hole[3];
                if (inHole || covered(regions, i, fromX + originX, fromZ + originZ, toX + originX, toZ + originZ)) {
                    entries.add(null);
                    continue;
                }
                Tile tile = tiles.computeIfAbsent(
                        key(region.type, tileX, tileZ),
                        key -> new Tile(region.type, tileX, tileZ));
                double distanceX = left + (TILE_SIZE - size) / 2.0D;
                double distanceZ = top + (TILE_SIZE - size) / 2.0D;
                double distance = distanceX * distanceX + distanceZ * distanceZ;
                if (tile.lastUpdate != updates) {
                    tile.lastUpdate = updates;
                    tile.distance = distance;
                    needed.add(tile);
                } else {
                    tile.distance = Math.min(tile.distance, distance);
                }
                entries.add(tile);
            }
        }
        limit(needed);
        reserve(needed.size());
        generate(place(needed));
        writeSlots(entries);
    }

    /** Whether a region of higher priority hides region {@code index} in the given world voxels of this level. */
    private boolean covered(List<CloudRegionBuffer.Placed> regions, int index, int x0, int z0, int x1, int z1) {
        for (int i = index + 1; i < regions.size(); i++) {
            CloudRegionBuffer.Placed above = regions.get(i);
            if (above.minX <= (double) x0 * voxelUnits && above.minZ <= (double) z0 * voxelUnits
                    && above.maxX >= (double) x1 * voxelUnits
                    && above.maxZ >= (double) z1 * voxelUnits) {
                return true;
            }
        }
        return false;
    }

    private static long key(int type, int x, int z) {
        return ((long) type << 56) | ((x & 0xFFFFFFFL) << 28) | (z & 0xFFFFFFFL);
    }

    /** Leaves out the needed tiles farthest from the level's centre when they are more than the pool can hold. */
    private void limit(List<Tile> needed) {
        if (needed.size() <= MAX_TILES) {
            return;
        }
        if (!loggedFull) {
            loggedFull = true;
            CloudedHorizons.LOG.warn(
                    "The clouds need " + needed.size() + " noise tiles, more than the " + MAX_TILES
                            + " that fit: the farthest are left out");
        }
        needed.sort((a, b) -> Double.compare(a.distance, b.distance));
        List<Tile> left = needed.subList(MAX_TILES, needed.size());
        for (Tile tile : left) {
            tiles.remove(key(tile.type, tile.x, tile.z));
            if (tile.slot >= 0) {
                freeSlots.add(tile.slot);
                tile.slot = -1;
            }
        }
        left.clear();
    }

    /**
     * Makes room for {@code count} tiles, and a few more, so the pool does not grow with every tile. The tiles in it
     * keep their slots. An empty pool much larger than needed is replaced by a smaller one.
     */
    private void reserve(int count) {
        int rows = (count + count / 16 + TILES_PER_ROW - 1) / TILES_PER_ROW;
        int wanted = Math.min(MAX_TILES, rows * TILES_PER_ROW);
        boolean oversized = freeSlots.size() == capacity && capacity > 2 * wanted;
        if (count <= capacity && !oversized) {
            return;
        }
        int oldTexture = texture;
        int oldCapacity = capacity;
        texture = wanted == 0 ? 0 : createTexture(wanted);
        capacity = wanted;
        if (oversized) {
            oldCapacity = 0;
            freeSlots.clear();
        } else if (oldTexture != 0) {
            GL43.glCopyImageSubData(
                    oldTexture,
                    GL12.GL_TEXTURE_3D,
                    0,
                    0,
                    0,
                    0,
                    texture,
                    GL12.GL_TEXTURE_3D,
                    0,
                    0,
                    0,
                    0,
                    TILES_PER_ROW * TILE_SIZE,
                    oldCapacity / TILES_PER_ROW * TILE_SIZE,
                    layers);
        }
        for (int slot = oldCapacity; slot < capacity; slot++) {
            freeSlots.add(slot);
        }
        if (oldTexture != 0) {
            GL11.glDeleteTextures(oldTexture);
        }
    }

    private int createTexture(int tileCount) {
        int created = GL11.glGenTextures();
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, created);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL12.GL_TEXTURE_3D, GL12.GL_TEXTURE_MAX_LEVEL, 0);
        GL12.glTexImage3D(
                GL12.GL_TEXTURE_3D,
                0,
                GL30.GL_RG16F,
                TILES_PER_ROW * TILE_SIZE,
                tileCount / TILES_PER_ROW * TILE_SIZE,
                layers,
                0,
                GL30.GL_RG,
                GL11.GL_UNSIGNED_BYTE,
                (ByteBuffer) null);
        GL11.glBindTexture(GL12.GL_TEXTURE_3D, 0);
        return created;
    }

    /** Gives every needed tile a slot, taking those of the longest unused tiles; returns the tiles to generate. */
    private List<Tile> place(List<Tile> needed) {
        List<Tile> missing = new ArrayList<>();
        for (Tile tile : needed) {
            if (tile.slot < 0) {
                missing.add(tile);
            }
        }
        Iterator<Map.Entry<Long, Tile>> oldest = tiles.entrySet().iterator();
        while (freeSlots.size() < missing.size() && oldest.hasNext()) {
            Tile tile = oldest.next().getValue();
            if (tile.lastUpdate != updates) {
                freeSlots.add(tile.slot);
                oldest.remove();
            }
        }
        for (Tile tile : missing) {
            tile.slot = freeSlots.remove();
        }
        return missing;
    }

    private void generate(List<Tile> missing) {
        if (missing.isEmpty()) {
            return;
        }
        ByteBuffer requests = GLAllocation.createDirectByteBuffer(missing.size() * 16);
        for (Tile tile : missing) {
            requests.putInt(tile.x).putInt(tile.z).putInt(tile.slot).putInt(tile.type);
        }
        requests.flip();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, requestBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, requests, GL15.GL_STREAM_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
        CloudRenderer.GENERATE_TIMER.begin();
        int program = CloudRenderer.generateProgram;
        // Layered: bind the whole 3D texture, not a single 2D layer, so one dispatch writes every layer.
        GL42.glBindImageTexture(0, texture, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_RG16F);
        GL20.glUseProgram(program);
        GL20.glUniform1f(GL20.glGetUniformLocation(program, "uVoxelUnits"), voxelUnits);
        // java.util.Random's sequence is fixed by its specification, so a seed gives the same offset everywhere.
        Random seedRandom = new Random(CloudRenderer.state.seed);
        GL20.glUniform3f(
                GL20.glGetUniformLocation(program, "uSeedOffset"),
                (float) (seedRandom.nextDouble() * SEED_RANGE),
                (float) (seedRandom.nextDouble() * SEED_RANGE),
                (float) (seedRandom.nextDouble() * SEED_RANGE));
        CloudRenderer.types.bind();
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, TILE_BINDING, requestBuffer);
        GL43.glDispatchCompute(TILE_SIZE / 8, TILE_SIZE / 8 * missing.size(), layers / 4);
        // Read by combine.comp through imageLoad, and copied when the pool grows.
        GL42.glMemoryBarrier(GL42.GL_SHADER_IMAGE_ACCESS_BARRIER_BIT | GL42.GL_TEXTURE_UPDATE_BARRIER_BIT);
        GL42.glBindImageTexture(0, 0, 0, true, 0, GL15.GL_WRITE_ONLY, GL30.GL_RG16F);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, TILE_BINDING, 0);
        CloudRenderer.types.unbind();
        CloudRenderer.GENERATE_TIMER.end();
    }

    private void writeSlots(List<Tile> entries) {
        // At least one entry: an empty buffer cannot be bound.
        IntBuffer slots = GLAllocation.createDirectIntBuffer(Math.max(1, entries.size()));
        for (Tile tile : entries) {
            slots.put(tile == null ? -1 : tile.slot);
        }
        slots.rewind();
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, slotBuffer);
        GL15.glBufferData(GL43.GL_SHADER_STORAGE_BUFFER, slots, GL15.GL_STREAM_DRAW);
        GL15.glBindBuffer(GL43.GL_SHADER_STORAGE_BUFFER, 0);
    }

    /** Binds the pool to an image unit and the slots to their binding, for combine.comp. */
    void bind(int imageUnit) {
        GL42.glBindImageTexture(imageUnit, texture, 0, true, 0, GL15.GL_READ_ONLY, GL30.GL_RG16F);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, TILE_BINDING, slotBuffer);
    }

    void unbind(int imageUnit) {
        GL42.glBindImageTexture(imageUnit, 0, 0, true, 0, GL15.GL_READ_ONLY, GL30.GL_RG16F);
        GL30.glBindBufferBase(GL43.GL_SHADER_STORAGE_BUFFER, TILE_BINDING, 0);
    }

    /** GPU memory of the pool (RG16F), in bytes. */
    long bytes() {
        return 4L * capacity * TILE_SIZE * TILE_SIZE * layers;
    }

    void delete() {
        if (texture != 0) {
            GL11.glDeleteTextures(texture);
        }
        GL15.glDeleteBuffers(requestBuffer);
        GL15.glDeleteBuffers(slotBuffer);
    }
}
