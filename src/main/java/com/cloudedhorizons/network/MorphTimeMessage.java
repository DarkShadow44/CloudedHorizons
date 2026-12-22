package com.cloudedhorizons.network;

import com.cloudedhorizons.CloudedHorizons;

import cpw.mods.fml.common.network.simpleimpl.IMessage;
import cpw.mods.fml.common.network.simpleimpl.IMessageHandler;
import cpw.mods.fml.common.network.simpleimpl.MessageContext;
import io.netty.buffer.ByteBuf;

/** Server to client: the server's morph time and morph speed (see {@link com.cloudedhorizons.CloudTime}). */
public final class MorphTimeMessage implements IMessage {

    private double morphTime;
    private double speed;

    /** For the channel, which creates the message before reading it. */
    public MorphTimeMessage() {}

    public MorphTimeMessage(double morphTime, double speed) {
        this.morphTime = morphTime;
        this.speed = speed;
    }

    @Override
    public void fromBytes(ByteBuf buf) {
        morphTime = buf.readDouble();
        speed = buf.readDouble();
    }

    @Override
    public void toBytes(ByteBuf buf) {
        buf.writeDouble(morphTime);
        buf.writeDouble(speed);
    }

    /**
     * Runs on the client thread (1.7.10 queues FML packets and handles them from the main loop). Goes through the
     * proxy, which keeps client classes out of the dedicated server.
     */
    public static final class Handler implements IMessageHandler<MorphTimeMessage, IMessage> {

        @Override
        public IMessage onMessage(MorphTimeMessage message, MessageContext context) {
            CloudedHorizons.proxy.receiveMorphTime(message.morphTime, message.speed);
            return null;
        }
    }
}
