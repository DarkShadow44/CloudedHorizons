package com.cloudedhorizons.client;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import java.util.function.Predicate;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;

import org.lwjgl.input.Keyboard;

import com.cleanroommc.modularui.api.IPanelHandler;
import com.cleanroommc.modularui.api.drawable.IDrawable;
import com.cleanroommc.modularui.api.drawable.IKey;
import com.cleanroommc.modularui.api.widget.Interactable;
import com.cleanroommc.modularui.drawable.DynamicDrawable;
import com.cleanroommc.modularui.drawable.GuiTextures;
import com.cleanroommc.modularui.factory.ClientGUI;
import com.cleanroommc.modularui.screen.CustomModularScreen;
import com.cleanroommc.modularui.screen.ModularPanel;
import com.cleanroommc.modularui.screen.viewport.ModularGuiContext;
import com.cleanroommc.modularui.utils.Alignment;
import com.cleanroommc.modularui.theme.WidgetThemeEntry;
import com.cleanroommc.modularui.value.DoubleValue;
import com.cleanroommc.modularui.value.StringValue;
import com.cleanroommc.modularui.widget.ParentWidget;
import com.cleanroommc.modularui.widget.Widget;
import com.cleanroommc.modularui.widgets.ButtonWidget;
import com.cleanroommc.modularui.widgets.Dialog;
import com.cleanroommc.modularui.widgets.DropDownMenu;
import com.cleanroommc.modularui.widgets.SliderWidget;
import com.cleanroommc.modularui.widgets.textfield.TextFieldWidget;

import com.cloudedhorizons.CloudType;
import com.cloudedhorizons.CloudTypes;
import com.cloudedhorizons.CloudedHorizons;
import com.cloudedhorizons.Config;
import com.cloudedhorizons.NoiseLayer;

/**
 * Clouded Horizons settings (ModularUI2), opened from the options screen, fullscreen: the cloud type on the left (which
 * type the clouds use, its noise layers, import and export), the global settings on the right (grouped into base,
 * expert and debug), and a preview of the clouds in between ({@link CloudPreviewWidget}). Every change applies to the
 * clouds right away. Global settings are written to the config file at most once per second, and when the screen
 * closes. Cloud type changes, including its name, are a draft until "Save"; "Reset" throws them away, and closing the
 * screen with unsaved changes asks first. While there are unsaved changes, the type cannot be switched, added or
 * deleted. Built-in types cannot be changed, only copied with "New".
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
    /** Width of each settings column (cloud type left, global settings right); the preview fills the space between. */
    private static final int SETTINGS_WIDTH = 240;
    /** A row: the label at the left edge, then the text field, then the slider up to the right edge. */
    private static final int LABEL_LEFT = 7;
    private static final int FIELD_LEFT = 68;
    private static final int FIELD_WIDTH = 44;
    private static final int SLIDER_LEFT = FIELD_LEFT + FIELD_WIDTH + 4;
    private static final int SLIDER_WIDTH = SETTINGS_WIDTH - SLIDER_LEFT - 7;
    private static final int CONTROL_HEIGHT = 14;
    /** Colour of the line behind each slider (ARGB). */
    private static final int SLIDER_TRACK_COLOUR = 0xFF555555;
    /** Text colour of a button that cannot be used right now (ARGB). */
    private static final int DISABLED_TEXT_COLOUR = 0xFF808080;
    private static final int PREVIEW_MARGIN = 4;
    /** Distance of the import and export buttons from the bottom of the screen. */
    private static final int BOTTOM_MARGIN = 6;
    private static final int LAYER_BUTTON_SIZE = 16;
    private static final int FILE_BUTTON_WIDTH = 40;
    private static final int PROMPT_WIDTH = 200;
    private static final int PROMPT_BUTTON_WIDTH = 46;
    /** Width of a button in place of a text field and slider (the noise and centre switches). */
    private static final int NOISE_BUTTON_WIDTH = SETTINGS_WIDTH - FIELD_LEFT - 7;
    /** The type dropdown and the name field reach the column's right edge; below them a row of four buttons. */
    private static final int TYPE_MENU_WIDTH = SETTINGS_WIDTH - 2 * LABEL_LEFT;
    private static final int TYPE_BUTTON_WIDTH = (TYPE_MENU_WIDTH - 3 * 2) / 4;
    /** Space between the type and name rows and the type's settings below them. */
    private static final int TYPE_SETTINGS_GAP = 8;

    /** Minimum time between config writes, so a dragged slider does not rewrite the file every frame. */
    private static final long SAVE_INTERVAL_MS = 1000L;
    /** Minimum time between LOD size and render distance changes, since each one recreates all levels. */
    private static final long LEVELS_INTERVAL_MS = 500L;

    /** Selected noise layer; kept when the screen is reopened. */
    private static int selectedLayer;
    /** Result of the last import or export, shown in the bottom row; cleared by the next button press. */
    private static String status;
    /**
     * Whether {@link Config#cloudType}, the draft, has changes that are not saved in {@link CloudTypes}. Static, so the
     * draft outlives the screen (it is reopened after each button press, and may close without the prompt, e.g. on a
     * disconnect).
     */
    private static boolean typeEdited;
    /** The name (id) in the name field: renames the type on "Save". Part of the draft, so static as well. */
    private static String draftName;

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
    /** Asks to save or discard unsaved cloud type changes before the screen closes. */
    private IPanelHandler closePrompt;
    private IPanelHandler newPrompt;
    private IPanelHandler deletePrompt;
    /**
     * Reopen the screen on the next update. Choices in the type dropdown and the prompts' buttons are handled while
     * their widget still processes the click; reopening the screen right there could lose the GUI, or the new screen.
     */
    private boolean reopen;
    /**
     * This screen has asked for its successor. MUI2 opens it only on the next client tick, so until then clicks still
     * reach this screen, whose buttons are stale: a second quick "-" removed a layer past the end, or the last one.
     */
    private boolean reopening;
    /** The type dropdown, closed by {@link #onUpdate} when the draft gets changes while it is open. */
    private TypeMenu typeMenu;
    /** What is wrong with the id typed into the new type prompt; empty if nothing. */
    private String newTypeError = "";

    private CloudConfigScreen() {
        super(CloudedHorizons.MOD_ID);
    }

    public static void open() {
        ClientGUI.open(new CloudConfigScreen());
    }

    @Override
    public ModularPanel buildUI(ModularGuiContext context) {
        List<NoiseLayer> layers = Config.cloudType.noiseLayers;
        selectedLayer = Math.max(0, Math.min(selectedLayer, layers.size() - 1));
        ModularPanel panel = ModularPanel.defaultPanel("cloud_config").full();
        // The cloud type on the left, the preview in the middle, the global settings on the right.
        Column type = new Column(new ParentWidget<>().width(SETTINGS_WIDTH).top(0).bottom(0).left(0));
        Column global = new Column(new ParentWidget<>().width(SETTINGS_WIDTH).top(0).bottom(0).right(0));
        panel.child(type.widget);
        panel.child(global.widget);
        panel.child(
                new CloudPreviewWidget().top(PREVIEW_MARGIN)
                        .left(SETTINGS_WIDTH)
                        .right(SETTINGS_WIDTH)
                        .bottom(PREVIEW_MARGIN));
        closePrompt = IPanelHandler.simple(panel, (parent, player) -> buildClosePrompt(), true);
        newPrompt = IPanelHandler.simple(panel, (parent, player) -> buildNewPrompt(), true);
        deletePrompt = IPanelHandler.simple(panel, (parent, player) -> buildDeletePrompt(), true);

        type.widget.child(IKey.str("Cloud Settings").asWidget().top(7).alignX(0.5F));
        if (!typeEdited) {
            draftName = Config.cloudTypeId;
        }
        // The dropdown is added last, so its open list is drawn over the rows below it.
        int typeRow = type.nextRow();
        addNameRow(type);
        addTypeButtonRow(type);
        type.gap(TYPE_SETTINGS_GAP);
        addTitle(type, "Cloud Type Settings");
        addRow(
                type,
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
        addRow(
                type,
                "Storminess",
                doubleField(
                        () -> Config.cloudType.storminess,
                        drawChanged(v -> Config.cloudType.storminess = v),
                        CloudType.MIN_STORMINESS,
                        CloudType.MAX_STORMINESS),
                slider(
                        CloudType.MIN_STORMINESS,
                        CloudType.MAX_STORMINESS,
                        () -> Config.cloudType.storminess,
                        drawChanged(v -> Config.cloudType.storminess = round2(v))));
        addLayerBar(type, layers.size());
        NoiseLayer layer = layers.get(selectedLayer);
        addScaleRow(type, "Scale X", () -> layer.scaleX, v -> layer.scaleX = v);
        addScaleRow(type, "Scale Y", () -> layer.scaleY, v -> layer.scaleY = v);
        addScaleRow(type, "Scale Z", () -> layer.scaleZ, v -> layer.scaleZ = v);
        addRow(
                type,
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
                type,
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
                type,
                "Bottom",
                doubleField(
                        () -> layer.bottom,
                        typeChanged(v -> layer.bottom = v),
                        NoiseLayer.MIN_BOTTOM,
                        NoiseLayer.MAX_BOTTOM),
                slider(0.0D, SLIDER_MAX_BAND, () -> layer.bottom, typeChanged(v -> layer.bottom = round2(v))));
        addRow(
                type,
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
        addFadeRow(type, "Fade bot", () -> layer.fadeBottom, v -> layer.fadeBottom = v);
        addFadeRow(type, "Fade top", () -> layer.fadeTop, v -> layer.fadeTop = v);
        // Import and export at the bottom, the result of the last one just above them.
        type.widget.child(
                guardedButton("Import", FILE_BUTTON_WIDTH, CloudConfigScreen::editable, this::importType, true)
                        .bottom(BOTTOM_MARGIN)
                        .left(LABEL_LEFT));
        type.widget.child(
                button("Export", FILE_BUTTON_WIDTH, () -> status = CloudTypeFiles.exportToFile())
                        .bottom(BOTTOM_MARGIN)
                        .left(LABEL_LEFT + FILE_BUTTON_WIDTH + 2));
        String message = status;
        if (message == null && !editable()) {
            message = "Built-in type: copy it with New to edit";
        }
        if (message != null) {
            type.widget.child(
                    IKey.str(message).asWidget().bottom(BOTTOM_MARGIN + CONTROL_HEIGHT + 4).left(LABEL_LEFT));
        }
        type.widget.child(typeMenu().top(typeRow).left(LABEL_LEFT).size(TYPE_MENU_WIDTH, CONTROL_HEIGHT));

        global.widget.child(IKey.str("Global Settings").asWidget().top(7).alignX(0.5F));
        addHeader(global, "Base");
        addRow(
                global,
                "Cloud Y",
                doubleField(() -> Config.cloudHeight, this::setHeight, MIN_HEIGHT, MAX_HEIGHT),
                slider(SLIDER_MIN_HEIGHT, SLIDER_MAX_HEIGHT, () -> Config.cloudHeight, v -> setHeight(Math.round(v))));
        addRow(
                global,
                "Softness",
                doubleField(() -> Config.softness, this::setSoftness, MIN_SOFTNESS, MAX_SOFTNESS),
                slider(MIN_SOFTNESS, SLIDER_MAX_SOFTNESS, () -> Config.softness, v -> setSoftness(round2(v))));
        addRow(
                global,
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
        addHeader(global, "Expert");
        addRow(
                global,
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
                global,
                "Mesh skip",
                doubleField(
                        () -> Config.ticksBetweenMeshes,
                        this::setTicksBetweenMeshes,
                        Config.MIN_TICKS_BETWEEN_MESHES,
                        Config.MAX_TICKS_BETWEEN_MESHES),
                slider(
                        Config.MIN_TICKS_BETWEEN_MESHES,
                        Config.MAX_TICKS_BETWEEN_MESHES,
                        () -> Config.ticksBetweenMeshes,
                        this::setTicksBetweenMeshes));
        addRow(
                global,
                "LOD size",
                doubleField(() -> pendingLodSize, this::setLodSize, Config.MIN_LOD_SIZE, Config.MAX_LOD_SIZE),
                slider(Config.MIN_LOD_SIZE, Config.MAX_LOD_SIZE, () -> pendingLodSize, this::setLodSize));
        addRow(
                global,
                "LOD blend",
                doubleField(() -> Config.lodBlend, this::setLodBlend, Config.MIN_LOD_BLEND, Config.MAX_LOD_BLEND),
                slider(
                        Config.MIN_LOD_BLEND,
                        SLIDER_MAX_LOD_BLEND,
                        () -> Config.lodBlend,
                        v -> setLodBlend(Math.round(v))));
        addRow(
                global,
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
                global,
                "Drop-off",
                doubleField(() -> Config.dropOff, this::setDropOff, Config.MIN_DROP_OFF, Config.MAX_DROP_OFF),
                slider(Config.MIN_DROP_OFF, SLIDER_MAX_DROP_OFF, () -> Config.dropOff, v -> setDropOff(Math.round(v))));
        addHeader(global, "Debug");
        addRow(
                global,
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
                global,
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
                global,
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
        addCentreRow(global);
        addCullingRow(global);
        addHalfResolutionRow(global);
        addOcclusionRow(global);
        return panel;
    }

    /** A group title in a column, on a row of its own. */
    private static void addHeader(Column column, String title) {
        int top = column.nextRow();
        column.widget.child(IKey.str(title).asWidget().top(top + 4).left(LABEL_LEFT));
    }

    /** A title in the middle of a column, on a row of its own. */
    private static void addTitle(Column column, String title) {
        int top = column.nextRow();
        column.widget.child(IKey.str(title).asWidget().top(top + 4).alignX(0.5F));
    }

    /**
     * Row of layer buttons: one per layer (selects it), "+" adds a layer, "-" removes the selected one. The screen is
     * reopened after each button press, since its rows show the selected layer.
     */
    private void addLayerBar(Column column, int layerCount) {
        int top = column.nextRow();
        column.widget.child(IKey.str("Layer").asWidget().top(top + 4).left(LABEL_LEFT));
        int left = FIELD_LEFT;
        for (int i = 0; i < layerCount; i++) {
            int index = i;
            String label = index == selectedLayer ? "[" + (index + 1) + "]" : String.valueOf(index + 1);
            column.widget.child(button(label, () -> selectedLayer = index).top(top).left(left));
            left += LAYER_BUTTON_SIZE + 2;
        }
        if (layerCount < CloudType.MAX_NOISE_LAYERS) {
            column.widget.child(
                    guardedButton("+", LAYER_BUTTON_SIZE, CloudConfigScreen::editable, this::addLayer, true).top(top)
                            .left(left));
            left += LAYER_BUTTON_SIZE + 2;
        }
        if (layerCount > 1) {
            column.widget.child(
                    guardedButton("-", LAYER_BUTTON_SIZE, CloudConfigScreen::editable, this::removeLayer, true).top(top)
                            .left(left));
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
        typeEdited = true;
    }

    private void removeLayer() {
        Config.cloudType.noiseLayers.remove(selectedLayer);
        CloudRenderer.fieldChanged();
        typeEdited = true;
    }

    /** Replaces the draft with a cloud type from a file; it stays unsaved until "Save". */
    private void importType() {
        CloudType before = Config.cloudType;
        status = CloudTypeFiles.importFromFile();
        if (Config.cloudType != before) {
            typeEdited = true;
        }
    }

    /**
     * Writes the draft to the type's file. A changed name renames the type: the draft is saved under the new name,
     * the old file deleted.
     *
     * @return whether it was written
     */
    private boolean saveType() {
        String id = Config.cloudTypeId;
        String name = draftName.trim();
        if (name.equals(id)) {
            if (!Config.saveCloudType()) {
                status = "Save failed, see the log";
                return false;
            }
        } else {
            if (!CloudTypes.isValidId(name)) {
                status = "Name: only a-z, 0-9, _ and -, up to 32";
                return false;
            }
            if (CloudTypes.exists(name)) {
                status = name + " exists already";
                return false;
            }
            if (!CloudTypes.save(name, Config.cloudType)) {
                status = "Save failed, see the log";
                return false;
            }
            if (!CloudTypes.delete(id)) {
                CloudedHorizons.LOG.warn("Renamed cloud type " + id + " to " + name + ", but the old file is left");
            }
            Config.selectCloudType(name);
            dirty = true;
        }
        typeEdited = false;
        status = "Saved " + name;
        return true;
    }

    /** Throws the draft away, including a changed name: back to the saved cloud type. */
    private void resetType() {
        Config.selectCloudType(Config.cloudTypeId);
        CloudRenderer.fieldChanged();
        typeEdited = false;
    }

    /**
     * The name row: the type's name (its id) in a text field up to the right edge. A new name applies on "Save".
     * Built-in types cannot be renamed.
     */
    private void addNameRow(Column column) {
        int top = column.nextRow();
        column.widget.child(IKey.str("Name").asWidget().top(top + 4).left(LABEL_LEFT));
        LiveField name = new LiveField(text -> {
            if (!editable()) {
                return false;
            }
            if (!text.equals(draftName)) {
                draftName = text;
                typeEdited = true;
            }
            return true;
        });
        name.value(new StringValue.Dynamic(() -> draftName, text -> {
            if (editable() && !text.equals(draftName)) {
                draftName = text;
                typeEdited = true;
            }
        }));
        column.widget.child(name.top(top).left(FIELD_LEFT).size(NOISE_BUTTON_WIDTH, CONTROL_HEIGHT));
    }

    /** Makes the clouds use another saved type, and edits it. */
    private void selectType(String id) {
        Config.selectCloudType(id);
        CloudRenderer.fieldChanged();
        selectedLayer = 0;
        dirty = true;
    }

    /** Whether the selected type can be changed: built-in types can only be copied. */
    private static boolean editable() {
        return !CloudTypes.isBuiltIn(Config.cloudTypeId);
    }

    /**
     * The row below the type and its name: "New" (a copy of the type under a new id), "Delete" (not for built-in
     * types), "Save" and "Reset" (throws the unsaved changes away). Each is grey while it cannot be used: "New" and
     * "Delete" while there are unsaved changes, "Save" and "Reset" while there are none.
     */
    private void addTypeButtonRow(Column column) {
        int top = column.nextRow();
        int left = LABEL_LEFT;
        column.widget.child(guardedButton("New", TYPE_BUTTON_WIDTH, () -> !typeEdited, () -> {
            newTypeError = "";
            newPrompt.openPanel();
        }, false).top(top).left(left));
        left += TYPE_BUTTON_WIDTH + 2;
        column.widget.child(
                guardedButton(
                        "Delete",
                        TYPE_BUTTON_WIDTH,
                        () -> !typeEdited && editable(),
                        deletePrompt::openPanel,
                        false).top(top).left(left));
        left += TYPE_BUTTON_WIDTH + 2;
        column.widget.child(
                guardedButton("Save", TYPE_BUTTON_WIDTH, () -> typeEdited, this::saveType, true).top(top).left(left));
        left += TYPE_BUTTON_WIDTH + 2;
        column.widget.child(
                guardedButton("Reset", TYPE_BUTTON_WIDTH, () -> typeEdited, this::resetType, true).top(top).left(left));
    }

    /** Dropdown of all types; picks the type the clouds use. Locked and grey while the draft has unsaved changes. */
    private TypeMenu typeMenu() {
        TypeMenu menu = new TypeMenu();
        typeMenu = menu;
        // Before the choices: set afterwards, each choice would get the background too, which looks broken (the
        // choices are shifted right inside the list). This way only the box and the list have it, as in LittleTiles.
        menu.background(GuiTextures.BUTTON_CLEAN);
        List<String> ids = CloudTypes.ids();
        for (String id : ids) {
            IDrawable usable = IKey.str(id).alignment(Alignment.CenterLeft);
            IDrawable unusable = IKey.str(id).alignment(Alignment.CenterLeft).color(DISABLED_TEXT_COLOUR);
            menu.addChoice(m -> {
                menu.open = false;
                if (!id.equals(Config.cloudTypeId)) {
                    status = null;
                    selectType(id);
                    reopen = true;
                }
            }, new DynamicDrawable(() -> typeEdited ? unusable : usable));
        }
        menu.setSelectedIndex(ids.indexOf(Config.cloudTypeId));
        // MUI2's dropdown list cannot scroll: entries past the maximum are cut off, so all are shown.
        menu.setMaxItemsToDisplay(ids.size());
        return menu;
    }

    /** Asks for the id of a new type, a copy of the selected one, which is saved right away and selected. */
    private Dialog<Void> buildNewPrompt() {
        TextFieldWidget name = new TextFieldWidget();
        Dialog<Void> dialog = new Dialog<Void>("cloud_new_prompt") {

            @Override
            public boolean onKeyPressed(char typedChar, int keyCode) {
                if (keyCode == Keyboard.KEY_RETURN || keyCode == Keyboard.KEY_NUMPADENTER) {
                    createType(this, name.getText().trim());
                    return true;
                }
                return super.onKeyPressed(typedChar, keyCode);
            }
        };
        dialog.size(PROMPT_WIDTH, 72);
        String title = "New cloud type, a copy of " + Config.cloudTypeId;
        dialog.child(IKey.str(title).asWidget().top(LABEL_LEFT).left(LABEL_LEFT));
        dialog.child(name.top(LABEL_LEFT + 13).left(LABEL_LEFT).right(LABEL_LEFT).height(CONTROL_HEIGHT));
        dialog.child(IKey.dynamic(() -> newTypeError).asWidget().top(LABEL_LEFT + 31).left(LABEL_LEFT));
        dialog.child(promptButton("Create", () -> createType(dialog, name.getText().trim())).left(LABEL_LEFT));
        dialog.child(promptButton("Back", dialog::closeIfOpen).left(LABEL_LEFT + PROMPT_BUTTON_WIDTH + 2));
        return dialog;
    }

    private void createType(Dialog<Void> dialog, String id) {
        if (!CloudTypes.isValidId(id)) {
            newTypeError = "Only a-z, 0-9, _ and -, up to 32";
            return;
        }
        if (CloudTypes.exists(id)) {
            newTypeError = id + " exists already";
            return;
        }
        if (!CloudTypes.save(id, CloudTypes.get(Config.cloudTypeId))) {
            newTypeError = "Could not write the file";
            return;
        }
        status = "Created " + id;
        selectType(id);
        dialog.closeIfOpen();
        reopen = true;
    }

    /** Asks before deleting the selected type and its file; the clouds then switch to the default type. */
    private Dialog<Void> buildDeletePrompt() {
        String id = Config.cloudTypeId;
        Dialog<Void> dialog = new Dialog<>("cloud_delete_prompt");
        dialog.size(PROMPT_WIDTH, 48);
        dialog.child(IKey.str("Delete the cloud type " + id + "?").asWidget().top(LABEL_LEFT).left(LABEL_LEFT));
        dialog.child(promptButton("Delete", () -> {
            if (CloudTypes.delete(id)) {
                status = "Deleted " + id;
                selectType(CloudTypes.DEFAULT_ID);
            } else {
                status = "Could not delete " + id + ", see the log";
            }
            dialog.closeIfOpen();
            reopen = true;
        }).left(LABEL_LEFT));
        dialog.child(promptButton("Back", dialog::closeIfOpen).left(LABEL_LEFT + PROMPT_BUTTON_WIDTH + 2));
        return dialog;
    }

    /** Save, discard or go back to editing; save and discard then close the screen. */
    private Dialog<Void> buildClosePrompt() {
        Dialog<Void> dialog = new Dialog<>("cloud_close_prompt");
        dialog.size(PROMPT_WIDTH, 48);
        dialog.child(IKey.str("Unsaved cloud settings").asWidget().top(LABEL_LEFT).alignX(0.5F));
        dialog.child(promptButton("Save", () -> {
            // A failed save keeps the screen open, with the message.
            if (saveType()) {
                close();
            } else {
                dialog.closeIfOpen();
                reopen = true;
            }
        }).left(LABEL_LEFT));
        dialog.child(promptButton("Discard", () -> {
            resetType();
            close();
        }).left(LABEL_LEFT + PROMPT_BUTTON_WIDTH + 2));
        dialog.child(promptButton("Back", dialog::closeIfOpen).left(LABEL_LEFT + 2 * (PROMPT_BUTTON_WIDTH + 2)));
        return dialog;
    }

    /** A button of a prompt; unlike {@link #button}, it does not reopen the screen. */
    private static ButtonWidget<?> promptButton(String label, Runnable action) {
        return new ButtonWidget<>().size(PROMPT_BUTTON_WIDTH, CONTROL_HEIGHT)
                .bottom(LABEL_LEFT)
                .overlay(IKey.str(label))
                .onMousePressed(mouseButton -> {
                    action.run();
                    return true;
                });
    }

    /**
     * Escape and the inventory key would close the screen. While a prompt is open, they close only the prompt. With
     * unsaved cloud type changes, they open the close prompt instead. Keys a widget takes (e.g. Escape in a text field)
     * are left to it.
     */
    @Override
    public boolean onKeyPressed(char typedChar, int keyCode) {
        if (super.onKeyPressed(typedChar, keyCode)) {
            return true;
        }
        boolean closeKey = keyCode == Keyboard.KEY_ESCAPE
                || keyCode == Minecraft.getMinecraft().gameSettings.keyBindInventory.getKeyCode();
        if (!closeKey) {
            return false;
        }
        ModularPanel top = getPanelManager().getTopMostPanel();
        if (!top.isMainPanel()) {
            top.closeIfOpen();
            return true;
        }
        if (!typeEdited) {
            return false;
        }
        closePrompt.openPanel();
        return true;
    }

    private ButtonWidget<?> button(String label, Runnable action) {
        return button(label, LAYER_BUTTON_SIZE, action);
    }

    /**
     * A button that is always shown, but grey and without effect while {@code usable} is false. Otherwise like
     * {@link #button}; {@code reopen} false leaves the screen as it is (for buttons that open a prompt).
     */
    private ButtonWidget<?> guardedButton(
            String label, int width, BooleanSupplier usable, Runnable action, boolean reopen) {
        IKey usableText = IKey.str(label);
        IDrawable unusableText = IKey.str(label).color(DISABLED_TEXT_COLOUR);
        return new ButtonWidget<>().size(width, CONTROL_HEIGHT)
                .overlay(new DynamicDrawable(() -> usable.getAsBoolean() ? usableText : unusableText))
                .onMousePressed(mouseButton -> {
                    if (reopening || !usable.getAsBoolean()) {
                        return true;
                    }
                    if (!reopen) {
                        action.run();
                        return true;
                    }
                    status = null;
                    action.run();
                    if (dirty) {
                        save();
                    }
                    reopening = true;
                    open();
                    return true;
                });
    }

    private ButtonWidget<?> button(String label, int width, Runnable action) {
        return new ButtonWidget<>().size(width, 14).overlay(IKey.str(label)).onMousePressed(mouseButton -> {
            if (reopening) {
                return true;
            }
            status = null;
            action.run();
            if (dirty) {
                save();
            }
            reopening = true;
            open();
            return true;
        });
    }

    private void addFadeRow(Column column, String label, DoubleSupplier getter, DoubleConsumer setter) {
        addRow(
                column,
                label,
                doubleField(getter, typeChanged(setter), NoiseLayer.MIN_FADE, NoiseLayer.MAX_FADE),
                slider(NoiseLayer.MIN_FADE, SLIDER_MAX_FADE, getter, typeChanged(v -> setter.accept(round2(v)))));
    }

    private void addScaleRow(Column column, String label, DoubleSupplier getter, DoubleConsumer setter) {
        addRow(
                column,
                label,
                doubleField(getter, typeChanged(setter), NoiseLayer.MIN_SCALE, NoiseLayer.MAX_SCALE),
                slider(SLIDER_MIN_SCALE, SLIDER_MAX_SCALE, getter, typeChanged(v -> setter.accept(round2(v)))));
    }

    /**
     * Wraps a cloud type setter so the field is regenerated and the draft marked as changed. Does nothing for a
     * built-in type, so its fields and sliders stay at the saved values.
     */
    private DoubleConsumer typeChanged(DoubleConsumer setter) {
        return v -> {
            if (!editable()) {
                return;
            }
            setter.accept(v);
            CloudRenderer.fieldChanged();
            typeEdited = true;
        };
    }

    /**
     * Like {@link #typeChanged}, for a cloud type setting that only changes how the clouds are drawn (storminess):
     * marks the draft as changed without regenerating the field.
     */
    private DoubleConsumer drawChanged(DoubleConsumer setter) {
        return v -> {
            if (!editable()) {
                return;
            }
            setter.accept(v);
            typeEdited = true;
        };
    }

    /** Ticks left out between two remeshes while the clouds morph; takes effect from the next tick. */
    private void setTicksBetweenMeshes(double ticks) {
        Config.ticksBetweenMeshes = (int) Math.round(ticks);
        dirty = true;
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

    /** Fade width in voxels inside the render distance; remeshes, and the levels interpolate again (thinning). */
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
        if (reopen) {
            reopen = false;
            reopening = true;
            open();
            return;
        }
        // A change while the type dropdown is open closes it first; then it is locked.
        if (typeEdited && typeMenu != null) {
            typeMenu.close();
        }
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
    private void addRow(Column column, String label, TextFieldWidget field, SliderWidget slider) {
        int top = column.nextRow();
        column.widget.child(IKey.str(label).asWidget().top(top + 4).left(LABEL_LEFT));
        column.widget.child(field.top(top).left(FIELD_LEFT).size(FIELD_WIDTH, CONTROL_HEIGHT));
        // Behind the slider, so its handle sits on a visible track.
        column.widget.child(new SliderTrack().top(top).left(SLIDER_LEFT).size(SLIDER_WIDTH, CONTROL_HEIGHT));
        column.widget.child(slider.top(top).left(SLIDER_LEFT).size(SLIDER_WIDTH, CONTROL_HEIGHT));
    }

    /**
     * Debug switch: keeps the LOD levels centred on the world origin instead of following the camera
     * ({@link Config#lodCentreOrigin}), so their borders stand still.
     */
    private void addCentreRow(Column column) {
        int top = column.nextRow();
        column.widget.child(IKey.str("Centre").asWidget().top(top + 4).left(LABEL_LEFT));
        String label = Config.lodCentreOrigin ? "world origin" : "camera";
        column.widget.child(button(label, NOISE_BUTTON_WIDTH, () -> {
            Config.lodCentreOrigin = !Config.lodCentreOrigin;
            dirty = true;
        }).top(top).left(FIELD_LEFT));
    }

    /** Debug switch: frustum culling of the clouds ({@link Config#frustumCulling}), to compare with it off. */
    private void addCullingRow(Column column) {
        int top = column.nextRow();
        column.widget.child(IKey.str("Culling").asWidget().top(top + 4).left(LABEL_LEFT));
        String label = Config.frustumCulling ? "on" : "off";
        column.widget.child(button(label, NOISE_BUTTON_WIDTH, () -> {
            Config.frustumCulling = !Config.frustumCulling;
            dirty = true;
        }).top(top).left(FIELD_LEFT));
    }

    /** Debug switch: occlusion culling of the clouds ({@link Config#occlusionCulling}), to compare with it off. */
    private void addOcclusionRow(Column column) {
        int top = column.nextRow();
        column.widget.child(IKey.str("Occlusion").asWidget().top(top + 4).left(LABEL_LEFT));
        String label = Config.occlusionCulling ? "on" : "off";
        column.widget.child(button(label, NOISE_BUTTON_WIDTH, () -> {
            Config.occlusionCulling = !Config.occlusionCulling;
            dirty = true;
        }).top(top).left(FIELD_LEFT));
    }

    /**
     * Debug switch: the translucent faces at half resolution ({@link Config#halfResolutionTranslucent}), to compare
     * with full resolution.
     */
    private void addHalfResolutionRow(Column column) {
        int top = column.nextRow();
        column.widget.child(IKey.str("Translucent").asWidget().top(top + 4).left(LABEL_LEFT));
        String label = Config.halfResolutionTranslucent ? "half res" : "full res";
        column.widget.child(button(label, NOISE_BUTTON_WIDTH, () -> {
            Config.halfResolutionTranslucent = !Config.halfResolutionTranslucent;
            dirty = true;
        }).top(top).left(FIELD_LEFT));
    }

    /**
     * The type dropdown. It does not open while the draft has unsaved changes, but can always be closed. MUI2's
     * dropdown does not tell whether it is open, so this keeps track: a press on the box toggles it, a choice closes
     * it.
     */
    private static final class TypeMenu extends DropDownMenu {

        boolean open;

        @Override
        public Interactable.Result onMousePressed(int mouseButton) {
            if (typeEdited && !open) {
                return Interactable.Result.SUCCESS;
            }
            open = !open;
            return super.onMousePressed(mouseButton);
        }

        /** Closes the list if it is open. */
        void close() {
            if (open) {
                onMousePressed(0);
            }
        }
    }

    /** The track of a slider: a thin horizontal line through the middle of its area, drawn behind the slider. */
    private static final class SliderTrack extends Widget<SliderTrack> {

        @Override
        public void draw(ModularGuiContext context, WidgetThemeEntry<?> widgetTheme) {
            // The GUI's transform puts the widget's top left at the origin (see CloudPreviewWidget).
            int middle = getArea().height / 2;
            Gui.drawRect(0, middle - 1, getArea().width, middle + 1, SLIDER_TRACK_COLOUR);
        }
    }

    /** A column of setting rows: the widget the rows go into, and how many rows it has so far. */
    private static final class Column {

        final ParentWidget<?> widget;
        int rows;
        /** Extra space added between rows, in pixels. */
        int gaps;

        Column(ParentWidget<?> widget) {
            this.widget = widget;
        }

        /** The top of the next row in the column; counts the row. */
        int nextRow() {
            int top = FIRST_ROW + rows * ROW_HEIGHT + gaps;
            rows++;
            return top;
        }

        /** Leaves some space before the next row. */
        void gap(int pixels) {
            gaps += pixels;
        }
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
