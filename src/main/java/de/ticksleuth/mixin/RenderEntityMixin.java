package de.ticksleuth.mixin;

import de.ticksleuth.client.RenderStats;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Phase 9 (nur Client): Render-Zeit pro Entity-Typ.
 * <p>
 * Ziel (1.21.1, Mojmap, geprüft): {@code EntityRenderDispatcher#render(Entity, double, double, double, float, float,
 * PoseStack, MultiBufferSource, int)} – von LevelRenderer#renderEntity für jede sichtbare Entity aufgerufen
 * (auch mit Sodium; Iris ruft es zusätzlich im Schatten-Durchgang auf – das kostet wirklich Zeit und zählt mit).
 * Nur HEAD/RETURN, ändert nichts.
 */
@Mixin(EntityRenderDispatcher.class)
public abstract class RenderEntityMixin {

    @Inject(method = "render(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"), require = 0)
    private void ticksleuth$renderHead(Entity entity, double x, double y, double z, float yaw, float partialTicks,
                                    com.mojang.blaze3d.vertex.PoseStack poseStack, net.minecraft.client.renderer.MultiBufferSource buffer,
                                    int light, CallbackInfo ci) {
        if (RenderStats.active) {
            RenderStats.enter(RenderStats.ENTITY, entity.getType());
        }
    }

    @Inject(method = "render(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("RETURN"), require = 0)
    private void ticksleuth$renderReturn(Entity entity, double x, double y, double z, float yaw, float partialTicks,
                                      com.mojang.blaze3d.vertex.PoseStack poseStack, net.minecraft.client.renderer.MultiBufferSource buffer,
                                      int light, CallbackInfo ci) {
        if (RenderStats.active) {
            RenderStats.exit(RenderStats.ENTITY);
        }
    }
}
