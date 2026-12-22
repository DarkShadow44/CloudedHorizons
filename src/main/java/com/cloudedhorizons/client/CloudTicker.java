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
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        if (mc.theWorld == null) {
            // Left the world: the next server sends its own morph time, or has none.
            CloudRenderer.disconnected();
        } else if (!mc.isGamePaused()) {
            // The client tick also runs while the game is paused; the clouds stop then, like the world.
            CloudRenderer.tick();
        }
    }
}
