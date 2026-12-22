package com.cloudedhorizons.network;

import com.cloudedhorizons.CloudState;
import com.cloudedhorizons.CloudedHorizons;

import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import io.netty.buffer.ByteBuf;

/** Server to client: what shapes the clouds ({@link CloudState}), at login and whenever it changes. */
public final class CloudStateMessage implements IMessage {

    private CloudState state;

    /** For the channel, which creates the message before reading it. */
    public CloudStateMessage() {}

    public CloudStateMessage(CloudState state) {
        this.state = state;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        state = CloudState.read(buf);
    }

    @Override
    public void toBytes(ByteBuf buf) {
        state.write(buf);
    }

    /** Runs on the client thread, like {@link CloudTimeMessage.Handler}; goes through the proxy. */
    public static final class Handler implements IMessageHandler<CloudStateMessage, IMessage> {

        @Override
        public IMessage onMessage(CloudStateMessage message, MessageContext context) {
            CloudedHorizons.proxy.receiveCloudState(message.state);
            return null;
        }
    }
}
