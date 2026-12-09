package com.cloudedhorizons;

import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.common.MinecraftForge;

import com.cloudedhorizons.client.CloudsCommand;
import com.cloudedhorizons.client.KeyBindings;
import com.cloudedhorizons.client.RainRenderer;
import com.cloudedhorizons.client.SandDrift;

import cpw.mods.fml.common.event.FMLInitializationEvent;

public class ClientProxy extends CommonProxy {

    @Override
    public void init(FMLInitializationEvent event) {
        super.init(event);
        ClientCommandHandler.instance.registerCommand(new CloudsCommand());
        KeyBindings.register();
        MinecraftForge.EVENT_BUS.register(RainRenderer.INSTANCE);
        MinecraftForge.EVENT_BUS.register(SandDrift.INSTANCE);
    }
}
