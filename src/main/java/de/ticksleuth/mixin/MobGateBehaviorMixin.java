package de.ticksleuth.mixin;

import de.ticksleuth.mob.MobDiag;
import net.minecraft.world.entity.ai.behavior.GateBehavior;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Phase 7c – Mob-Diagnose: Zeit je Behavior-Gruppe (GateBehavior/RunOne; die Kinder werden abgezogen).
 * <p>
 * Ziel (1.21.1, Mojmap, gegen die dekompilierten Quellen geprüft): {@code GateBehavior#tryStart} und {@code #tickOrStop} (beide final). Nur HEAD/RETURN, ändert kein
 * Verhalten; ohne laufende Diagnose nur ein volatile-Lesen.
 */
@Mixin(GateBehavior.class)
public abstract class MobGateBehaviorMixin {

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

    @Inject(method = "tickOrStop(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;J)V", at = @At("HEAD"), require = 0)
    private void ticksleuth$tickHead(CallbackInfo ci) {
        if (MobDiag.active) {
            MobDiag.enter(this);
        }
    }

    @Inject(method = "tickOrStop(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;J)V", at = @At("RETURN"), require = 0)
    private void ticksleuth$tickReturn(CallbackInfo ci) {
        if (MobDiag.active) {
            MobDiag.exit(this, false);
        }
    }
}
