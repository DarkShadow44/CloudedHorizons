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

    /** Noise time units per tick at morph speed 1: 0.05 per second, so the speed reads as 1 by default. */
    public static final double UNITS_PER_TICK = 0.05D / 20.0D;

    private static final String NAME = CloudedHorizons.MOD_ID + "_time";

    /** Position on the noise's time axis. */
    public double morphTime;
    /**
     * The seed of the clouds' noise (see {@link CloudState#seed}): from the world's seed when the save first gets one,
     * changed by {@code /clouds seed}.
     */
    public int seed;
    /** Whether {@link #seed} has been set; saves from before it have none. */
    private boolean seeded;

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
        if (!time.seeded) {
            long worldSeed = world.getSeed();
            time.seed = (int) (worldSeed ^ (worldSeed >>> 32));
            time.seeded = true;
            time.markDirty();
        }
        return time;
    }

    @Override
    public void readFromNBT(NBTTagCompound nbt) {
        morphTime = nbt.getDouble("morphTime");
        if (nbt.hasKey("seed")) {
            seed = nbt.getInteger("seed");
            seeded = true;
        }
    }

    @Override
    public void writeToNBT(NBTTagCompound nbt) {
        nbt.setDouble("morphTime", morphTime);
        nbt.setInteger("seed", seed);
    }
}
