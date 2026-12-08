package com.cloudedhorizons.mixin;

import net.minecraft.block.Block;
import net.minecraft.client.renderer.RenderBlocks;
import net.minecraft.world.IBlockAccess;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.cloudedhorizons.client.PlantSway;

/** Tells {@link PlantSway} which block is drawn, so the chunk mesher can mark swaying plants. */
@Mixin(RenderBlocks.class)
public abstract class MixinRenderBlocks {

    @Shadow
    public IBlockAccess blockAccess;

    @Inject(method = "renderBlockByRenderType", at = @At("HEAD"))
    private void cloudedhorizons$beginBlock(Block block, int x, int y, int z, CallbackInfoReturnable<Boolean> cir) {
        PlantSway.beginBlock(block, blockAccess, x, y, z);
    }
}
