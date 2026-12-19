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
        } finally {
            if (configuration.hasChanged()) {
                configuration.save();
            }
        }
    }

    /** Writes the settings that can be changed in game back to the config file. */
    public static void save() {
        if (configuration == null) {
            return;
        }
        cloudHeightProperty().set(cloudHeight);
        softnessProperty().set(softness);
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
}
