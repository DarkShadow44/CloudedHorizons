package com.cloudedhorizons.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.EntityRenderer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.cloudedhorizons.Config;
import com.cloudedhorizons.client.CloudRenderer;
import com.cloudedhorizons.client.RainRenderer;
import com.cloudedhorizons.client.SandDrift;

/**
 * Pushes the world projection's far plane out to cover the cloud field, which reaches far beyond the render
 * distance. Only the projection argument changes: {@code farPlaneDistance} itself also drives fog, so it stays as is.
 * The clouds are drawn with this projection and depth-tested against the terrain, so both must use the same far plane.
 * <p>
 * Also replaces vanilla's rain splash particles, which follow the world's weather instead of the rain intensity and
 * cloud, wherever {@link RainRenderer} renders the weather; splash.vsh draws the splashes and RainRenderer plays the
 * rain sound. The same per-tick hook spawns the blowing sand ({@link SandDrift}).
 * <p>
 * Vanilla draws the weather before the water, which then covers the storm veil. Where {@link RainRenderer} renders the
 * weather, the weather pass moves to after the water and its entities.
 */
@Mixin(EntityRenderer.class)
public abstract class MixinEntityRenderer {

    @Shadow
    private Minecraft mc;

    @ModifyArg(
            method = "setupCameraTransform",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/util/glu/Project;gluPerspective(FFFF)V"),
            index = 3)
    private float cloudedhorizons$extendFarPlane(float zFar) {
        return Config.enabled ? Math.max(zFar, CloudRenderer.getFarPlane()) : zFar;
    }

    @Inject(method = "addRainParticles", at = @At("HEAD"), cancellable = true)
    private void cloudedhorizons$addRainParticles(CallbackInfo ci) {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld != null && mc.theWorld.provider.getWeatherRenderer() == RainRenderer.INSTANCE) {
            RainRenderer.playRainSound(mc);
            SandDrift.tick(mc);
            ci.cancel();
        }
    }

    @Inject(method = "renderRainSnow", at = @At("HEAD"), cancellable = true)
    private void cloudedhorizons$deferWeather(float partialTicks, CallbackInfo ci) {
        if (mc.theWorld.provider.getWeatherRenderer() == RainRenderer.INSTANCE) {
            ci.cancel();
        }
    }

    /** After the translucent entities, the last thing in the water pass (setRenderPass(-1)). */
    @Inject(
            method = "renderWorld",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraftforge/client/ForgeHooksClient;setRenderPass(I)V",
                    ordinal = 3,
                    shift = At.Shift.AFTER))
    private void cloudedhorizons$renderWeatherAfterWater(float partialTicks, long finishTimeNano, CallbackInfo ci) {
        if (mc.theWorld.provider.getWeatherRenderer() == RainRenderer.INSTANCE) {
            RainRenderer.INSTANCE.render(partialTicks, mc.theWorld, mc);
        }
    }
}
