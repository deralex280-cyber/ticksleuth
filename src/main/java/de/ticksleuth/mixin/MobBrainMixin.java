package de.ticksleuth.mixin;

import de.ticksleuth.mob.MobDiag;
import net.minecraft.world.entity.ai.Brain;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Phase 7c – Mob-Diagnose: Gesamtzeit des Brains (Rest = Gedächtnis, Aktivitätswechsel).
 * <p>
 * Ziel (1.21.1, Mojmap, gegen die dekompilierten Quellen geprüft): {@code Brain#tick(ServerLevel, LivingEntity)}. Nur HEAD/RETURN, ändert kein
 * Verhalten; ohne laufende Diagnose nur ein volatile-Lesen.
 */
@Mixin(Brain.class)
public abstract class MobBrainMixin {

    @Inject(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", at = @At("HEAD"), require = 0)
    private void ticksleuth$head(CallbackInfo ci) {
        if (MobDiag.active) {
            MobDiag.enter(MobDiag.BRAIN);
        }
    }

    @Inject(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", at = @At("RETURN"), require = 0)
    private void ticksleuth$ret(CallbackInfo ci) {
        if (MobDiag.active) {
            MobDiag.exit(MobDiag.BRAIN, false);
        }
    }
}
