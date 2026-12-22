package com.cloudedhorizons.network;

import com.cloudedhorizons.CloudTime;
import com.cloudedhorizons.CloudedHorizons;

import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import io.netty.buffer.ByteBuf;

/** Server to client: the server's morph time, and the morph and region speeds (see {@link CloudTime}). */
public final class CloudTimeMessage implements IMessage {

    private double morphTime;
    private double morphSpeed;
    private double regionSpeed;

    /** For the channel, which creates the message before reading it. */
    public CloudTimeMessage() {}

    public CloudTimeMessage(CloudTime time, double morphSpeed, double regionSpeed) {
        this.morphTime = time.morphTime;
        this.morphSpeed = morphSpeed;
        this.regionSpeed = regionSpeed;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        morphTime = buf.readDouble();
        morphSpeed = buf.readDouble();
        regionSpeed = buf.readDouble();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeDouble(morphTime);
        buf.writeDouble(morphSpeed);
        buf.writeDouble(regionSpeed);
    }

    /**
     * Runs on the client thread (1.7.10 queues FML packets and handles them from the main loop). Goes through the
     * proxy, which keeps client classes out of the dedicated server.
     */
    public static final class Handler implements IMessageHandler<CloudTimeMessage, IMessage> {

        @Override
        public IMessage onMessage(CloudTimeMessage message, MessageContext context) {
            CloudedHorizons.proxy.receiveTime(
                    message.morphTime,
                    message.morphSpeed,
                    message.regionSpeed);
            return null;
        }
    }
}
