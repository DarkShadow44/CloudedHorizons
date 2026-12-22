package com.cloudedhorizons;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;

import com.cloudedhorizons.network.CloudNetwork;
import com.cloudedhorizons.network.MorphTimeMessage;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * The server side of the clouds: advances the morph time ({@link CloudTime}) every server tick by
 * {@link Config#morphSpeed} and sends it to the clients, when they join, every {@link #SYNC_INTERVAL} ticks and when
 * the speed changes. The clouds are server authoritative; a client only fills in the ticks between two messages.
 * Also runs in singleplayer (the integrated server), which stops ticking while the game is paused.
 */
public final class CloudServerTicker {

    /** Ticks between two messages to all players; the clients advance the time on their own in between. */
    private static final int SYNC_INTERVAL = 100;

    private int ticksSinceSync;
    /** The speed of the last message, so a change is sent right away. */
    private double sentSpeed = Double.NaN;

    private CloudServerTicker() {}

    public static void register() {
        FMLCommonHandler.instance().bus().register(new CloudServerTicker());
    }

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        WorldServer overworld = DimensionManager.getWorld(0);
        if (event.phase != TickEvent.Phase.END || overworld == null) {
            return;
        }
        CloudTime time = CloudTime.get(overworld);
        if (Config.morphSpeed != 0.0D) {
            time.morphTime += Config.morphSpeed * CloudTime.UNITS_PER_TICK;
            time.markDirty();
        }
        ticksSinceSync++;
        if (ticksSinceSync >= SYNC_INTERVAL || Config.morphSpeed != sentSpeed) {
            ticksSinceSync = 0;
            sentSpeed = Config.morphSpeed;
            CloudNetwork.CHANNEL.sendToAll(new MorphTimeMessage(time.morphTime, Config.morphSpeed));
        }
    }

    @SubscribeEvent
    public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        WorldServer overworld = DimensionManager.getWorld(0);
        if (event.player instanceof EntityPlayerMP && overworld != null) {
            CloudTime time = CloudTime.get(overworld);
            CloudNetwork.CHANNEL
                    .sendTo(new MorphTimeMessage(time.morphTime, Config.morphSpeed), (EntityPlayerMP) event.player);
        }
    }
}
