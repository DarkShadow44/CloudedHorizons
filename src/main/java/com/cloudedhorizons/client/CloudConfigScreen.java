package com.cloudedhorizons.client;

import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import java.util.function.Predicate;

import com.cleanroommc.modularui.api.drawable.IKey;
import com.cleanroommc.modularui.factory.ClientGUI;
import com.cleanroommc.modularui.screen.CustomModularScreen;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.screen.viewport.ModularGuiContext;
import com.cleanroommc.modularui.value.DoubleValue;
import com.cleanroommc.modularui.widgets.SliderWidget;
import com.cleanroommc.modularui.widgets.textfield.TextFieldWidget;

import com.cloudedhorizons.CloudType;
import com.cloudedhorizons.CloudedHorizons;
import com.cloudedhorizons.Config;

/**
 * Global Clouded Horizons settings (ModularUI2), opened from the options screen. Every change applies to the clouds
 * right away and is written to the config file at most once per second, and when the screen closes.
 */
public final class CloudConfigScreen extends CustomModularScreen {

    /** Softness limits. The text field accepts more than the slider, which covers the useful range. */
    private static final double MIN_SOFTNESS = 0.0D;
    private static final double MAX_SOFTNESS = 1.0D;
    private static final double SLIDER_MAX_SOFTNESS = 0.5D;
    /** Cloud height limits in world Y. */
    private static final double MIN_HEIGHT = -64.0D;
    private static final double MAX_HEIGHT = 1024.0D;
    private static final double SLIDER_MIN_HEIGHT = 64.0D;
    private static final double SLIDER_MAX_HEIGHT = 320.0D;

    private static final int ROW_HEIGHT = 18;
    private static final int FIRST_ROW = 22;
    private static final int ROWS = 3;

    /** Minimum time between config writes, so a dragged slider does not rewrite the file every frame. */
    private static final long SAVE_INTERVAL_MS = 1000L;

    private boolean dirty;
    private long lastSaveMs;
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
        ModularPanel panel = ModularPanel.defaultPanel("cloud_config", 220, FIRST_ROW + ROWS * ROW_HEIGHT + 6);
        panel.child(IKey.str(CloudedHorizons.MOD_NAME).asWidget().top(7).left(7));
        addRow(
                panel,
                "Softness",
                doubleField(() -> Config.softness, this::setSoftness, MIN_SOFTNESS, MAX_SOFTNESS),
                slider(MIN_SOFTNESS, SLIDER_MAX_SOFTNESS, () -> Config.softness, v -> setSoftness(round2(v))));
        addRow(
                panel,
                "Height",
                doubleField(() -> Config.cloudHeight, this::setHeight, MIN_HEIGHT, MAX_HEIGHT),
                slider(SLIDER_MIN_HEIGHT, SLIDER_MAX_HEIGHT, () -> Config.cloudHeight, v -> setHeight(Math.round(v))));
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
        return panel;
    }

    /** Wraps a cloud type setter so the field is regenerated and the config saved after the change. */
    private DoubleConsumer typeChanged(DoubleConsumer setter) {
        return v -> {
            setter.accept(v);
            CloudRenderer.fieldChanged();
            dirty = true;
        };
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
        if (dirty && now - lastSaveMs >= SAVE_INTERVAL_MS) {
            save();
            lastSaveMs = now;
        }
    }

    @Override
    public void onClose() {
        super.onClose();
        if (dirty) {
            save();
        }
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
