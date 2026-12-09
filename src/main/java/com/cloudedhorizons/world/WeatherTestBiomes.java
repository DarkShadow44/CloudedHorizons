package com.cloudedhorizons.world;

import java.util.List;
import java.util.Random;

import net.minecraft.world.ChunkPosition;
import net.minecraft.world.biome.BiomeGenBase;
import net.minecraft.world.biome.WorldChunkManager;

/**
 * Fixed biome layout of {@link WeatherTestWorldType}: a 4 x 2 grid of 256-block cells whose borders run through X/Z 0,
 * so four biomes meet at the origin, one per weather type. The grid spans x -512..512 and z -256..256 (about the rain
 * cloud's 1000 x 1000 footprint); the outer cells extend beyond it.
 *
 * <pre>
 *           x &lt; -256     -256..0       0..256        &gt;= 256
 * z &lt; 0     Cold Taiga   Ice Plains    Desert        Extreme Hills
 * z &gt;= 0    Forest       Plains        Savanna       Swamp
 * </pre>
 *
 * At the origin snow (Ice Plains), sand (Desert), rain (Plains) and none (Savanna) meet. A river runs north-south
 * through the middle of the Plains/Ice Plains column at x -136..-120, frozen in the snow row. Other borders: rain/snow
 * in forest, sand/snow-by-altitude on the extreme hills (snow above about y94), tinted rain/dry at the swamp.
 */
public class WeatherTestBiomes extends WorldChunkManager {

    private static final int CELL_SIZE = 256;
    private static final int RIVER_X = -128;
    private static final int RIVER_HALF_WIDTH = 8;

    private static final BiomeGenBase[][] CELLS = {
        { BiomeGenBase.coldTaiga, BiomeGenBase.icePlains, BiomeGenBase.desert, BiomeGenBase.extremeHills },
        { BiomeGenBase.forest, BiomeGenBase.plains, BiomeGenBase.savanna, BiomeGenBase.swampland } };

    public static BiomeGenBase biomeAt(int x, int z) {
        int row = z < 0 ? 0 : 1;
        if (x >= RIVER_X - RIVER_HALF_WIDTH && x < RIVER_X + RIVER_HALF_WIDTH) {
            return row == 0 ? BiomeGenBase.frozenRiver : BiomeGenBase.river;
        }
        int column = Math.max(0, Math.min(3, Math.floorDiv(x, CELL_SIZE) + 2));
        return CELLS[row][column];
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
     * lands in the plains next to the origin instead of anywhere in the forest.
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
