package com.cloudedhorizons.mixin;

import net.minecraft.client.renderer.EntityRenderer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import com.cloudedhorizons.client.CloudRenderer;

/**
 * Moves the far plane of the world projection out so it covers the whole cloud field (vanilla uses twice the render
 * distance). It has to be the world's projection, not one for the clouds alone: the far plane is part of the depth
 * mapping, so the clouds' depths only match the terrain's with the same one. Depth precision barely changes, it
 * comes almost entirely from the near plane. Angelica's NotFine does the same for its clouds; both take the maximum.
 */
@Mixin(EntityRenderer.class)
public abstract class MixinEntityRenderer {

    @ModifyArg(
            method = "setupCameraTransform",
            at = @At(value = "INVOKE", target = "Lorg/lwjgl/util/glu/Project;gluPerspective(FFFF)V", remap = false),
            index = 3)
    private float cloudedhorizons$extendFarPlane(float farPlane) {
        return Math.max(farPlane, CloudRenderer.getRequiredFarPlane());
    }
}
