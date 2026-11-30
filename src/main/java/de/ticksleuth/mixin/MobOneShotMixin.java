package de.ticksleuth.mixin;

import de.ticksleuth.mob.MobDiag;
import net.minecraft.world.entity.ai.behavior.OneShot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Phase 7c – Mob-Diagnose: Zeit je deklarativem Behavior (BehaviorBuilder, z. B. AcquirePoi).
 * <p>
 * Ziel (1.21.1, Mojmap, gegen die dekompilierten Quellen geprüft): {@code OneShot#tryStart} (final). Nur HEAD/RETURN, ändert kein
 * Verhalten; ohne laufende Diagnose nur ein volatile-Lesen.
 */
@Mixin(OneShot.class)
public abstract class MobOneShotMixin {

    @Inject(method = "tryStart(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;J)Z", at = @At("HEAD"), require = 0)
    private void ticksleuth$startHead(CallbackInfoReturnable<Boolean> cir) {
        if (MobDiag.active) {
            MobDiag.enter(this);
        }
    }

    @Inject(method = "tryStart(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;J)Z", at = @At("RETURN"), require = 0)
    private void ticksleuth$startReturn(CallbackInfoReturnable<Boolean> cir) {
        if (MobDiag.active) {
            MobDiag.exit(this, cir.getReturnValueZ());
        }
    }
}
