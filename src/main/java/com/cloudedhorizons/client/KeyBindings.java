package com.cloudedhorizons.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.settings.KeyBinding;

import org.lwjgl.input.Keyboard;

import cpw.mods.fml.client.registry.ClientRegistry;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.InputEvent;

/** Client key bindings. They appear in the vanilla Controls menu, where they can be bound. */
public final class KeyBindings {

    /** Unbound by default; the config is also reachable from the options screen. */
    public static final KeyBinding OPEN_CONFIG = new KeyBinding(
            "key.cloudedhorizons.config",
            Keyboard.KEY_NONE,
            "key.categories.cloudedhorizons");

    private KeyBindings() {}

    public static void register() {
        ClientRegistry.registerKeyBinding(OPEN_CONFIG);
        FMLCommonHandler.instance().bus().register(new KeyBindings());
    }

    @SubscribeEvent
    public void onKeyInput(InputEvent.KeyInputEvent event) {
        if (OPEN_CONFIG.isPressed() && Minecraft.getMinecraft().currentScreen == null) {
            CloudConfigScreen.open();
        }
    }
}
