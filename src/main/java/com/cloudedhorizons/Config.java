package com.cloudedhorizons;

import java.io.File;

import net.minecraftforge.common.config.Configuration;
import net.minecraftforge.common.config.Property;

public final class Config {

    private static final String CATEGORY_GENERAL = Configuration.CATEGORY_GENERAL;
    private static final String CATEGORY_CLOUDS = "clouds";

    public static boolean enabled = true;
    /** World Y of the bottom of the cloud field. */
    public static double cloudHeight = 160.0D;
    /** Noise range below the cutoff over which the translucent shell around the clouds fades out; 0 = no shell. */
    public static double softness = 0.1D;
    /**
     * About the thickest the translucent shell gets, in voxels: where the noise changes slowly, {@link #softness} alone
     * makes it many voxels thick, which costs a lot of faces. 0 = no limit.
     */
    public static int shellThickness = 3;
    public static final int MIN_SHELL_THICKNESS = 0;
    public static final int MAX_SHELL_THICKNESS = 64;
    /** How fast the clouds morph; 1 = 0.05 noise time units per second of game time, 0 = still. */
    public static double morphSpeed = 1.0D;
    /** How fast the cloud regions move and age: 1 = at their own speed and lifetime, 0 = still. */
    public static double regionSpeed = 1.0D;
    /**
     * Ticks left out between two remeshes while the clouds morph: 0 remeshes every tick, 20 about once a second. The
     * clouds change far less than an opacity step per tick, so leaving one out does not show (the default); more makes
     * the morphing step visibly.
     */
    public static int ticksBetweenMeshes = 1;
    public static final int MIN_TICKS_BETWEEN_MESHES = 0;
    public static final int MAX_TICKS_BETWEEN_MESHES = 20;
    /**
     * Chunks (of 32 x 32 voxel columns) per side of each LOD level: smaller levels switch to coarser voxels closer to
     * the camera, which is faster. At most 32: a level's row of voxels is one workgroup of the mesher (1024 in GL 4.3).
     */
    public static int lodSize = 8;
    public static final int MIN_LOD_SIZE = 4;
    public static final int MAX_LOD_SIZE = 32;
    /**
     * How far the clouds reach from the camera in voxels, the same whatever the LOD size (the last level is sized to
     * it). At most what 32 chunks of level 3 guarantee: 15 of its chunks on each side.
     */
    public static int renderDistance = 512;
    public static final int MIN_RENDER_DISTANCE = 32;
    public static final int MAX_RENDER_DISTANCE = 3840;
    /**
     * Width in voxels of the band in which one LOD level blends into the next coarser one, around the camera; 0 =
     * switch hard. Each band is clamped to what its level always covers.
     */
    public static double lodBlend = 16.0D;
    public static final double MIN_LOD_BLEND = 0.0D;
    public static final double MAX_LOD_BLEND = 1024.0D;
    /**
     * Distance in voxels inside the render distance over which the clouds thin out (combine.comp), and over its
     * outer quarter also fade out; 0 = cut off hard.
     */
    public static double distanceFade = 200.0D;
    public static final double MIN_DISTANCE_FADE = 0.0D;
    public static final double MAX_DISTANCE_FADE = 1024.0D;
    /**
     * Size along X and Z in voxels of the region centred on the world origin ({@link CloudRegion}) that the config
     * screen's preview shows, and that a client draws on a server without the mod. At most what the coarsest LOD level
     * can cover: 32 chunks of level 3.
     */
    public static int regionSizeX = 1024;
    public static int regionSizeZ = 1024;
    public static final int MIN_REGION_SIZE = 32;
    public static final int MAX_REGION_SIZE = 8192;
    /** Distance in voxels inside the cloud region's edge over which the clouds fade out; 0 = cut off hard. */
    public static double dropOff = 32.0D;
    public static final double MIN_DROP_OFF = 0.0D;
    public static final double MAX_DROP_OFF = 1024.0D;
    /**
     * Debug: keep the LOD levels centred on the world origin instead of following the camera, to look at their seams.
     */
    public static boolean lodCentreOrigin = false;
    /** Debug: skip the chunks and parts of rows outside the view (frustum culling); off draws everything. */
    public static boolean frustumCulling = true;
    /**
     * Draw the translucent faces at half resolution and composite them (see CloudHalfResolution): for GPUs that are slow
     * at blending many pixels. Leaves thin cracks along the edge of opaque cores. Off draws them directly.
     */
    public static boolean halfResolutionTranslucent = false;
    /**
     * Debug: skip the translucent faces hidden behind the opaque faces and the terrain (occlusion culling, see
     * CloudOcclusion); off draws them, to compare.
     */
    public static boolean occlusionCulling = true;
    /** Seed of the clouds: the same seed, morph time and position always give the same clouds. */
    public static int seed = 0;
    /** Id of the cloud type the clouds use ({@link CloudTypes}). */
    public static String cloudTypeId = CloudTypes.DEFAULT_ID;
    /**
     * The cloud type the clouds use: a copy of the saved type {@link #cloudTypeId}, changed live while it is edited
     * on the config screen, and saved by {@link #saveCloudType}.
     */
    public static CloudType cloudType = new CloudType();

    private static Configuration configuration;

    private Config() {}

    public static void synchronize(File configFile) {
        configuration = new Configuration(configFile);

        try {
            configuration.load();
            enabled = configuration.getBoolean(
                    "enabled",
                    CATEGORY_GENERAL,
                    enabled,
                    "Whether Clouded Horizons features are enabled.");
            cloudHeight = cloudHeightProperty().getDouble();
            softness = softnessProperty().getDouble();
            shellThickness = shellThicknessProperty().getInt();
            morphSpeed = morphSpeedProperty().getDouble();
            regionSpeed = regionSpeedProperty().getDouble();
            ticksBetweenMeshes = ticksBetweenMeshesProperty().getInt();
            lodSize = lodSizeProperty().getInt();
            renderDistance = renderDistanceProperty().getInt();
            distanceFade = distanceFadeProperty().getDouble();
            lodBlend = lodBlendProperty().getDouble();
            regionSizeX = regionSizeXProperty().getInt();
            regionSizeZ = regionSizeZProperty().getInt();
            dropOff = dropOffProperty().getDouble();
            lodCentreOrigin = lodCentreOriginProperty().getBoolean();
            frustumCulling = frustumCullingProperty().getBoolean();
            halfResolutionTranslucent = halfResolutionTranslucentProperty().getBoolean();
            occlusionCulling = occlusionCullingProperty().getBoolean();
            seed = seedProperty().getInt();
            // The game directory is the config directory's parent.
            CloudTypes.load(new File(configFile.getParentFile().getParentFile(), "cloudtypes"));
            String id = cloudTypeProperty().getString();
            if (!CloudTypes.exists(id)) {
                CloudedHorizons.LOG.warn("There is no cloud type " + id + ", using " + CloudTypes.DEFAULT_ID);
                id = CloudTypes.DEFAULT_ID;
            }
            selectCloudType(id);
        } finally {
            if (configuration.hasChanged()) {
                configuration.save();
            }
        }
    }

    /** Makes the clouds use the saved type with this id, which must exist; throws away unsaved edits. */
    public static void selectCloudType(String id) {
        cloudTypeId = id;
        cloudType = CloudTypes.get(id);
    }

    /**
     * Saves {@link #cloudType} as the type {@link #cloudTypeId}; the config screen does this only on an explicit
     * save.
     *
     * @return whether it was written
     */
    public static boolean saveCloudType() {
        return CloudTypes.save(cloudTypeId, cloudType);
    }

    /**
     * Writes the settings that can be changed in game back to the config file. The cloud type is saved on its own
     * ({@link #saveCloudType}).
     */
    public static void save() {
        if (configuration == null) {
            return;
        }
        cloudHeightProperty().set(cloudHeight);
        softnessProperty().set(softness);
        shellThicknessProperty().set(shellThickness);
        morphSpeedProperty().set(morphSpeed);
        regionSpeedProperty().set(regionSpeed);
        ticksBetweenMeshesProperty().set(ticksBetweenMeshes);
        lodSizeProperty().set(lodSize);
        renderDistanceProperty().set(renderDistance);
        distanceFadeProperty().set(distanceFade);
        lodBlendProperty().set(lodBlend);
        regionSizeXProperty().set(regionSizeX);
        regionSizeZProperty().set(regionSizeZ);
        dropOffProperty().set(dropOff);
        lodCentreOriginProperty().set(lodCentreOrigin);
        frustumCullingProperty().set(frustumCulling);
        halfResolutionTranslucentProperty().set(halfResolutionTranslucent);
        occlusionCullingProperty().set(occlusionCulling);
        seedProperty().set(seed);
        cloudTypeProperty().set(cloudTypeId);
        configuration.save();
    }

    private static Property cloudHeightProperty() {
        return configuration.get(CATEGORY_CLOUDS, "height", 160.0D, "World Y of the bottom of the cloud field.");
    }

    private static Property softnessProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "softness",
                0.1D,
                "Noise range below the cutoff over which the translucent shell around the clouds fades out. "
                        + "0 means no shell.");
    }

    private static Property shellThicknessProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "shellThickness",
                3,
                "About the thickest the translucent shell around the clouds gets, in voxels. Thinner is faster. "
                        + "0 means no limit.",
                MIN_SHELL_THICKNESS,
                MAX_SHELL_THICKNESS);
    }

    private static Property morphSpeedProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "morphSpeed",
                1.0D,
                "How fast the clouds morph: 1 reshapes them in about 20 seconds, 0 keeps them still.");
    }

    private static Property regionSpeedProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "regionSpeed",
                1.0D,
                "How fast the cloud regions move and age: 1 = at their own speed and lifetime, 0 keeps them still.");
    }

    private static Property ticksBetweenMeshesProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "ticksBetweenMeshes",
                1,
                "Ticks left out between two remeshes while the clouds morph: 0 every tick, 20 about once a second.",
                MIN_TICKS_BETWEEN_MESHES,
                MAX_TICKS_BETWEEN_MESHES);
    }

    private static Property lodSizeProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "lodSize",
                8,
                "Chunks (32 x 32 voxel columns each) per side of each level of detail. Smaller levels switch to "
                        + "coarser voxels closer to the camera, which is faster.",
                MIN_LOD_SIZE,
                MAX_LOD_SIZE);
    }

    private static Property renderDistanceProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "renderDistance",
                512,
                "How far the clouds reach from the camera in voxels, whatever the level of detail size.",
                MIN_RENDER_DISTANCE,
                MAX_RENDER_DISTANCE);
    }

    private static Property distanceFadeProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "distanceFade",
                200.0D,
                "Distance in voxels inside the render distance over which the clouds thin out into scattered bits "
                        + "and fade. 0 cuts them off hard.",
                MIN_DISTANCE_FADE,
                MAX_DISTANCE_FADE);
    }

    private static Property lodBlendProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "lodBlend",
                16.0D,
                "Width in voxels of the band in which one level of detail blends into the next coarser one. "
                        + "0 switches hard.",
                MIN_LOD_BLEND,
                MAX_LOD_BLEND);
    }

    private static Property regionSizeXProperty() {
        return regionSizeProperty("regionSizeX", "X");
    }

    private static Property regionSizeZProperty() {
        return regionSizeProperty("regionSizeZ", "Z");
    }

    private static Property regionSizeProperty(String key, String axis) {
        return configuration.get(
                CATEGORY_CLOUDS,
                key,
                1024,
                "Size of the cloud area along " + axis
                        + " in voxels, centred on the world origin. The clouds are cut off at its edge.",
                MIN_REGION_SIZE,
                MAX_REGION_SIZE);
    }

    private static Property dropOffProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "dropOff",
                32.0D,
                "Distance in voxels inside the cloud area's edge over which the clouds fade out. "
                        + "0 cuts them off hard.",
                MIN_DROP_OFF,
                MAX_DROP_OFF);
    }

    private static Property frustumCullingProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "frustumCulling",
                true,
                "Debug: skip the clouds outside the view. False draws everything, to compare.");
    }

    private static Property occlusionCullingProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "occlusionCulling",
                true,
                "Debug: skip the translucent clouds hidden behind opaque ones and the terrain. False draws them.");
    }

    private static Property halfResolutionTranslucentProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "halfResolutionTranslucent",
                false,
                "Translucent clouds at half resolution: may be faster on slow GPUs, but leaves thin cracks at edges.");
    }

    private static Property lodCentreOriginProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "lodCentreOrigin",
                false,
                "Debug: keep the levels of detail centred on the world origin instead of following the camera, so "
                        + "their borders stand still.");
    }

    private static Property cloudTypeProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "type",
                CloudTypes.DEFAULT_ID,
                "Id of the cloud type the clouds use: a built-in type or a file <id>.json in the cloudtypes folder.");
    }

    private static Property seedProperty() {
        return configuration.get(
                CATEGORY_CLOUDS,
                "seed",
                0,
                "Seed of the clouds. The same seed, morph time and position always give the same clouds.");
    }
}
