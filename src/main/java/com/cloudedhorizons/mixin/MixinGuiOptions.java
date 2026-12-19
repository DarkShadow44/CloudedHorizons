package com.cloudedhorizons.mixin;

import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiOptions;
import net.minecraft.client.gui.GuiScreen;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.cloudedhorizons.client.CloudConfigScreen;

/**
 * Adds a button to the options screen that opens the Clouded Horizons config. It sits right of the first row, mirroring
 * Distant Horizons' button on the left (x = width / 2 - 180, id 99), so both fit.
 */
@Mixin(GuiOptions.class)
public abstract class MixinGuiOptions extends GuiScreen {

    /** Not used by vanilla (option ordinals, 100..107, 200, 8675309) or Distant Horizons (99). */
    @Unique
    private static final int cloudedhorizons$BUTTON_ID = 0xC10D5;

    @SuppressWarnings("unchecked")
    @Inject(method = "initGui", at = @At("TAIL"))
    private void cloudedhorizons$addButton(CallbackInfo ci) {
        buttonList.add(new GuiButton(cloudedhorizons$BUTTON_ID, width / 2 + 160, height / 6 - 12, 20, 20, "CH"));
    }

    @Inject(method = "actionPerformed", at = @At("HEAD"), cancellable = true)
    private void cloudedhorizons$openConfig(GuiButton button, CallbackInfo ci) {
        if (button.id == cloudedhorizons$BUTTON_ID) {
            CloudConfigScreen.open();
            ci.cancel();
        }
    }
}
