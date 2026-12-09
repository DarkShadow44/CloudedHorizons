package com.cloudedhorizons.mixin;

import org.embeddedt.embeddium.impl.gl.shader.GlShader;
import org.embeddedt.embeddium.impl.gl.shader.ShaderType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.cloudedhorizons.client.PlantSway;

/**
 * Adds plant sway to Celeritas' terrain vertex shader as its source goes to GL (see {@link PlantSway}). Optional.
 * Celeritas up to 2.6.2 uploads the source in the constructor; 2.6.3 moved it into the static
 * {@code compile(ShaderType, String name, String source)}, so both are targeted.
 */
@Mixin(value = GlShader.class, remap = false)
public abstract class MixinGlShader {

    /** Name of the shader that {@code compile} is uploading; shaders are compiled on the render thread only. */
    @Unique
    private static String cloudedhorizons$compiling;

    @Shadow
    @Final
    private String name;

    @ModifyArg(method = "<init>", at = @At(value = "INVOKE", target = "glShaderSourceSafe"), index = 1, require = 0)
    private CharSequence cloudedhorizons$patchSource(CharSequence source) {
        return PlantSway.patchShader(name, source);
    }

    @Inject(method = "compile", at = @At("HEAD"), require = 0)
    private static void cloudedhorizons$rememberName(
            ShaderType type, String name, String source, CallbackInfoReturnable<Integer> cir) {
        cloudedhorizons$compiling = name;
    }

    @ModifyArg(method = "compile", at = @At(value = "INVOKE", target = "glShaderSourceSafe"), index = 1, require = 0)
    private static CharSequence cloudedhorizons$patchCompiledSource(CharSequence source) {
        String compiling = cloudedhorizons$compiling;
        cloudedhorizons$compiling = null;
        return PlantSway.patchShader(compiling, source);
    }
}
