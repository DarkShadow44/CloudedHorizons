package com.cloudedhorizons.client;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import net.minecraft.client.Minecraft;

import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.util.tinyfd.TinyFileDialogs;

import com.cloudedhorizons.CloudedHorizons;
import com.cloudedhorizons.Config;
import com.cloudedhorizons.NoiseLayer;

/**
 * Import and export of the cloud settings as an editable text file. Format: one {@code key = value} per line,
 * {@code #} starts a comment, and each {@code layer = scaleX, scaleY, scaleZ, multiplier, offset} line adds a noise
 * layer in order; an optional sixth value {@code hidden} keeps the layer out of the sum. Keys that are missing on
 * import keep their current value; layers are replaced only if the file has at least one.
 */
public final class CloudPreset {

    private static final String EXTENSION = "*.clouds.txt";

    private CloudPreset() {}

    /** Current settings as text. */
    public static String export() {
        StringBuilder sb = new StringBuilder();
        sb.append("# Clouded Horizons cloud settings. Sizes are in cloud voxels.\n");
        sb.append("height = ").append(CloudRenderer.getFieldHeight()).append('\n');
        sb.append("cutoff = ").append(num(CloudRenderer.getCutoff())).append('\n');
        sb.append("softness = ").append(num(CloudRenderer.getSoftness())).append('\n');
        sb.append("edgeFade = ").append(num(CloudRenderer.getEdgeFade())).append('\n');
        sb.append("morphSpeed = ").append(num(CloudRenderer.getMorphSpeed())).append('\n');
        sb.append("baseY = ").append(num(CloudRenderer.getBaseY())).append('\n');
        sb.append("# layer = scaleX, scaleY, scaleZ, multiplier, offset[, hidden]\n");
        for (NoiseLayer l : CloudRenderer.getNoiseLayers()) {
            sb.append("layer = ")
                    .append(num(l.scaleX)).append(", ")
                    .append(num(l.scaleY)).append(", ")
                    .append(num(l.scaleZ)).append(", ")
                    .append(num(l.multiplier)).append(", ")
                    .append(num(l.offset));
            if (!l.visible) sb.append(", hidden");
            sb.append('\n');
        }
        return sb.toString();
    }

    /**
     * Parses {@code text} and applies it. Nothing is applied if any line is invalid.
     *
     * @throws IllegalArgumentException with a message naming the bad line
     */
    public static void apply(String text) {
        Integer height = null;
        Double cutoff = null, softness = null, edgeFade = null, morphSpeed = null, baseY = null;
        List<NoiseLayer> layers = new ArrayList<>();

        String[] lines = text.split("\\r?\\n");
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            int hash = line.indexOf('#');
            if (hash >= 0) line = line.substring(0, hash);
            line = line.trim();
            if (line.isEmpty()) continue;
            int eq = line.indexOf('=');
            if (eq < 0) throw bad(i, "expected key = value");
            String key = line.substring(0, eq).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(eq + 1).trim();
            try {
                switch (key) {
                    case "height":
                        height = Integer.parseInt(value);
                        if (height < 1 || height > 128) throw bad(i, "height must be 1..128");
                        break;
                    case "cutoff":
                        cutoff = Double.parseDouble(value);
                        break;
                    case "softness":
                        softness = Double.parseDouble(value);
                        if (softness < 0) throw bad(i, "softness must be >= 0");
                        break;
                    case "edgefade":
                        edgeFade = Double.parseDouble(value);
                        if (edgeFade < 0) throw bad(i, "edgeFade must be >= 0");
                        break;
                    case "morphspeed":
                        morphSpeed = Double.parseDouble(value);
                        break;
                    case "basey":
                        baseY = Double.parseDouble(value);
                        break;
                    case "layer": {
                        String[] parts = value.split(",");
                        if (parts.length != 5 && parts.length != 6) throw bad(i, "layer needs 5 values (+ hidden)");
                        NoiseLayer l = new NoiseLayer();
                        l.scaleX = Double.parseDouble(parts[0].trim());
                        l.scaleY = Double.parseDouble(parts[1].trim());
                        l.scaleZ = Double.parseDouble(parts[2].trim());
                        l.multiplier = Double.parseDouble(parts[3].trim());
                        l.offset = Double.parseDouble(parts[4].trim());
                        if (parts.length == 6) {
                            if (!parts[5].trim().equalsIgnoreCase("hidden")) {
                                throw bad(i, "6th layer value must be 'hidden'");
                            }
                            l.visible = false;
                        }
                        if (l.scaleX <= 0 || l.scaleY <= 0 || l.scaleZ <= 0) throw bad(i, "scales must be > 0");
                        if (layers.size() >= Config.MAX_NOISE_LAYERS) {
                            throw bad(i, "at most " + Config.MAX_NOISE_LAYERS + " layers");
                        }
                        layers.add(l);
                        break;
                    }
                    default:
                        throw bad(i, "unknown key '" + key + "'");
                }
            } catch (NumberFormatException e) {
                throw bad(i, "not a number");
            }
        }

        if (height != null) CloudRenderer.setFieldHeight(height);
        if (cutoff != null) CloudRenderer.setCutoff(cutoff);
        if (softness != null) CloudRenderer.setSoftness(softness);
        if (edgeFade != null) CloudRenderer.setEdgeFade(edgeFade);
        if (morphSpeed != null) CloudRenderer.setMorphSpeed(morphSpeed);
        if (baseY != null) CloudRenderer.setBaseY(baseY);
        if (!layers.isEmpty()) {
            List<NoiseLayer> current = CloudRenderer.getNoiseLayers();
            current.clear();
            current.addAll(layers);
        }
        CloudRenderer.fieldChanged();
    }

    /** Shows a native save dialog and writes the current settings. Returns a status message for the editor. */
    public static String exportToFile() {
        String path = saveDialog();
        if (path == null) return null;
        try {
            Files.write(new File(path).toPath(), export().getBytes(StandardCharsets.UTF_8));
            return "Exported to " + new File(path).getName();
        } catch (IOException e) {
            CloudedHorizons.LOG.warn("Cloud settings export failed", e);
            return "Export failed: " + e.getMessage();
        }
    }

    /** Shows a native open dialog and applies the chosen file. Returns a status message for the editor. */
    public static String importFromFile() {
        String path = openDialog();
        if (path == null) return null;
        try {
            apply(new String(Files.readAllBytes(new File(path).toPath()), StandardCharsets.UTF_8));
            return "Imported " + new File(path).getName();
        } catch (IOException e) {
            CloudedHorizons.LOG.warn("Cloud settings import failed", e);
            return "Import failed: " + e.getMessage();
        } catch (IllegalArgumentException e) {
            return "Import failed: " + e.getMessage();
        }
    }

    private static String saveDialog() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            File def = new File(presetDir(), "clouds.clouds.txt");
            return TinyFileDialogs.tinyfd_saveFileDialog(
                    "Export cloud settings",
                    def.getAbsolutePath(),
                    filter(stack),
                    "Cloud settings");
        }
    }

    private static String openDialog() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            return TinyFileDialogs.tinyfd_openFileDialog(
                    "Import cloud settings",
                    presetDir().getAbsolutePath() + File.separator,
                    filter(stack),
                    "Cloud settings",
                    false);
        }
    }

    private static PointerBuffer filter(MemoryStack stack) {
        PointerBuffer patterns = stack.mallocPointer(1);
        patterns.put(stack.UTF8(EXTENSION));
        patterns.flip();
        return patterns;
    }

    /** {@code .minecraft/cloudpresets}, created on first use. */
    private static File presetDir() {
        File dir = new File(Minecraft.getMinecraft().mcDataDir, "cloudpresets");
        dir.mkdirs();
        return dir;
    }

    private static IllegalArgumentException bad(int lineIndex, String message) {
        return new IllegalArgumentException("line " + (lineIndex + 1) + ": " + message);
    }

    /** Shortest round-trip form, without a trailing ".0" for whole numbers. */
    private static String num(double v) {
        if (v == Math.rint(v) && Math.abs(v) < 1e15) return Long.toString((long) v);
        return Double.toString(v);
    }
}
