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
 * ({@link CloudRegions}), and sets the morph speed, the region speed and the world's seed. Positions and sizes are in
 * world coordinates. The client's {@code /clouds} passes everything but its own dev helpers on to this one. Without
 * arguments, or with unknown ones, it lists its subcommands, one per line; {@code spawn} without a type explains its
 * arguments, one per line.
 */
public final class CloudsServerCommand extends CommandBase {

    /** The short usage, for {@code /help}; the full one is {@link #HELP}. */
    private static final String USAGE = "/clouds <spawn | info | remove | morph | speed | seed>";
    private static final String[] HELP = { "Cloud commands:", "/clouds spawn <type> [x z] [sizeX sizeZ]",
            "    [lifetime] [growTime] [direction] [speed]", "/clouds info", "/clouds remove <above | all>",
            "/clouds morph [speed]", "/clouds speed [speed]", "/clouds seed [seed]" };
    private static final String[] SPAWN_HELP = { "/clouds spawn <type> [x z] [sizeX sizeZ]",
            "    [lifetime] [growTime] [direction] [speed]", "  type: a cloud type, see tab completion",
            "  x z: the centre, default your position (~ for relative)", "  sizeX sizeZ: default 10000 x 10000",
            "  lifetime: in ticks, default 24000 (a day), 0 = for ever", "  growTime: in ticks, default 0",
            "  direction: degrees (0 = south, 90 = west) or random (default)",
            "  speed: world units per second, default 0.6, at most 100" };

    /** Default region size in world coordinates. */
    private static final int DEFAULT_SIZE = 10000;
    /** Largest region size in world coordinates. */
    private static final int MAX_SIZE = 65536;
    /** Default lifetime in ticks: one Minecraft day. */
    private static final int DEFAULT_LIFETIME = 24000;
    /**
     * Default speed in world coordinates per second: about vanilla's cloud drift (0.03 per tick). Much faster than
     * about 4 per second, a region moves more than a voxel between two snapshots (at 40 ticks), and the interpolation
     * cross-fades it instead of moving it.
     */
    private static final double DEFAULT_SPEED = 0.6D;
    /** Largest speed in world coordinates per second. */
    private static final double MAX_SPEED = 100.0D;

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
            replyLines(sender, HELP);
            return;
        }
        // The parse methods throw a NumberInvalidException, which Minecraft reports in chat.
        if ("spawn".equalsIgnoreCase(args[0]) && args.length <= 10) {
            spawn(sender, args);
        } else if ("info".equalsIgnoreCase(args[0]) && args.length == 1) {
            info(sender);
        } else if ("spawn".equalsIgnoreCase(args[0])) {
            replyLines(sender, SPAWN_HELP);
        } else if ("remove".equalsIgnoreCase(args[0]) && args.length == 2 && "above".equalsIgnoreCase(args[1])) {
            double[] position = position(sender);
            int removed = CloudRegions.get(sender.getEntityWorld()).removeAt(position[0], position[1]);
            reply(sender, "Removed " + removed + " cloud region(s) above you");
        } else if ("remove".equalsIgnoreCase(args[0]) && args.length == 2 && "all".equalsIgnoreCase(args[1])) {
            int removed = CloudRegions.get(sender.getEntityWorld()).clear();
            reply(sender, "Removed all " + removed + " cloud region(s) of this dimension");
        } else if ("remove".equalsIgnoreCase(args[0])) {
            throw new WrongUsageException("/clouds remove <above | all>");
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
        } else if ("speed".equalsIgnoreCase(args[0]) && args.length <= 2) {
            // How fast all regions move and age (Config.regionSpeed); 0 keeps them still. Saved in the server's config;
            // the clients get it with the morph time, right away.
            if (args.length == 2) {
                Config.regionSpeed = parseDoubleWithMin(sender, args[1], 0.0D);
                Config.save();
                reply(sender, "Cloud speed set to " + Config.regionSpeed);
            } else {
                reply(sender, "Cloud speed: " + Config.regionSpeed);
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
            replyLines(sender, HELP);
        }
    }

    /**
     * {@code spawn <type> [x z] [sizeX sizeZ] [lifetime] [growTime] [direction] [speed]}: a region on top of the
     * others, of the type, centred on x and z (default: the sender's position; {@code ~} for relative coordinates), of
     * the given size (default {@link #DEFAULT_SIZE}). It lives for the lifetime in ticks (default
     * {@link #DEFAULT_LIFETIME}, 0 for ever), grows and shrinks over the grow time in ticks (default 0), and moves in
     * the direction in degrees like a yaw (default {@code random}) at the speed in world coordinates per second
     * (default {@link #DEFAULT_SPEED}). Lifetime, grow time and speed are scaled by {@link Config#regionSpeed}
     * ({@code /clouds speed}). Any other number of arguments, or none, explains them ({@link #SPAWN_HELP}).
     */
    private static void spawn(ICommandSender sender, String[] args) {
        // The type is required; a lone x or a lone size is not enough. Explains the arguments.
        if (args.length == 1 || args.length == 3 || args.length == 5) {
            replyLines(sender, SPAWN_HELP);
            return;
        }
        String typeId = args[1];
        if (CloudTypes.get(typeId) == null) {
            throw new CommandException("There is no cloud type " + typeId);
        }
        double[] position = senderPosition(sender);
        double x = args.length > 2 ? func_110666_a(sender, position[0], args[2]) : position[0];
        double z = args.length > 3 ? func_110666_a(sender, position[1], args[3]) : position[1];
        int sizeX = args.length > 4 ? parseIntBounded(sender, args[4], CloudRegion.VOXEL_SIZE, MAX_SIZE) : DEFAULT_SIZE;
        int sizeZ = args.length > 5 ? parseIntBounded(sender, args[5], CloudRegion.VOXEL_SIZE, MAX_SIZE) : DEFAULT_SIZE;
        int lifetime = args.length > 6 ? parseIntWithMin(sender, args[6], 0) : DEFAULT_LIFETIME;
        int growTime = args.length > 7 ? parseIntWithMin(sender, args[7], 0) : 0;
        double direction;
        if (args.length > 8 && !"random".equalsIgnoreCase(args[8])) {
            direction = parseDouble(sender, args[8]);
        } else {
            direction = sender.getEntityWorld().rand.nextDouble() * 360.0D;
        }
        double speed = args.length > 9 ? parseDoubleBounded(sender, args[9], 0.0D, MAX_SPEED) : DEFAULT_SPEED;
        CloudRegions regions = CloudRegions.get(sender.getEntityWorld());
        if (regions.list().size() >= CloudRegions.MAX_REGIONS) {
            throw new CommandException("This dimension has the most cloud regions: " + CloudRegions.MAX_REGIONS);
        }
        regions.add(CloudRegion.spawn(typeId, x, z, sizeX, sizeZ, lifetime, growTime, direction, speed / 20.0D));
        reply(sender, "Spawned " + typeId + " clouds at " + Math.round(x) + ", " + Math.round(z) + ", " + sizeX
                + " x " + sizeZ);
        reply(sender, "    for " + (lifetime == 0 ? "ever" : lifetime + " ticks") + ", towards " + Math.round(direction)
                + " degrees at " + speed + " per second");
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
            double[] rect = region.rectAt(region.age, false);
            long centreX = Math.round((rect[0] + rect[2]) / 2.0D * size);
            long centreZ = Math.round((rect[1] + rect[3]) / 2.0D * size);
            String life = region.lifetime > 0.0D ? Math.round(region.age) + " of " + Math.round(region.lifetime)
                    : Math.round(region.age) + " (for ever)";
            reply(sender, "#" + (i + 1) + ": " + region.typeId + " at " + centreX + ", " + centreZ + ", "
                    + Math.round((rect[2] - rect[0]) * size) + " x " + Math.round((rect[3] - rect[1]) * size));
            reply(sender, "    age " + life + ", towards " + Math.round(region.direction) + " degrees at "
                    + region.speed * size * 20.0D + " per second");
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

    private static void replyLines(ICommandSender sender, String[] lines) {
        for (String line : lines) {
            reply(sender, line);
        }
    }

    @Override
    public List<String> addTabCompletionOptions(ICommandSender sender, String[] args) {
        if (args.length == 1) {
            return getListOfStringsMatchingLastWord(args, "spawn", "info", "remove", "morph", "speed", "seed");
        }
        if (args.length == 2 && "spawn".equalsIgnoreCase(args[0])) {
            return getListOfStringsFromIterableMatchingLastWord(args, CloudTypes.ids());
        }
        if (args.length == 2 && "remove".equalsIgnoreCase(args[0])) {
            return getListOfStringsMatchingLastWord(args, "above", "all");
        }
        return null;
    }
}
