package com.cloudedhorizons;

import java.util.List;

import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.Entity;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.ChunkCoordinates;

/**
 * The server's {@code /clouds}, for operators: spawns and removes the cloud regions of the sender's dimension
 * ({@link CloudRegions}), and sets the morph speed and the world's seed. Positions and sizes are in world coordinates.
 * The client's {@code /clouds} passes everything but its own dev helpers on to this one.
 */
public final class CloudsServerCommand extends CommandBase {

    private static final String USAGE = "/clouds <spawn [type] [x z] [sizeX sizeZ] | info | remove [all] | morph [speed] | seed [seed]>";

    /** Default region size in world coordinates. */
    private static final int DEFAULT_SIZE = 1000;
    /** Largest region size in world coordinates. */
    private static final int MAX_SIZE = 65536;

    @Override
    public String getCommandName() {
        return "clouds";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return USAGE;
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 2;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        if (args.length == 0) {
            throw new WrongUsageException(USAGE);
        }
        // The parse methods throw a NumberInvalidException, which Minecraft reports in chat.
        if ("spawn".equalsIgnoreCase(args[0]) && args.length <= 6) {
            spawn(sender, args);
        } else if ("info".equalsIgnoreCase(args[0]) && args.length == 1) {
            info(sender);
        } else if ("remove".equalsIgnoreCase(args[0]) && args.length == 1) {
            double[] position = position(sender);
            int removed = CloudRegions.get(sender.getEntityWorld()).removeAt(position[0], position[1]);
            reply(sender, "Removed " + removed + " cloud region(s) above you");
        } else if ("remove".equalsIgnoreCase(args[0]) && args.length == 2 && "all".equalsIgnoreCase(args[1])) {
            int removed = CloudRegions.get(sender.getEntityWorld()).clear();
            reply(sender, "Removed all " + removed + " cloud region(s) of this dimension");
        } else if ("morph".equalsIgnoreCase(args[0]) && args.length <= 2) {
            // Morph speed of the clouds; 0 keeps them still. Saved in the server's config; the clients get it with the
            // morph time.
            if (args.length == 2) {
                Config.morphSpeed = parseDouble(sender, args[1]);
                Config.save();
                reply(sender, "Morph speed set to " + Config.morphSpeed);
            } else {
                reply(sender, "Morph speed: " + Config.morphSpeed);
            }
        } else if ("seed".equalsIgnoreCase(args[0]) && args.length <= 2) {
            // Seed of the clouds, saved with the world; the clients get it with the cloud state.
            CloudTime time = CloudTime.get(sender.getEntityWorld());
            if (args.length == 2) {
                time.seed = parseInt(sender, args[1]);
                time.markDirty();
                reply(sender, "Seed set to " + time.seed);
            } else {
                reply(sender, "Seed: " + time.seed);
            }
        } else {
            throw new WrongUsageException(USAGE);
        }
    }

    /**
     * {@code spawn [type] [x z] [sizeX sizeZ]}: a region on top of the others, centred on x and z (default: the
     * sender's position; {@code ~} for relative coordinates), of the given size (default {@link #DEFAULT_SIZE}), of the
     * type (default: the server's {@link Config#cloudTypeId}).
     */
    private static void spawn(ICommandSender sender, String[] args) {
        if (args.length == 3 || args.length == 5) {
            throw new WrongUsageException(USAGE);
        }
        String typeId = args.length > 1 ? args[1] : Config.cloudTypeId;
        if (CloudTypes.get(typeId) == null) {
            throw new CommandException("There is no cloud type " + typeId);
        }
        double[] position = senderPosition(sender);
        double x = args.length > 2 ? func_110666_a(sender, position[0], args[2]) : position[0];
        double z = args.length > 3 ? func_110666_a(sender, position[1], args[3]) : position[1];
        int sizeX = args.length > 4 ? parseIntBounded(sender, args[4], CloudRegion.VOXEL_SIZE, MAX_SIZE) : DEFAULT_SIZE;
        int sizeZ = args.length > 5 ? parseIntBounded(sender, args[5], CloudRegion.VOXEL_SIZE, MAX_SIZE) : DEFAULT_SIZE;
        CloudRegions regions = CloudRegions.get(sender.getEntityWorld());
        if (regions.list().size() >= CloudRegions.MAX_REGIONS) {
            throw new CommandException("This dimension has the most cloud regions: " + CloudRegions.MAX_REGIONS);
        }
        regions.add(CloudRegion.around(typeId, x, z, sizeX, sizeZ));
        reply(sender, "Spawned " + typeId + " clouds at " + Math.round(x) + ", " + Math.round(z) + ", " + sizeX
                + " x " + sizeZ);
    }

    /** Lists the regions above the sender, the topmost last. */
    private static void info(ICommandSender sender) {
        double[] position = position(sender);
        List<CloudRegion> regions = CloudRegions.get(sender.getEntityWorld()).list();
        int count = 0;
        for (int i = 0; i < regions.size(); i++) {
            CloudRegion region = regions.get(i);
            if (!region.contains(position[0], position[1])) {
                continue;
            }
            int size = CloudRegion.VOXEL_SIZE;
            long centreX = Math.round((region.minX + region.sizeX / 2.0D) * size);
            long centreZ = Math.round((region.minZ + region.sizeZ / 2.0D) * size);
            reply(sender, "#" + (i + 1) + ": " + region.typeId + " at " + centreX + ", " + centreZ + ", "
                    + region.sizeX * size + " x " + region.sizeZ * size);
            count++;
        }
        if (count == 0) {
            reply(sender, "No cloud region above you (" + regions.size() + " in this dimension)");
        }
    }

    /** The sender's position (x, z) in world coordinates: an entity's exact one, else the console's (0, 0). */
    private static double[] senderPosition(ICommandSender sender) {
        if (sender instanceof Entity) {
            Entity entity = (Entity) sender;
            return new double[] { entity.posX, entity.posZ };
        }
        ChunkCoordinates coordinates = sender.getPlayerCoordinates();
        return new double[] { coordinates.posX + 0.5D, coordinates.posZ + 0.5D };
    }

    /** The sender's position (x, z) in voxels, as regions are measured. */
    private static double[] position(ICommandSender sender) {
        double[] position = senderPosition(sender);
        return new double[] { position[0] / CloudRegion.VOXEL_SIZE, position[1] / CloudRegion.VOXEL_SIZE };
    }

    private static void reply(ICommandSender sender, String message) {
        sender.addChatMessage(new ChatComponentText(message));
    }

    @Override
    public List<String> addTabCompletionOptions(ICommandSender sender, String[] args) {
        if (args.length == 1) {
            return getListOfStringsMatchingLastWord(args, "spawn", "info", "remove", "morph", "seed");
        }
        if (args.length == 2 && "spawn".equalsIgnoreCase(args[0])) {
            return getListOfStringsFromIterableMatchingLastWord(args, CloudTypes.ids());
        }
        if (args.length == 2 && "remove".equalsIgnoreCase(args[0])) {
            return getListOfStringsMatchingLastWord(args, "all");
        }
        return null;
    }
}
