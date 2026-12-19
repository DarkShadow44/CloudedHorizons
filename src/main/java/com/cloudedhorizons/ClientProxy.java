package com.cloudedhorizons;

import com.cloudedhorizons.client.KeyBindings;

import cpw.mods.fml.common.event.FMLInitializationEvent;

public class ClientProxy extends CommonProxy {

    @Override
    public void init(FMLInitializationEvent event) {
        super.init(event);
        KeyBindings.register();
    }
}
