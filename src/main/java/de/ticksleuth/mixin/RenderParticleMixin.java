package de.ticksleuth.mixin;

import de.ticksleuth.client.RenderStats;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Phase 9 (nur Client): Render-Zeit aller Partikel.
 * <p>
 * Ziel (1.21.1 mit NeoForge-Patch, geprüft): {@code ParticleEngine#render(LightTexture, Camera, float, Frustum,
 * Predicate)} – LevelRenderer ruft diese Variante auf (die alte 3-Parameter-Variante leitet nur weiter). Wie viel davon
 * auf welche Mod entfällt, wird über die Anzahl der Partikel pro Klasse aufgeteilt (RenderStats#countParticles).
 * Nur HEAD/RETURN, ändert nichts.
 */
@Mixin(ParticleEngine.class)
public abstract class RenderParticleMixin {

    @Inject(method = "render(Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;Ljava/util/function/Predicate;)V",
            at = @At("HEAD"), require = 0)
    private void ticksleuth$renderHead(CallbackInfo ci) {
        if (RenderStats.active) {
            RenderStats.enter(RenderStats.PARTICLES, null);
        }
    }

    @Inject(method = "render(Lnet/minecraft/client/renderer/LightTexture;Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/culling/Frustum;Ljava/util/function/Predicate;)V",
            at = @At("RETURN"), require = 0)
    private void ticksleuth$renderReturn(CallbackInfo ci) {
        if (RenderStats.active) {
            RenderStats.exit(RenderStats.PARTICLES);
        }
    }
}
