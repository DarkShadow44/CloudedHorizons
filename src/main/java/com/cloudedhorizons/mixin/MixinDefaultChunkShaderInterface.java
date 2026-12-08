package com.cloudedhorizons.mixin;

import org.embeddedt.embeddium.impl.render.chunk.shader.DefaultChunkShaderInterface;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.cloudedhorizons.client.PlantSway;

/** Sets the plant sway wind uniforms whenever a terrain program is set up (see {@link PlantSway}). Optional. */
@Mixin(value = DefaultChunkShaderInterface.class, remap = false)
public abstract class MixinDefaultChunkShaderInterface {

    @Inject(method = "setupState", at = @At("RETURN"), require = 0)
    private void cloudedhorizons$applyWind(CallbackInfo ci) {
        PlantSway.applyUniforms();
    }
}
