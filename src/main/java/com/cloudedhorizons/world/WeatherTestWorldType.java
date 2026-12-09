package com.cloudedhorizons.world;

import net.minecraft.world.World;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.WorldChunkManager;

/**
 * Test world for the weather: vanilla terrain and decoration on the fixed biome layout of {@link WeatherTestBiomes}.
 * Selected as "CH Weather Test" in the world type button when creating a world.
 */
public class WeatherTestWorldType extends WorldType {

    public WeatherTestWorldType() {
        super("chweather");
    }

    @Override
    public WorldChunkManager getChunkManager(World world) {
        return new WeatherTestBiomes();
    }
}
