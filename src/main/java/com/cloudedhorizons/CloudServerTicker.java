package com.cloudedhorizons;

import java.util.HashMap;
import java.util.Map;

import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.world.World;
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
 * only fills in the ticks between two messages. Also ages each dimension's regions ({@link CloudRegions#advance}) and
 * sends its {@link CloudState} (its regions, the world's seed, the types and this side's settings) to the players in
 * it: when they join or enter the dimension, when it changes, and with every morph time message, so the clients'
 * region ages stay in step (they age the regions on their own in between; an age alone is no change).
 * Also runs in singleplayer (the integrated server), which stops ticking while the game is paused.
 */
public final class CloudServerTicker {

    /** Ticks between two messages to all players; the clients advance the time on their own in between. */
    private static final int SYNC_INTERVAL = 100;

    private int ticksSinceSync;
    /** The speeds of the last message, so a change is sent right away. */
    private double sentMorphSpeed = Double.NaN;
    private double sentRegionSpeed = Double.NaN;
    /** Per dimension, the cloud state of the last message to its players, so a change is sent right away. */
    private final Map<Integer, CloudState> sentStates = new HashMap<>();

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
        boolean sync = ticksSinceSync >= SYNC_INTERVAL || speedChanged;
        if (sync) {
            ticksSinceSync = 0;
            sentMorphSpeed = Config.morphSpeed;
            sentRegionSpeed = Config.regionSpeed;
            CloudNetwork.CHANNEL.sendToAll(new CloudTimeMessage(time, Config.morphSpeed, Config.regionSpeed));
        }
        // Built anew every tick: the regions change by command, and the config at any time (in singleplayer and on a
        // LAN, the config screen edits the same Config).
        for (WorldServer world : DimensionManager.getWorlds()) {
            int dimension = world.provider.dimensionId;
            CloudRegions.get(world).advance(Config.regionSpeed);
            CloudState state = stateOf(world);
            if (sync || !state.equals(sentStates.get(dimension))) {
                sentStates.put(dimension, state);
                CloudNetwork.CHANNEL.sendToDimension(new CloudStateMessage(state), dimension);
            }
        }
    }

    /** The cloud state of the world's dimension: its regions and the save's seed. */
    private static CloudState stateOf(World world) {
        return CloudState.of(CloudRegions.get(world).list(), CloudTime.get(world).seed);
    }

    @SubscribeEvent
    public void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        WorldServer overworld = DimensionManager.getWorld(0);
        if (event.player instanceof EntityPlayerMP && overworld != null) {
            CloudTime time = CloudTime.get(overworld);
            CloudNetwork.CHANNEL.sendTo(
                    new CloudTimeMessage(time, Config.morphSpeed, Config.regionSpeed),
                    (EntityPlayerMP) event.player);
            CloudNetwork.CHANNEL
                    .sendTo(new CloudStateMessage(stateOf(event.player.worldObj)), (EntityPlayerMP) event.player);
        }
    }

    @SubscribeEvent
    public void onPlayerChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        WorldServer world = DimensionManager.getWorld(event.toDim);
        if (event.player instanceof EntityPlayerMP && world != null) {
            CloudNetwork.CHANNEL.sendTo(new CloudStateMessage(stateOf(world)), (EntityPlayerMP) event.player);
        }
    }
}
