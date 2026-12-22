package com.cloudedhorizons;

import com.cloudedhorizons.network.CloudNetwork;

import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPostInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import cpw.mods.fml.common.event.FMLServerStartingEvent;

public class CommonProxy {

    public void preInit(FMLPreInitializationEvent event) {
        Config.synchronize(event.getSuggestedConfigurationFile());
        CloudedHorizons.LOG.info("Initializing {} {}", CloudedHorizons.MOD_NAME, Tags.VERSION);
    }

    public void init(FMLInitializationEvent event) {
        CloudNetwork.register();
        CloudServerTicker.register();
    }

    public void postInit(FMLPostInitializationEvent event) {}

    public void serverStarting(FMLServerStartingEvent event) {
        event.registerServerCommand(new CloudsServerCommand());
    }

    /** The server's morph time and speeds arrived; only the client uses it. */
    public void receiveTime(double morphTime, double morphSpeed, double regionSpeed) {}

    /** The server's cloud state arrived; only the client uses it. */
    public void receiveCloudState(CloudState state) {}
}
