package com.cloudedhorizons.mixin;

import net.minecraft.world.World;
import net.minecraft.world.storage.WorldInfo;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Turns off vanilla's global weather on the server: it never rains or thunders everywhere at once (weather is meant
 * to come from the clouds). Before vanilla's weather update, rain and thunder are switched off and their countdowns
 * are kept from running out, so vanilla never switches them on; vanilla then fades a running rain out as usual.
 * Also overrides {@code /weather} and {@code /toggledownfall}.
 */
@Mixin(World.class)
public abstract class MixinWorld {

    /** Kept on the countdowns to the next rain or thunder every tick, so they never reach 0. */
    private static final int NEVER = 24000;

    // A Forge method, not in vanilla, so it has no obfuscated name.
    @Inject(method = "updateWeatherBody", at = @At("HEAD"), remap = false)
    private void cloudedhorizons$noGlobalWeather(CallbackInfo ci) {
        World world = (World) (Object) this;
        if (world.isRemote) {
            return;
        }
        WorldInfo info = world.getWorldInfo();
        info.setRaining(false);
        info.setThundering(false);
        info.setRainTime(NEVER);
        info.setThunderTime(NEVER);
    }
}
