package com.cloudedhorizons;

import net.minecraftforge.client.ClientCommandHandler;

import com.cloudedhorizons.client.CloudRenderer;
import com.cloudedhorizons.client.CloudTicker;
import com.cloudedhorizons.client.CloudsCommand;
import com.cloudedhorizons.client.KeyBindings;

import cpw.mods.fml.common.event.FMLInitializationEvent;

public class ClientProxy extends CommonProxy {

    @Override
    public void init(FMLInitializationEvent event) {
        super.init(event);
        ClientCommandHandler.instance.registerCommand(new CloudsCommand());
        KeyBindings.register();
        CloudTicker.register();
    }

    @Override
    public void receiveTime(double morphTime, double morphSpeed, double regionSpeed) {
        CloudRenderer.receiveTime(morphTime, morphSpeed, regionSpeed);
    }

    @Override
    public void receiveCloudState(CloudState state) {
        CloudRenderer.receiveCloudState(state);
    }
}
