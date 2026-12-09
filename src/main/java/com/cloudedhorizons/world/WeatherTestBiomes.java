package com.cloudedhorizons.world;

import java.util.List;
import java.util.Random;

import net.minecraft.world.ChunkPosition;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.biome.WorldChunkManager;

/**
 * Fixed biome layout of {@link WeatherTestWorldType}: a 3 x 3 grid of 256-block cells centred on X/Z 0 (borders at
 * -128 and 128), inside the rain cloud's 1000 x 1000 footprint. The outer cells extend beyond the grid.
 *
 * <pre>
 *            x &lt; -128      -128..128              &gt;= 128
 * z &lt; -128   Cold Taiga    Ice Plains             Extreme Hills
 * -128..128  Forest        Plains (spawn)         Taiga
 * z &gt;= 128   Swamp         Savanna                Desert
 * </pre>
 *
 * A river runs north-south at |x| &lt; 8 through the upper two rows, frozen in the snow row. Each border pairs
 * different weather: rain/snow, rain/dry, tinted rain/dry, and snow by altitude on the extreme hills.
 */
public class WeatherTestBiomes extends WorldChunkManager {

    private static final int CELL_EDGE = 128;
    private static final int RIVER_HALF_WIDTH = 8;

    private static final BiomeGenBase[][] CELLS = {
        { BiomeGenBase.coldTaiga, BiomeGenBase.icePlains, BiomeGenBase.extremeHills },
        { BiomeGenBase.forest, BiomeGenBase.plains, BiomeGenBase.taiga },
        { BiomeGenBase.swampland, BiomeGenBase.savanna, BiomeGenBase.desert } };

    public static BiomeGenBase biomeAt(int x, int z) {
        int row = cell(z);
        if (row < 2 && x >= -RIVER_HALF_WIDTH && x < RIVER_HALF_WIDTH) {
            return row == 0 ? BiomeGenBase.frozenRiver : BiomeGenBase.river;
        }
        return CELLS[row][cell(x)];
    }

    private static int cell(int coordinate) {
        return coordinate < -CELL_EDGE ? 0 : coordinate < CELL_EDGE ? 1 : 2;
    }

    /** The biome of a generation cell (4 x 4 blocks), sampled at its centre. */
    private static BiomeGenBase quarterBiomeAt(int x, int z) {
        return biomeAt((x << 2) + 2, (z << 2) + 2);
    }

    @Override
    public float[] getRainfall(float[] rainfall, int x, int z, int width, int depth) {
        if (rainfall == null || rainfall.length < width * depth) {
            rainfall = new float[width * depth];
        }
        for (int i = 0; i < width * depth; ++i) {
            float value = biomeAt(x + i % width, z + i / width).getIntRainfall() / 65536.0F;
            rainfall[i] = Math.min(value, 1.0F);
        }
        return rainfall;
    }

    @Override
    public BiomeGenBase[] getBiomesForGeneration(BiomeGenBase[] biomes, int x, int z, int width, int depth) {
        if (biomes == null || biomes.length < width * depth) {
            biomes = new BiomeGenBase[width * depth];
        }
        for (int i = 0; i < width * depth; ++i) {
            biomes[i] = quarterBiomeAt(x + i % width, z + i / width);
        }
        return biomes;
    }

    @Override
    public BiomeGenBase[] getBiomeGenAt(BiomeGenBase[] biomes, int x, int z, int width, int depth, boolean cache) {
        if (biomes == null || biomes.length < width * depth) {
            biomes = new BiomeGenBase[width * depth];
        }
        for (int i = 0; i < width * depth; ++i) {
            biomes[i] = biomeAt(x + i % width, z + i / width);
        }
        return biomes;
    }

    @Override
    public boolean areBiomesViable(int x, int z, int radius, List<BiomeGenBase> allowed) {
        int minX = (x - radius) >> 2;
        int minZ = (z - radius) >> 2;
        int maxX = (x + radius) >> 2;
        int maxZ = (z + radius) >> 2;
        for (int cellZ = minZ; cellZ <= maxZ; ++cellZ) {
            for (int cellX = minX; cellX <= maxX; ++cellX) {
                if (!allowed.contains(quarterBiomeAt(cellX, cellZ))) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Unlike vanilla's random pick, returns the allowed generation cell nearest to the centre, so the world spawn
     * lands next to the river in the plains instead of anywhere in the forest or taiga.
     */
    @Override
    public ChunkPosition findBiomePosition(int x, int z, int radius, List<BiomeGenBase> allowed, Random random) {
        int minX = (x - radius) >> 2;
        int minZ = (z - radius) >> 2;
        int maxX = (x + radius) >> 2;
        int maxZ = (z + radius) >> 2;
        ChunkPosition nearest = null;
        long nearestDistance = Long.MAX_VALUE;
        for (int cellZ = minZ; cellZ <= maxZ; ++cellZ) {
            for (int cellX = minX; cellX <= maxX; ++cellX) {
                if (!allowed.contains(quarterBiomeAt(cellX, cellZ))) {
                    continue;
                }
                long dx = (cellX << 2) - x;
                long dz = (cellZ << 2) - z;
                long distance = dx * dx + dz * dz;
                if (distance < nearestDistance) {
                    nearest = new ChunkPosition(cellX << 2, 0, cellZ << 2);
                    nearestDistance = distance;
                }
            }
        }
        return nearest;
    }
}
