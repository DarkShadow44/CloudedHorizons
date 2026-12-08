package com.cloudedhorizons.mixin;

import org.embeddedt.embeddium.impl.render.chunk.vertex.format.ChunkVertexEncoder;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.cloudedhorizons.client.PlantSway;
import com.gtnewhorizons.angelica.rendering.celeritas.AngelicaChunkBuildContext;
import com.gtnewhorizons.angelica.rendering.celeritas.iris.BlockRenderContext;

/** Marks swaying plant vertices just before each quad goes into the chunk mesh (see {@link PlantSway}). Optional. */
@Mixin(value = AngelicaChunkBuildContext.class, remap = false)
public abstract class MixinAngelicaChunkBuildContext {

    @Shadow
    @Final
    private ChunkVertexEncoder.Vertex[] vertices;

    @Shadow
    @Final
    private BlockRenderContext blockRenderContext;

    @Inject(method = "copyRawBuffer", at = @At(value = "INVOKE", target = "push"), require = 0)
    private void cloudedhorizons$markPlantSway(CallbackInfo ci) {
        PlantSway.markQuad(vertices, blockRenderContext);
    }
}
