package com.cloudedhorizons.client;

import java.util.List;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import java.util.function.Predicate;

import com.cleanroommc.modularui.api.drawable.IKey;
import com.cleanroommc.modularui.factory.ClientGUI;
import com.cleanroommc.modularui.screen.CustomModularScreen;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.screen.viewport.ModularGuiContext;
import com.cleanroommc.modularui.value.DoubleValue;
import com.cleanroommc.modularui.widgets.ButtonWidget;
import com.cleanroommc.modularui.widgets.SliderWidget;
import com.cleanroommc.modularui.widgets.textfield.TextFieldWidget;

import com.cloudedhorizons.CloudType;
import com.cloudedhorizons.CloudedHorizons;
import com.cloudedhorizons.Config;
import com.cloudedhorizons.NoiseLayer;

/**
 * Global Clouded Horizons settings (ModularUI2), opened from the options screen: fullscreen, the settings on the left
 * and a preview of the clouds on the right ({@link CloudPreviewWidget}). Every change applies to the clouds right away
 * and is written to the config file at most once per second, and when the screen closes.
 */
public final class CloudConfigScreen extends CustomModularScreen {

    /** Softness limits. The text field accepts more than the slider, which covers the useful range. */
    private static final double MIN_SOFTNESS = 0.0D;
    private static final double MAX_SOFTNESS = 1.0D;
    private static final double SLIDER_MAX_SOFTNESS = 0.5D;
    /** Cloud height limits in world Y. */
    private static final double MIN_HEIGHT = -64.0D;
    private static final double MAX_HEIGHT = 1000.0D;
    private static final double SLIDER_MIN_HEIGHT = 64.0D;
    private static final double SLIDER_MAX_HEIGHT = 1000.0D;
    /** The text field accepts up to {@link Config#MAX_INTERPOLATION_TICKS}. */
    private static final double SLIDER_MAX_INTERPOLATION_TICKS = 200.0D;
    /** Slider ranges of the noise layer settings; the text fields accept the limits in {@link NoiseLayer}. */
    private static final double SLIDER_MIN_SCALE = 1.0D;
    private static final double SLIDER_MAX_SCALE = 256.0D;
    private static final double SLIDER_MIN_MULTIPLIER = 0.0D;
    private static final double SLIDER_MAX_MULTIPLIER = 4.0D;
    private static final double SLIDER_MIN_OFFSET = -1.0D;
    private static final double SLIDER_MAX_OFFSET = 1.0D;
    /** Half of today's 32 layers. */
    private static final double SLIDER_MAX_FADE = 16.0D;
    /** Today's field is 32 voxels high. */
    private static final double SLIDER_MAX_BAND = 32.0D;
    /** The text field accepts up to {@link Config#MAX_LOD_BLEND}. */
    private static final double SLIDER_MAX_LOD_BLEND = 128.0D;
    /** The text field accepts up to {@link Config#MAX_DISTANCE_FADE}. */
    private static final double SLIDER_MAX_DISTANCE_FADE = 256.0D;
    /** The text field accepts up to {@link Config#MAX_DROP_OFF}. */
    private static final double SLIDER_MAX_DROP_OFF = 256.0D;

    private static final int ROW_HEIGHT = 18;
    private static final int FIRST_ROW = 22;
    /** Width of the settings column on the left; the preview fills the rest of the screen. */
    private static final int SETTINGS_WIDTH = 220;
    private static final int PREVIEW_MARGIN = 4;
    private static final int LAYER_BUTTON_SIZE = 16;
    private static final int FILE_BUTTON_WIDTH = 40;
    private static final int NOISE_BUTTON_WIDTH = 161;

    /** Minimum time between config writes, so a dragged slider does not rewrite the file every frame. */
    private static final long SAVE_INTERVAL_MS = 1000L;
    /** Minimum time between LOD size and render distance changes, since each one recreates all levels. */
    private static final long LEVELS_INTERVAL_MS = 500L;

    /** Selected noise layer; kept when the screen is reopened. */
    private static int selectedLayer;
    /** Result of the last import or export, shown in the bottom row; cleared by the next button press. */
    private static String status;

    private boolean dirty;
    /**
     * The LOD size and render distance shown in their rows. Changing them recreates all levels, so they go to
     * {@link Config#lodSize} and {@link Config#renderDistance} at most twice a second, also while a slider is held (see
     * {@link #onUpdate}).
     */
    private int pendingLodSize = Config.lodSize;
    private int pendingRenderDistance = Config.renderDistance;
    private long lastSaveMs;
    private long lastLevelsMs;
    private int rows;

    private CloudConfigScreen() {
        super(CloudedHorizons.MOD_ID);
    }

    public static void open() {
        ClientGUI.open(new CloudConfigScreen());
    }

    @Override
    public ModularPanel buildUI(ModularGuiContext context) {
        rows = 0;
        List<NoiseLayer> layers = Config.cloudType.noiseLayers;
        selectedLayer = Math.max(0, Math.min(selectedLayer, layers.size() - 1));
        ModularPanel panel = ModularPanel.defaultPanel("cloud_config").full();
        panel.child(IKey.str(CloudedHorizons.MOD_NAME).asWidget().top(7).left(7));
        panel.child(
                button("Export", FILE_BUTTON_WIDTH, () -> status = CloudTypeFiles.exportToFile())
                        .top(4)
                        .left(SETTINGS_WIDTH - 7 - FILE_BUTTON_WIDTH));
        panel.child(
                button("Import", FILE_BUTTON_WIDTH, () -> status = CloudTypeFiles.importFromFile())
                        .top(4)
                        .left(SETTINGS_WIDTH - 7 - 2 * FILE_BUTTON_WIDTH - 2));
        panel.child(
                new CloudPreviewWidget().top(PREVIEW_MARGIN)
                        .left(SETTINGS_WIDTH)
                        .right(PREVIEW_MARGIN)
                        .bottom(PREVIEW_MARGIN));
        addRow(
                panel,
                "Softness",
                doubleField(() -> Config.softness, this::setSoftness, MIN_SOFTNESS, MAX_SOFTNESS),
                slider(MIN_SOFTNESS, SLIDER_MAX_SOFTNESS, () -> Config.softness, v -> setSoftness(round2(v))));
        addRow(
                panel,
                "Cloud Y",
                doubleField(() -> Config.cloudHeight, this::setHeight, MIN_HEIGHT, MAX_HEIGHT),
                slider(SLIDER_MIN_HEIGHT, SLIDER_MAX_HEIGHT, () -> Config.cloudHeight, v -> setHeight(Math.round(v))));
        addNoiseRow(panel);
        addRow(
                panel,
                "Interp.",
                doubleField(
                        () -> Config.interpolationTicks,
                        this::setInterpolationTicks,
                        Config.MIN_INTERPOLATION_TICKS,
                        Config.MAX_INTERPOLATION_TICKS),
                slider(
                        Config.MIN_INTERPOLATION_TICKS,
                        SLIDER_MAX_INTERPOLATION_TICKS,
                        () -> Config.interpolationTicks,
                        this::setInterpolationTicks));
        addRow(
                panel,
                "LOD size",
                doubleField(() -> pendingLodSize, this::setLodSize, Config.MIN_LOD_SIZE, Config.MAX_LOD_SIZE),
                slider(Config.MIN_LOD_SIZE, Config.MAX_LOD_SIZE, () -> pendingLodSize, this::setLodSize));
        addRow(
                panel,
                "LOD blend",
                doubleField(() -> Config.lodBlend, this::setLodBlend, Config.MIN_LOD_BLEND, Config.MAX_LOD_BLEND),
                slider(
                        Config.MIN_LOD_BLEND,
                        SLIDER_MAX_LOD_BLEND,
                        () -> Config.lodBlend,
                        v -> setLodBlend(Math.round(v))));
        addRow(
                panel,
                "Distance",
                doubleField(
                        () -> pendingRenderDistance,
                        this::setRenderDistance,
                        Config.MIN_RENDER_DISTANCE,
                        Config.MAX_RENDER_DISTANCE),
                slider(
                        Config.MIN_RENDER_DISTANCE,
                        Config.MAX_RENDER_DISTANCE,
                        () -> pendingRenderDistance,
                        this::setRenderDistance));
        addRow(
                panel,
                "Dist. fade",
                doubleField(
                        () -> Config.distanceFade,
                        this::setDistanceFade,
                        Config.MIN_DISTANCE_FADE,
                        Config.MAX_DISTANCE_FADE),
                slider(
                        Config.MIN_DISTANCE_FADE,
                        SLIDER_MAX_DISTANCE_FADE,
                        () -> Config.distanceFade,
                        v -> setDistanceFade(Math.round(v))));
        addRow(
                panel,
                "Size X",
                doubleField(
                        () -> Config.regionSizeX,
                        v -> setRegionSize(v, Config.regionSizeZ),
                        Config.MIN_REGION_SIZE,
                        Config.MAX_REGION_SIZE),
                slider(
                        Config.MIN_REGION_SIZE,
                        Config.MAX_REGION_SIZE,
                        () -> Config.regionSizeX,
                        v -> setRegionSize(v, Config.regionSizeZ)));
        addRow(
                panel,
                "Size Z",
                doubleField(
                        () -> Config.regionSizeZ,
                        v -> setRegionSize(Config.regionSizeX, v),
                        Config.MIN_REGION_SIZE,
                        Config.MAX_REGION_SIZE),
                slider(
                        Config.MIN_REGION_SIZE,
                        Config.MAX_REGION_SIZE,
                        () -> Config.regionSizeZ,
                        v -> setRegionSize(Config.regionSizeX, v)));
        // Temporary, for testing: sets both sizes to twice the radius (a square region).
        addRow(
                panel,
                "Radius",
                doubleField(
                        () -> Config.regionSizeX / 2,
                        v -> setRegionSize(2 * v, 2 * v),
                        Config.MIN_REGION_SIZE / 2,
                        Config.MAX_REGION_SIZE / 2),
                slider(
                        Config.MIN_REGION_SIZE / 2,
                        Config.MAX_REGION_SIZE / 2,
                        () -> Config.regionSizeX / 2,
                        v -> setRegionSize(2 * Math.round(v), 2 * Math.round(v))));
        addRow(
                panel,
                "Drop-off",
                doubleField(() -> Config.dropOff, this::setDropOff, Config.MIN_DROP_OFF, Config.MAX_DROP_OFF),
                slider(Config.MIN_DROP_OFF, SLIDER_MAX_DROP_OFF, () -> Config.dropOff, v -> setDropOff(Math.round(v))));
        addRow(
                panel,
                "Cutoff",
                doubleField(
                        () -> Config.cloudType.cutoff,
                        typeChanged(v -> Config.cloudType.cutoff = v),
                        CloudType.MIN_CUTOFF,
                        CloudType.MAX_CUTOFF),
                slider(
                        CloudType.MIN_CUTOFF,
                        CloudType.MAX_CUTOFF,
                        () -> Config.cloudType.cutoff,
                        typeChanged(v -> Config.cloudType.cutoff = round2(v))));

        addLayerBar(panel, layers.size());
        NoiseLayer layer = layers.get(selectedLayer);
        addScaleRow(panel, "Scale X", () -> layer.scaleX, v -> layer.scaleX = v);
        addScaleRow(panel, "Scale Y", () -> layer.scaleY, v -> layer.scaleY = v);
        addScaleRow(panel, "Scale Z", () -> layer.scaleZ, v -> layer.scaleZ = v);
        addRow(
                panel,
                "Multiplier",
                doubleField(
                        () -> layer.multiplier,
                        typeChanged(v -> layer.multiplier = v),
                        NoiseLayer.MIN_MULTIPLIER,
                        NoiseLayer.MAX_MULTIPLIER),
                slider(
                        SLIDER_MIN_MULTIPLIER,
                        SLIDER_MAX_MULTIPLIER,
                        () -> layer.multiplier,
                        typeChanged(v -> layer.multiplier = round2(v))));
        addRow(
                panel,
                "Offset",
                doubleField(
                        () -> layer.offset,
                        typeChanged(v -> layer.offset = v),
                        NoiseLayer.MIN_OFFSET,
                        NoiseLayer.MAX_OFFSET),
                slider(
                        SLIDER_MIN_OFFSET,
                        SLIDER_MAX_OFFSET,
                        () -> layer.offset,
                        typeChanged(v -> layer.offset = round2(v))));
        addRow(
                panel,
                "Bottom",
                doubleField(
                        () -> layer.bottom,
                        typeChanged(v -> layer.bottom = v),
                        NoiseLayer.MIN_BOTTOM,
                        NoiseLayer.MAX_BOTTOM),
                slider(0.0D, SLIDER_MAX_BAND, () -> layer.bottom, typeChanged(v -> layer.bottom = round2(v))));
        addRow(
                panel,
                "Height",
                doubleField(
                        () -> layer.height,
                        typeChanged(v -> layer.height = v),
                        NoiseLayer.MIN_HEIGHT,
                        NoiseLayer.MAX_HEIGHT),
                slider(
                        NoiseLayer.MIN_HEIGHT,
                        SLIDER_MAX_BAND,
                        () -> layer.height,
                        typeChanged(v -> layer.height = round2(v))));
        addFadeRow(panel, "Fade bot", () -> layer.fadeBottom, v -> layer.fadeBottom = v);
        addFadeRow(panel, "Fade top", () -> layer.fadeTop, v -> layer.fadeTop = v);

        if (status != null) {
            panel.child(IKey.str(status).asWidget().top(FIRST_ROW + rows * ROW_HEIGHT + 4).left(7));
        }
        return panel;
    }

    /** Global noise switch: one button that toggles between psrdnoise and 4D simplex noise for all layers. */
    private void addNoiseRow(ModularPanel panel) {
        int top = FIRST_ROW + rows++ * ROW_HEIGHT;
        panel.child(IKey.str("Noise").asWidget().top(top + 4).left(7));
        String label = Config.psrdNoise ? "psrdnoise" : "4D simplex";
        panel.child(button(label, NOISE_BUTTON_WIDTH, () -> {
            Config.psrdNoise = !Config.psrdNoise;
            CloudRenderer.fieldChanged();
            dirty = true;
        }).top(top).left(52));
    }

    /**
     * Row of layer buttons: one per layer (selects it), "+" adds a layer, "-" removes the selected one. The screen is
     * reopened after each button press, since its rows show the selected layer.
     */
    private void addLayerBar(ModularPanel panel, int layerCount) {
        int top = FIRST_ROW + rows++ * ROW_HEIGHT;
        panel.child(IKey.str("Layer").asWidget().top(top + 4).left(7));
        int left = 52;
        for (int i = 0; i < layerCount; i++) {
            int index = i;
            String label = index == selectedLayer ? "[" + (index + 1) + "]" : String.valueOf(index + 1);
            panel.child(button(label, () -> selectedLayer = index).top(top).left(left));
            left += LAYER_BUTTON_SIZE + 2;
        }
        if (layerCount < CloudType.MAX_NOISE_LAYERS) {
            panel.child(button("+", this::addLayer).top(top).left(left));
            left += LAYER_BUTTON_SIZE + 2;
        }
        if (layerCount > 1) {
            panel.child(button("-", this::removeLayer).top(top).left(left));
        }
    }

    /** Adds a layer after the last one, one octave finer: half its scale and multiplier, no offset. */
    private void addLayer() {
        List<NoiseLayer> layers = Config.cloudType.noiseLayers;
        NoiseLayer layer = layers.get(layers.size() - 1).copy();
        layer.scaleX = Math.max(1.0D, layer.scaleX / 2.0D);
        layer.scaleY = Math.max(1.0D, layer.scaleY / 2.0D);
        layer.scaleZ = Math.max(1.0D, layer.scaleZ / 2.0D);
        layer.multiplier /= 2.0D;
        layer.offset = 0.0D;
        layers.add(layer);
        selectedLayer = layers.size() - 1;
        CloudRenderer.fieldChanged();
        dirty = true;
    }

    private void removeLayer() {
        Config.cloudType.noiseLayers.remove(selectedLayer);
        CloudRenderer.fieldChanged();
        dirty = true;
    }

    private ButtonWidget<?> button(String label, Runnable action) {
        return button(label, LAYER_BUTTON_SIZE, action);
    }

    private ButtonWidget<?> button(String label, int width, Runnable action) {
        return new ButtonWidget<>().size(width, 14).overlay(IKey.str(label)).onMousePressed(mouseButton -> {
            status = null;
            action.run();
            if (dirty) {
                save();
            }
            open();
            return true;
        });
    }

    private void addFadeRow(ModularPanel panel, String label, DoubleSupplier getter, DoubleConsumer setter) {
        addRow(
                panel,
                label,
                doubleField(getter, typeChanged(setter), NoiseLayer.MIN_FADE, NoiseLayer.MAX_FADE),
                slider(NoiseLayer.MIN_FADE, SLIDER_MAX_FADE, getter, typeChanged(v -> setter.accept(round2(v)))));
    }

    private void addScaleRow(ModularPanel panel, String label, DoubleSupplier getter, DoubleConsumer setter) {
        addRow(
                panel,
                label,
                doubleField(getter, typeChanged(setter), NoiseLayer.MIN_SCALE, NoiseLayer.MAX_SCALE),
                slider(SLIDER_MIN_SCALE, SLIDER_MAX_SCALE, getter, typeChanged(v -> setter.accept(round2(v)))));
    }

    /** Wraps a cloud type setter so the field is regenerated and the config saved after the change. */
    private DoubleConsumer typeChanged(DoubleConsumer setter) {
        return v -> {
            setter.accept(v);
            CloudRenderer.fieldChanged();
            dirty = true;
        };
    }

    /** Ticks between noise snapshots; the snapshots start over, since they are spaced by it. */
    private void setInterpolationTicks(double ticks) {
        Config.interpolationTicks = (int) Math.round(ticks);
        CloudRenderer.fieldChanged();
        dirty = true;
    }

    /**
     * How far the clouds reach from the camera in voxels, whatever the LOD size; applied at most twice a second (see
     * {@link #pendingLodSize}).
     */
    private void setRenderDistance(double voxels) {
        pendingRenderDistance = (int) Math.round(voxels);
    }

    /** Width in voxels of the blend band between neighbouring LOD levels; remeshes (and generates what it uncovers). */
    private void setLodBlend(double voxels) {
        Config.lodBlend = voxels;
        CloudRenderer.meshChanged();
        dirty = true;
    }

    /** Fade width in voxels inside the render distance; only remeshes. */
    private void setDistanceFade(double voxels) {
        Config.distanceFade = voxels;
        CloudRenderer.meshChanged();
        dirty = true;
    }

    /** Chunks per side of each LOD level; applied at most twice a second (see {@link #pendingLodSize}). */
    private void setLodSize(double chunks) {
        pendingLodSize = (int) Math.round(chunks);
    }

    /**
     * Size of the cloud region in voxels; the levels pick it up on the next frame (more or fewer levels are created
     * when the coarsest no longer fits).
     */
    private void setRegionSize(double sizeX, double sizeZ) {
        Config.regionSizeX = (int) Math.round(sizeX);
        Config.regionSizeZ = (int) Math.round(sizeZ);
        dirty = true;
    }

    /** Fade width in voxels inside the region's edge; global, regenerates the field. */
    private void setDropOff(double dropOff) {
        Config.dropOff = dropOff;
        CloudRenderer.fieldChanged();
        dirty = true;
    }

    private void setSoftness(double softness) {
        Config.softness = softness;
        CloudRenderer.fieldChanged();
        dirty = true;
    }

    private void setHeight(double height) {
        // Only moves the field, so it needs no regeneration.
        Config.cloudHeight = height;
        dirty = true;
    }

    @Override
    public void onUpdate() {
        super.onUpdate();
        long now = System.currentTimeMillis();
        if (now - lastLevelsMs >= LEVELS_INTERVAL_MS && applyLevelSettings()) {
            lastLevelsMs = now;
        }
        if (dirty && now - lastSaveMs >= SAVE_INTERVAL_MS) {
            save();
            lastSaveMs = now;
        }
    }

    @Override
    public void onClose() {
        super.onClose();
        applyLevelSettings();
        if (dirty) {
            save();
        }
    }

    /**
     * Hands the LOD size and the render distance to the renderer, which recreates the levels on the next frame.
     *
     * @return whether one changed
     */
    private boolean applyLevelSettings() {
        if (pendingLodSize == Config.lodSize && pendingRenderDistance == Config.renderDistance) {
            return false;
        }
        Config.lodSize = pendingLodSize;
        Config.renderDistance = pendingRenderDistance;
        dirty = true;
        return true;
    }

    private void save() {
        dirty = false;
        Config.save();
    }

    /** One setting row: label, text field for exact values, slider for quick testing. Both edit the same value. */
    private void addRow(ModularPanel panel, String label, TextFieldWidget field, SliderWidget slider) {
        int top = FIRST_ROW + rows++ * ROW_HEIGHT;
        panel.child(IKey.str(label).asWidget().top(top + 4).left(7));
        panel.child(field.top(top).left(52).size(44, 14));
        panel.child(slider.top(top).left(100).size(113, 14));
    }

    /** Rounds slider values to two decimals so the linked text field stays short. */
    private static double round2(double v) {
        return Math.round(v * 100.0D) / 100.0D;
    }

    private static SliderWidget slider(double min, double max, DoubleSupplier getter, DoubleConsumer setter) {
        return new SliderWidget().bounds(min, max).value(new DoubleValue.Dynamic(getter, setter));
    }

    private static TextFieldWidget doubleField(DoubleSupplier getter, DoubleConsumer setter, double min, double max) {
        LiveField field = new LiveField(text -> {
            double v = Double.parseDouble(text);
            if (!(v >= min && v <= max)) return false;
            if (v != getter.getAsDouble()) setter.accept(v);
            return true;
        });
        field.setNumbersDouble(v -> Math.max(min, Math.min(max, v)));
        field.value(new DoubleValue.Dynamic(getter, setter));
        return field;
    }

    /**
     * Text field that applies its value on every edit. MUI2's text field normally only writes its value when it
     * loses focus or Enter is pressed, so while focused this hands the text to {@code apply} each update. Text that
     * does not parse or is out of range (e.g. partial input such as "" or "1.") keeps the last valid value.
     */
    private static final class LiveField extends TextFieldWidget {

        private final Predicate<String> apply;

        LiveField(Predicate<String> apply) {
            this.apply = apply;
        }

        @Override
        public void onUpdate() {
            super.onUpdate();
            if (!isFocused()) {
                return;
            }
            try {
                apply.test(getText().trim());
            } catch (NumberFormatException ignored) {
                // Partial input: keep the last valid value.
            }
        }
    }
}
