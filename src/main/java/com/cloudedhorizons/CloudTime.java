package com.cloudedhorizons;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;
import net.minecraft.world.WorldSavedData;

/**
 * The morph time of the clouds, owned by the server and saved with the world ({@code data/cloudedhorizons_time.dat}),
 * so every player sees the same clouds and they continue where they were. Independent of the world time: commands,
 * the daylight cycle and sleeping do not touch it. Advanced by {@link CloudServerTicker} and sent to the clients.
 */
public final class CloudTime extends WorldSavedData {

    /** Noise time units per tick at morph speed 1: 0.005 per second, so the speed reads as 1 by default. */
    public static final double UNITS_PER_TICK = 0.005D / 20.0D;

    private static final String NAME = CloudedHorizons.MOD_ID + "_time";

    /** Position on the noise's time axis. */
    public double morphTime;

    /** Called by the world's storage when it loads the data; {@link #get} creates it otherwise. */
    public CloudTime(String name) {
        super(name);
    }

    /** The morph time of the world's save; the storage is shared by all dimensions, so pass any of its worlds. */
    public static CloudTime get(World world) {
        CloudTime time = (CloudTime) world.loadItemData(CloudTime.class, NAME);
        if (time == null) {
            time = new CloudTime(NAME);
            world.setItemData(NAME, time);
        }
        return time;
    }

    @Override
    public void readFromNBT(NBTTagCompound nbt) {
        morphTime = nbt.getDouble("morphTime");
    }

    @Override
    public void writeToNBT(NBTTagCompound nbt) {
        nbt.setDouble("morphTime", morphTime);
    }
}
