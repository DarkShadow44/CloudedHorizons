package com.cloudedhorizons;

import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.common.MinecraftForge;

import com.cloudedhorizons.client.CloudsCommand;
import com.cloudedhorizons.client.KeyBindings;
import com.cloudedhorizons.client.TorchFogRenderer;

import cpw.mods.fml.common.event.FMLInitializationEvent;

public class ClientProxy extends CommonProxy {

    @Override
    public void init(FMLInitializationEvent event) {
        super.init(event);
        ClientCommandHandler.instance.registerCommand(new CloudsCommand());
        KeyBindings.register();
        // Temporary effect.
        MinecraftForge.EVENT_BUS.register(new TorchFogRenderer());
    }
}
