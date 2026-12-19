package com.cloudedhorizons.client;

import net.minecraft.client.Minecraft;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/** Drives the per-tick cloud updates (morphing) from the client tick. */
public final class CloudTicker {

    private CloudTicker() {}

    public static void register() {
        FMLCommonHandler.instance().bus().register(new CloudTicker());
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        Minecraft mc = Minecraft.getMinecraft();
        // The client tick also runs while the game is paused; the clouds stop then, like the world.
        if (event.phase == TickEvent.Phase.END && mc.theWorld != null && !mc.isGamePaused()) {
            CloudRenderer.tick();
        }
    }
}
