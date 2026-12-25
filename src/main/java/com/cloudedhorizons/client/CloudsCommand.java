package com.cloudedhorizons.client;

import java.util.Arrays;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.entity.player.PlayerCapabilities;
import net.minecraft.server.integrated.IntegratedServer;
import net.minecraft.util.ChatComponentText;

import com.cloudedhorizons.Config;

/**
 * Client-side {@code /clouds} command. It hides the server's {@code /clouds}
 * ({@link com.cloudedhorizons.CloudsServerCommand}), which 1.7.10 does for any client command of the same name, so it
 * handles only its local subcommands ({@code flyspeed}, {@code profile}, {@code preview}, {@code benchmark}) and passes
 * every other line on to the server. On a server without the mod, {@code morph} and {@code seed} change the local
 * config instead.
 */
public final class CloudsCommand extends CommandBase {

    private static final String USAGE = "/clouds <flyspeed [speed] | profile | preview | benchmark [position] [setting=value ...] | spawn | info | remove | morph | speed | seed>";
    private static final String LOCAL_USAGE = "/clouds <flyspeed [speed] | morph [speed] | seed [seed] | profile | preview | benchmark [position] [setting=value ...]>";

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
        return 0;
    }

    @Override
    public boolean canCommandSenderUseCommand(ICommandSender sender) {
        return true;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) {
        boolean local = args.length > 0 && ("flyspeed".equalsIgnoreCase(args[0]) || "profile".equalsIgnoreCase(args[0])
                || "preview".equalsIgnoreCase(args[0]) || "benchmark".equalsIgnoreCase(args[0]));
        if (!local && CloudRenderer.hasServerState()) {
            // The server's command: sent as a chat line, which goes straight to the server, past the client commands.
            Minecraft.getMinecraft().thePlayer.sendChatMessage("/clouds " + String.join(" ", args));
            return;
        }
        // The benchmark takes any number of settings.
        boolean benchmark = args.length > 0 && "benchmark".equalsIgnoreCase(args[0]);
        if (args.length == 0 || (args.length > 2 && !benchmark)) {
            throw new WrongUsageException(local || !CloudRenderer.hasServerState() ? LOCAL_USAGE : USAGE);
        }
        // parseDouble and parseInt throw a NumberInvalidException, which Minecraft reports in chat.
        if ("flyspeed".equalsIgnoreCase(args[0])) {
            // Dev helper: sets the local player's creative fly speed (vanilla default 0.05).
            PlayerCapabilities capabilities = Minecraft.getMinecraft().thePlayer.capabilities;
            if (args.length == 2) {
                float speed = (float) parseDouble(sender, args[1]);
                capabilities.setFlySpeed(speed);
                boolean saved = setServerFlySpeed(speed);
                reply(sender, "Fly speed set to " + speed + (saved ? "" : " (client only, not saved)"));
            } else {
                reply(sender, "Fly speed: " + capabilities.getFlySpeed());
            }
        } else if ("morph".equalsIgnoreCase(args[0])) {
            // Without the mod on the server: morph speed of the clouds; 0 keeps them still. Saved in the config.
            if (args.length == 2) {
                Config.morphSpeed = parseDouble(sender, args[1]);
                Config.save();
                reply(sender, "Morph speed set to " + Config.morphSpeed);
            } else {
                reply(sender, "Morph speed: " + Config.morphSpeed);
            }
        } else if ("seed".equalsIgnoreCase(args[0])) {
            // Without the mod on the server: seed of the clouds. Saved in the config.
            if (args.length == 2) {
                Config.seed = parseInt(sender, args[1]);
                Config.save();
                CloudRenderer.fieldChanged();
                reply(sender, "Seed set to " + Config.seed);
            } else {
                reply(sender, "Seed: " + Config.seed);
            }
        } else if ("profile".equalsIgnoreCase(args[0]) && args.length == 1) {
            // Dev helper: logs the GPU time of the cloud passes every 2 seconds (see GpuTimer), and the GPU memory
            // now and whenever the levels are recreated.
            GpuTimer.enabled = !GpuTimer.enabled;
            if (GpuTimer.enabled) {
                long bytes = CloudRenderer.logMemory();
                reply(sender, "Cloud GPU profiling on, see the log. GPU memory: " + CloudRenderer.megabytes(bytes));
            } else {
                reply(sender, "Cloud GPU profiling off");
            }
        } else if ("preview".equalsIgnoreCase(args[0]) && args.length == 1) {
            // Shows the preview's field in the world, around the player, in place of the world's regions.
            EntityPlayer player = Minecraft.getMinecraft().thePlayer;
            if (CloudRenderer.toggleWorldPreview(player.posX, player.posZ)) {
                reply(sender, "Preview on: " + Config.cloudTypeId + " around you, the world's regions are hidden");
            } else {
                reply(sender, "Preview off");
            }
        } else if (benchmark) {
            // Measures a fixed scene offscreen, from all camera positions or the given one, and saves the results and
            // screenshots (see CloudBenchmark). Arguments like lod=16 change its settings for this run.
            String error = CloudBenchmark.start(Arrays.asList(args).subList(1, args.length));
            if (error != null) {
                reply(sender, error);
                return;
            }
            String changes = CloudBenchmark.changes();
            reply(
                    sender,
                    "Cloud benchmark started" + (changes.isEmpty() ? "" : " with " + changes) + ", at least "
                            + CloudBenchmark.seconds() + " seconds: keep the game unpaused");
        } else {
            throw new WrongUsageException(LOCAL_USAGE);
        }
    }

    /**
     * In singleplayer, also sets the fly speed on the integrated server's player, which is what the world saves
     * (the player's abilities in level.dat). The server then keeps it across rejoins and gamemode changes.
     * Returns false on a remote server, where only the client copy can be changed.
     */
    private static boolean setServerFlySpeed(float speed) {
        Minecraft mc = Minecraft.getMinecraft();
        IntegratedServer server = mc.getIntegratedServer();
        if (server == null) {
            return false;
        }
        EntityPlayerMP player = server.getConfigurationManager().func_152612_a(mc.thePlayer.getCommandSenderName());
        if (player == null) {
            return false;
        }
        player.capabilities.setFlySpeed(speed);
        return true;
    }

    private static void reply(ICommandSender sender, String message) {
        sender.addChatMessage(new ChatComponentText(message));
    }

    @Override
    public List<String> addTabCompletionOptions(ICommandSender sender, String[] args) {
        if (args.length >= 2 && "benchmark".equalsIgnoreCase(args[0])) {
            return getListOfStringsMatchingLastWord(args, CloudBenchmark.completions());
        }
        if (args.length != 1) {
            return null;
        }
        if (CloudRenderer.hasServerState()) {
            return getListOfStringsMatchingLastWord(
                    args,
                    "flyspeed",
                    "profile",
                    "preview",
                    "benchmark",
                    "spawn",
                    "info",
                    "remove",
                    "morph",
                    "speed",
                    "seed");
        }
        return getListOfStringsMatchingLastWord(args, "flyspeed", "morph", "seed", "profile", "preview", "benchmark");
    }
}
