package com.cloudedhorizons;

import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;

import com.cloudedhorizons.world.WeatherTestWorldType;

public class CommonProxy {

    public static WeatherTestWorldType weatherTestWorldType;

    public void preInit(FMLPreInitializationEvent event) {
        Config.synchronize(event.getSuggestedConfigurationFile());
        weatherTestWorldType = new WeatherTestWorldType();
        CloudedHorizons.LOG.info("Initializing {} {}", CloudedHorizons.MOD_NAME, Tags.VERSION);
    }

    public void init(FMLInitializationEvent event) {}

    public void postInit(FMLPostInitializationEvent event) {}

    public void serverStarting(FMLServerStartingEvent event) {}
}
