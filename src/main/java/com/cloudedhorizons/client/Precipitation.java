package com.cloudedhorizons.client;

import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;

/**
 * What falls in a column under the rain cloud. Follows vanilla's {@code EntityRenderer.renderRainSnow} for rain and
 * snow, except that the temperature is taken at the column's precipitation height only (vanilla also uses the
 * camera's height), so each column has one type. Sand comes from a hardcoded biome list.
 */
public enum Precipitation {

    NONE,
    RAIN,
    SNOW,
    SAND;

    /** Biome IDs with sand: Desert, DesertHills and the mutated Desert M. */
    private static final int[] SAND_BIOMES = { BiomeGenBase.desert.biomeID, BiomeGenBase.desertHills.biomeID,
        BiomeGenBase.desert.biomeID + 128 };

    /** Vanilla's rain/snow threshold for the temperature at the precipitation height. */
    private static final float SNOW_TEMPERATURE = 0.15F;

    public static Precipitation at(World world, int x, int z) {
        BiomeGenBase biome = world.getBiomeGenForCoords(x, z);
        for (int id : SAND_BIOMES) {
            if (biome.biomeID == id) {
                return SAND;
            }
        }
        if (!biome.canSpawnLightningBolt() && !biome.getEnableSnow()) {
            return NONE;
        }
        int top = world.getPrecipitationHeight(x, z);
        float temperature = world.getWorldChunkManager()
            .getTemperatureAtHeight(biome.getFloatTemperature(x, top, z), top);
        return temperature >= SNOW_TEMPERATURE ? RAIN : SNOW;
    }
}
