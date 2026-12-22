package com.cloudedhorizons;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.world.World;
import net.minecraft.world.WorldSavedData;

import net.minecraftforge.common.util.Constants;

/**
 * The cloud regions of one dimension, owned by the server and saved with that dimension
 * ({@code data/cloudedhorizons_regions.dat} in its folder), in priority order: a region added later lies on top.
 * Changed by the server's {@code /clouds} ({@link CloudsServerCommand}); the server sends them to the players in the
 * dimension as part of its {@link CloudState}. The list is replaced on every change, never changed in place, so a
 * state built from it stays as it was.
 */
public final class CloudRegions extends WorldSavedData {

    /** At most 255 regions per dimension: the region map stores a region's index in 8 bits (see resolve.comp). */
    public static final int MAX_REGIONS = 255;

    private static final String NAME = CloudedHorizons.MOD_ID + "_regions";

    private List<CloudRegion> regions = Collections.emptyList();

    /** Called by the world's storage when it loads the data; {@link #get} creates it otherwise. */
    public CloudRegions(String name) {
        super(name);
    }

    /** The regions of the world's dimension. */
    public static CloudRegions get(World world) {
        CloudRegions regions = (CloudRegions) world.perWorldStorage.loadData(CloudRegions.class, NAME);
        if (regions == null) {
            regions = new CloudRegions(NAME);
            world.perWorldStorage.setData(NAME, regions);
        }
        return regions;
    }

    /** The regions in priority order; cannot be changed. */
    public List<CloudRegion> list() {
        return regions;
    }

    /** Adds a region on top of the others. */
    public void add(CloudRegion region) {
        List<CloudRegion> changed = new ArrayList<>(regions);
        changed.add(region);
        set(changed);
    }

    /** Removes the regions that contain the point (x, z) in voxels; returns how many. */
    public int removeAt(double x, double z) {
        List<CloudRegion> changed = new ArrayList<>(regions.size());
        for (CloudRegion region : regions) {
            if (!region.contains(x, z)) {
                changed.add(region);
            }
        }
        int removed = regions.size() - changed.size();
        if (removed > 0) {
            set(changed);
        }
        return removed;
    }

    /** Ages every region by the given region ticks and drops those whose lifetime is over. */
    public void advance(double ticks) {
        if (regions.isEmpty() || ticks == 0.0D) {
            return;
        }
        List<CloudRegion> changed = new ArrayList<>(regions.size());
        for (CloudRegion region : regions) {
            CloudRegion aged = region.aged(ticks);
            if (!aged.expiredAt(aged.age)) {
                changed.add(aged);
            }
        }
        set(changed);
    }

    /** Removes all regions; returns how many there were. */
    public int clear() {
        int removed = regions.size();
        if (removed > 0) {
            set(new ArrayList<>());
        }
        return removed;
    }

    private void set(List<CloudRegion> changed) {
        regions = Collections.unmodifiableList(changed);
        markDirty();
    }

    @Override
    public void readFromNBT(NBTTagCompound nbt) {
        NBTTagList list = nbt.getTagList("regions", Constants.NBT.TAG_COMPOUND);
        List<CloudRegion> loaded = new ArrayList<>(list.tagCount());
        for (int i = 0; i < list.tagCount(); i++) {
            NBTTagCompound tag = list.getCompoundTagAt(i);
            loaded.add(
                    new CloudRegion(
                            tag.getString("type"),
                            tag.getInteger("minX"),
                            tag.getInteger("minZ"),
                            tag.getInteger("sizeX"),
                            tag.getInteger("sizeZ"),
                            tag.getDouble("age"),
                            tag.getDouble("direction"),
                            tag.getDouble("speed"),
                            tag.getDouble("lifetime"),
                            tag.getDouble("growTime")));
        }
        regions = Collections.unmodifiableList(loaded);
    }

    @Override
    public void writeToNBT(NBTTagCompound nbt) {
        NBTTagList list = new NBTTagList();
        for (CloudRegion region : regions) {
            NBTTagCompound tag = new NBTTagCompound();
            tag.setString("type", region.typeId);
            tag.setInteger("minX", region.minX);
            tag.setInteger("minZ", region.minZ);
            tag.setInteger("sizeX", region.sizeX);
            tag.setInteger("sizeZ", region.sizeZ);
            tag.setDouble("age", region.age);
            tag.setDouble("direction", region.direction);
            tag.setDouble("speed", region.speed);
            tag.setDouble("lifetime", region.lifetime);
            tag.setDouble("growTime", region.growTime);
            list.appendTag(tag);
        }
        nbt.setTag("regions", list);
    }
}
