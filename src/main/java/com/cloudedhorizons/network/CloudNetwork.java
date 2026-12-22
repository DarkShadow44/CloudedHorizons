package com.cloudedhorizons.network;

import com.cloudedhorizons.CloudedHorizons;

import cpw.mods.fml.common.network.NetworkRegistry;
import cpw.mods.fml.common.network.simpleimpl.SimpleNetworkWrapper;
import cpw.mods.fml.relauncher.Side;

/** The mod's network channel; all cloud state flows from the server to the clients. */
public final class CloudNetwork {

    public static final SimpleNetworkWrapper CHANNEL = NetworkRegistry.INSTANCE
            .newSimpleChannel(CloudedHorizons.MOD_ID);

    private CloudNetwork() {}

    /** Registers the messages; on both sides, in the same order, so their ids match. */
    public static void register() {
        CHANNEL.registerMessage(MorphTimeMessage.Handler.class, MorphTimeMessage.class, 0, Side.CLIENT);
        CHANNEL.registerMessage(CloudStateMessage.Handler.class, CloudStateMessage.class, 1, Side.CLIENT);
    }
}
