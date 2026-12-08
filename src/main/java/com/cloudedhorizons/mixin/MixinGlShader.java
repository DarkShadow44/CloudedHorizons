package com.cloudedhorizons.mixin;

import org.embeddedt.embeddium.impl.gl.shader.GlShader;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import com.cloudedhorizons.client.PlantSway;

/** Adds plant sway to Celeritas' terrain vertex shader as its source goes to GL (see {@link PlantSway}). Optional. */
@Mixin(value = GlShader.class, remap = false)
public abstract class MixinGlShader {

    @Shadow
    @Final
    private String name;

    @ModifyArg(method = "<init>", at = @At(value = "INVOKE", target = "glShaderSourceSafe"), index = 1, require = 0)
    private CharSequence cloudedhorizons$patchSource(CharSequence source) {
        return PlantSway.patchShader(name, source);
    }
}
