package com.cloudedhorizons;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

import org.apache.commons.io.IOUtils;

/**
 * The cloud types there are, by id. Built-in types cannot be changed, only copied: {@code <empty>}, the defaults of
 * {@link CloudType} without a file, and the types shipped in the mod ({@code assets/cloudedhorizons/cloudtypes}). The
 * JSON files in {@code cloudtypes/} in the game directory are the player's own types. A type's id is its file name
 * without {@code .json}; the built-in ids are taken. The types here are the saved ones; {@link Config#cloudType} is the
 * one being edited.
 */
public final class CloudTypes {

    /**
     * The type the clouds use when none is set, or the set one does not exist: the defaults of {@link CloudType},
     * without a file. The brackets keep it apart from every file's id.
     */
    public static final String DEFAULT_ID = "<empty>";
    /** Ids of the built-in types shipped in the mod, each {@code <id>.json} in its {@code cloudtypes} assets. */
    private static final String[] BUILT_IN_IDS = { "cumulus_cauliflower", "cumulus_humilis" };
    private static final String BUILT_IN_PATH = "/assets/cloudedhorizons/cloudtypes/";
    private static final String EXTENSION = ".json";
    /** Ids are file names, so only characters that are safe in one on every system. */
    private static final Pattern ID_PATTERN = Pattern.compile("[a-z0-9_-]{1,32}");

    /** All types by id, sorted: the built-in ones and the files ({@link #DEFAULT_ID} first, see {@link #ids}). */
    private static final Map<String, CloudType> TYPES = new TreeMap<>();
    private static File dir;

    private CloudTypes() {}

    /** Loads the built-in types and the files in {@code typesDir}. Files that cannot be read are logged and skipped. */
    public static void load(File typesDir) {
        dir = typesDir;
        TYPES.clear();
        TYPES.put(DEFAULT_ID, new CloudType());
        for (String id : BUILT_IN_IDS) {
            TYPES.put(id, readBuiltIn(id));
        }
        File[] files = dir.listFiles((d, name) -> name.endsWith(EXTENSION));
        if (files == null) {
            return;
        }
        for (File file : files) {
            String name = file.getName();
            String id = name.substring(0, name.length() - EXTENSION.length());
            if (!isValidId(id)) {
                CloudedHorizons.LOG.warn("Skipping cloud type " + file + ": the name must match " + ID_PATTERN);
                continue;
            }
            if (isBuiltIn(id)) {
                CloudedHorizons.LOG.warn("Skipping cloud type " + file + ": " + id + " is a built-in type");
                continue;
            }
            try {
                String json = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                TYPES.put(id, CloudType.fromJson(json));
            } catch (IOException | IllegalArgumentException e) {
                CloudedHorizons.LOG.error("Could not read cloud type " + file + ", skipping it", e);
            }
        }
    }

    /** A built-in type from the jar; the defaults of {@link CloudType} if it is missing or broken. */
    private static CloudType readBuiltIn(String id) {
        try (InputStream in = CloudTypes.class.getResourceAsStream(BUILT_IN_PATH + id + EXTENSION)) {
            if (in == null) {
                CloudedHorizons.LOG.error("Built-in cloud type " + id + " is missing, using the defaults");
                return new CloudType();
            }
            return CloudType.fromJson(IOUtils.toString(in, StandardCharsets.UTF_8));
        } catch (IOException | IllegalArgumentException e) {
            CloudedHorizons.LOG.error("Could not read built-in cloud type " + id + ", using the defaults", e);
            return new CloudType();
        }
    }

    public static boolean isValidId(String id) {
        return ID_PATTERN.matcher(id).matches();
    }

    /** The ids of all types: {@link #DEFAULT_ID} first, then sorted. */
    public static List<String> ids() {
        // '<' sorts after the digits, so the default is moved to the front.
        List<String> ids = new ArrayList<>(TYPES.keySet());
        ids.remove(DEFAULT_ID);
        ids.add(0, DEFAULT_ID);
        return ids;
    }

    public static boolean exists(String id) {
        return TYPES.containsKey(id);
    }

    /** A copy of the saved type, or null if there is none with this id. */
    public static CloudType get(String id) {
        CloudType type = TYPES.get(id);
        return type == null ? null : type.copy();
    }

    public static boolean isBuiltIn(String id) {
        return DEFAULT_ID.equals(id) || Arrays.asList(BUILT_IN_IDS).contains(id);
    }

    /**
     * Writes the type to its file. Built-in types cannot be saved.
     *
     * @return whether it was written
     */
    public static boolean save(String id, CloudType type) {
        if (isBuiltIn(id)) {
            CloudedHorizons.LOG.error("Cannot save the built-in cloud type " + id);
            return false;
        }
        File file = file(id);
        try {
            dir.mkdirs();
            Files.write(file.toPath(), type.toJson().getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            CloudedHorizons.LOG.error("Could not write " + file, e);
            return false;
        }
        TYPES.put(id, type.copy());
        return true;
    }

    /**
     * Deletes the type and its file. Built-in types cannot be deleted.
     *
     * @return whether it was deleted
     */
    public static boolean delete(String id) {
        if (isBuiltIn(id)) {
            CloudedHorizons.LOG.error("Cannot delete the built-in cloud type " + id);
            return false;
        }
        File file = file(id);
        if (file.isFile() && !file.delete()) {
            CloudedHorizons.LOG.error("Could not delete " + file);
            return false;
        }
        TYPES.remove(id);
        return true;
    }

    private static File file(String id) {
        return new File(dir, id + EXTENSION);
    }
}
