package com.cloudedhorizons;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;

import com.cloudedhorizons.network.CloudNetwork;
import com.cloudedhorizons.network.CloudStateMessage;
import com.cloudedhorizons.network.CloudTimeMessage;

import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.PlayerEvent;
import cpw.mods.fml.common.gameevent.TickEvent;

/**
 * The server side of the clouds: advances the morph time ({@link CloudTime}) every server tick by
 * {@link Config#morphSpeed} and sends it with the speeds ({@link Config#regionSpeed} too) to the clients, when they
 * join, every {@link #SYNC_INTERVAL} ticks and when a speed changes. The clouds are server authoritative; a client
 * only fills in the ticks between two messages. Also
 * sends what shapes the clouds ({@link CloudState}, from this side's config) when they join and when it changes.
 * Also runs in singleplayer (the integrated server), which stops ticking while the game is paused.
 */
public final class CloudServerTicker {

    /** Ticks between two messages to all players; the clients advance the time on their own in between. */
    private static final int SYNC_INTERVAL = 100;

    private int ticksSinceSync;
    /** The speeds of the last message, so a change is sent right away. */
    private double sentMorphSpeed = Double.NaN;
    private double sentRegionSpeed = Double.NaN;
    /** The cloud state of the last message to all players, so a change is sent right away; null before the first. */
    private CloudState sentState;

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
        time.morphTime += Config.morphSpeed * CloudTime.UNITS_PER_TICK;
        time.markDirty();
        ticksSinceSync++;
        boolean speedChanged = Config.morphSpeed != sentMorphSpeed || Config.regionSpeed != sentRegionSpeed;
        if (ticksSinceSync >= SYNC_INTERVAL || speedChanged) {
            ticksSinceSync = 0;
            sentMorphSpeed = Config.morphSpeed;
            sentRegionSpeed = Config.regionSpeed;
            CloudNetwork.CHANNEL.sendToAll(new CloudTimeMessage(time, Config.morphSpeed, Config.regionSpeed));
        }
        // Built anew every tick: the config can change at any time (in singleplayer and on a LAN, the config screen
        // edits the same Config).
        CloudState state = CloudState.fromConfig();
        if (!state.equals(sentState)) {
            sentState = state;
            CloudNetwork.CHANNEL.sendToAll(new CloudStateMessage(state));
        }
    }

    @SubscribeEvent
    public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        WorldServer overworld = DimensionManager.getWorld(0);
        if (event.player instanceof EntityPlayerMP && overworld != null) {
            CloudTime time = CloudTime.get(overworld);
            CloudNetwork.CHANNEL.sendTo(
                    new CloudTimeMessage(time, Config.morphSpeed, Config.regionSpeed),
                    (EntityPlayerMP) event.player);
            CloudNetwork.CHANNEL.sendTo(new CloudStateMessage(CloudState.fromConfig()), (EntityPlayerMP) event.player);
        }
    }
}
