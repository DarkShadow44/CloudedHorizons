package com.cloudedhorizons.mixin;

import net.minecraft.entity.Entity;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.cloudedhorizons.client.RainRenderer;

/**
 * Darker sky and light under a cloud: the client world's sky colour is darkened by {@link RainRenderer#darkenSky},
 * which reaches the sky dome and the fog's blend towards the sky, and its sun brightness by
 * {@link RainRenderer#darkenSunBrightness}, which drives the lightmap's sky light. Server worlds (isRemote false) are
 * unchanged.
 */
@Mixin(World.class)
public abstract class MixinWorld {

    @Shadow
    public boolean isRemote;

    @Inject(method = "getSkyColor", at = @At("RETURN"), cancellable = true)
    private void cloudedhorizons$darkenSky(Entity camera, float partialTicks, CallbackInfoReturnable<Vec3> cir) {
        if (isRemote) {
            World world = (World) (Object) this;
            cir.setReturnValue(RainRenderer.darkenSky(world, camera, partialTicks, cir.getReturnValue()));
        }
    }

    @Inject(method = "getSunBrightness", at = @At("RETURN"), cancellable = true)
    private void cloudedhorizons$darkenSunBrightness(float partialTicks, CallbackInfoReturnable<Float> cir) {
        if (isRemote) {
            cir.setReturnValue(RainRenderer.darkenSunBrightness((World) (Object) this, cir.getReturnValue()));
        }
    }
}
