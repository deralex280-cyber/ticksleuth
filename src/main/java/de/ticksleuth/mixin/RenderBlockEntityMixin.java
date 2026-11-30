package de.ticksleuth.mixin;

import de.ticksleuth.client.RenderStats;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Phase 9 (nur Client): Render-Zeit pro Block-Entity-Typ.
 * <p>
 * Ziel (1.21.1, Mojmap, geprüft): {@code BlockEntityRenderDispatcher#render(BlockEntity, float, PoseStack,
 * MultiBufferSource)} – LevelRenderer ruft es für jede sichtbare Block Entity auf; Sodium ruft dieselbe Methode aus
 * seinem eigenen Welt-Renderer auf. Kein NeoForge-Event pro Block Entity vorhanden. Nur HEAD/RETURN, ändert nichts.
 */
@Mixin(BlockEntityRenderDispatcher.class)
public abstract class RenderBlockEntityMixin {

    @Inject(method = "render(Lnet/minecraft/world/level/block/entity/BlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;)V",
            at = @At("HEAD"), require = 0)
    private void ticksleuth$renderHead(BlockEntity blockEntity, float partialTick, com.mojang.blaze3d.vertex.PoseStack poseStack,
                                    net.minecraft.client.renderer.MultiBufferSource bufferSource, CallbackInfo ci) {
        if (RenderStats.active) {
            RenderStats.enter(RenderStats.BE, blockEntity.getType());
        }
    }

    @Inject(method = "render(Lnet/minecraft/world/level/block/entity/BlockEntity;FLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;)V",
            at = @At("RETURN"), require = 0)
    private void ticksleuth$renderReturn(BlockEntity blockEntity, float partialTick, com.mojang.blaze3d.vertex.PoseStack poseStack,
                                      net.minecraft.client.renderer.MultiBufferSource bufferSource, CallbackInfo ci) {
        if (RenderStats.active) {
            RenderStats.exit(RenderStats.BE);
        }
    }
}
