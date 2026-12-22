package com.cloudedhorizons.client;

import java.nio.FloatBuffer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.ScaledResolution;
import net.minecraft.client.renderer.GLAllocation;

import org.lwjgl.opengl.GL11;

import com.cleanroommc.modularui.api.UpOrDown;
import com.cleanroommc.modularui.api.widget.Interactable;
import com.cleanroommc.modularui.screen.viewport.ModularGuiContext;
import com.cleanroommc.modularui.theme.WidgetThemeEntry;
import com.cleanroommc.modularui.widget.Widget;

/**
 * Preview of the clouds in the config screen (see {@link CloudRenderer#renderPreview}). Drag to orbit the cloud
 * region's centre, scroll to zoom.
 */
public final class CloudPreviewWidget extends Widget<CloudPreviewWidget> implements Interactable {

    /** Degrees per GUI pixel dragged. */
    private static final float DRAG_SPEED = 0.5F;
    /** Distance factor per scroll step. */
    private static final float ZOOM_STEP = 1.2F;
    /** Camera distance limits in blocks; the largest cloud region is 65536 blocks wide. */
    private static final float MIN_DISTANCE = 64.0F;
    private static final float MAX_DISTANCE = 65536.0F;

    /** The camera; kept when the screen is reopened (it reopens after every button press). */
    private static float yaw = 45.0F;
    private static float pitch = 30.0F;
    private static float distance = 4096.0F;

    private static final FloatBuffer MODELVIEW = GLAllocation.createDirectFloatBuffer(16);

    private boolean grabbed;
    private int lastMouseX;
    private int lastMouseY;

    @Override
    public void draw(ModularGuiContext context, WidgetThemeEntry<?> widgetTheme) {
        // The GUI's transform puts the widget's top left at the origin; its translation is the absolute position in GUI
        // pixels, and the scale factor turns those into framebuffer pixels (GL's origin is the bottom left).
        GL11.glGetFloatv(GL11.GL_MODELVIEW_MATRIX, MODELVIEW);
        Minecraft mc = Minecraft.getMinecraft();
        float scale = new ScaledResolution(mc, mc.displayWidth, mc.displayHeight).getScaleFactor() * MODELVIEW.get(0);
        int x = Math.round(MODELVIEW.get(12) * scale);
        int top = Math.round(MODELVIEW.get(13) * scale);
        int width = Math.round(getArea().width * scale);
        int height = Math.round(getArea().height * scale);
        if (width > 0 && height > 0) {
            CloudRenderer.renderPreview(x, mc.displayHeight - top - height, width, height, yaw, pitch, distance);
        }
    }

    @Override
    public boolean onMouseScroll(UpOrDown scrollDirection, int amount) {
        if (scrollDirection.isUp()) {
            distance = Math.max(MIN_DISTANCE, distance / ZOOM_STEP);
        } else {
            distance = Math.min(MAX_DISTANCE, distance * ZOOM_STEP);
        }
        return true;
    }

    @Override
    public Result onMousePressed(int mouseButton) {
        grabbed = true;
        lastMouseX = getContext().getAbsMouseX();
        lastMouseY = getContext().getAbsMouseY();
        return Result.SUCCESS;
    }

    @Override
    public void onMouseDrag(int mouseButton, long timeSinceClick) {
        if (!grabbed) {
            return;
        }
        int mouseX = getContext().getAbsMouseX();
        int mouseY = getContext().getAbsMouseY();
        yaw += (mouseX - lastMouseX) * DRAG_SPEED;
        pitch = Math.max(-90.0F, Math.min(90.0F, pitch + (mouseY - lastMouseY) * DRAG_SPEED));
        lastMouseX = mouseX;
        lastMouseY = mouseY;
    }

    @Override
    public boolean onMouseRelease(int mouseButton) {
        grabbed = false;
        return true;
    }
}
