package com.cloudedhorizons.client;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import net.minecraft.client.Minecraft;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import com.cloudedhorizons.CloudType;
import com.cloudedhorizons.CloudedHorizons;
import com.cloudedhorizons.Config;

/**
 * Import and export of the cloud type as JSON files, chosen in native file dialogs (LWJGL3 TinyFileDialogs) that
 * start in {@code .minecraft/cloudtypes}. The format is the same as the type's config file.
 */
public final class CloudTypeFiles {

    private static final String PATTERN = "*.json";

    private CloudTypeFiles() {}

    /** Asks for a file and writes the current cloud type to it. Returns a status message, or null if cancelled. */
    public static String exportToFile() {
        String path;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            path = TinyFileDialogs.tinyfd_saveFileDialog(
                    "Export cloud type",
                    new File(typesDir(), "clouds.json").getAbsolutePath(),
                    filter(stack),
                    "Cloud type (JSON)");
        }
        if (path == null) {
            return null;
        }
        File file = new File(path);
        try {
            Files.write(file.toPath(), Config.cloudType.toJson().getBytes(StandardCharsets.UTF_8));
            return "Exported " + file.getName();
        } catch (IOException e) {
            CloudedHorizons.LOG.warn("Cloud export failed", e);
            return "Export failed: " + e.getMessage();
        }
    }

    /**
     * Asks for a file and replaces the current cloud type with it. Nothing changes if the file is invalid. Returns a
     * status message, or null if cancelled.
     */
    public static String importFromFile() {
        String path;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            path = TinyFileDialogs.tinyfd_openFileDialog(
                    "Import cloud type",
                    typesDir().getAbsolutePath() + File.separator,
                    filter(stack),
                    "Cloud type (JSON)",
                    false);
        }
        if (path == null) {
            return null;
        }
        File file = new File(path);
        try {
            String json = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            Config.cloudType = CloudType.fromJson(json);
        } catch (IOException e) {
            CloudedHorizons.LOG.warn("Cloud import failed", e);
            return "Import failed: " + e.getMessage();
        } catch (IllegalArgumentException e) {
            return "Import failed: " + e.getMessage();
        }
        CloudRenderer.fieldChanged();
        Config.save();
        return "Imported " + file.getName();
    }

    private static PointerBuffer filter(MemoryStack stack) {
        PointerBuffer patterns = stack.mallocPointer(1);
        patterns.put(stack.UTF8(PATTERN));
        patterns.flip();
        return patterns;
    }

    /** {@code .minecraft/cloudtypes}, created on first use. */
    private static File typesDir() {
        File dir = new File(Minecraft.getMinecraft().mcDataDir, "cloudtypes");
        dir.mkdirs();
        return dir;
    }
}
