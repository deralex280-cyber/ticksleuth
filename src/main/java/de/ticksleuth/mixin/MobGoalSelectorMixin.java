package de.ticksleuth.mixin;

import de.ticksleuth.mob.MobDiag;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Phase 7c – Mob-Diagnose: Rest des GoalSelectors (Ziele prüfen/auswählen).
 * <p>
 * Ziel (1.21.1, Mojmap, gegen die dekompilierten Quellen geprüft): {@code GoalSelector#tick()} und {@code #tickRunningGoals(boolean)}. Nur HEAD/RETURN, ändert kein
 * Verhalten; ohne laufende Diagnose nur ein volatile-Lesen.
 */
@Mixin(GoalSelector.class)
public abstract class MobGoalSelectorMixin {

    @Inject(method = "tick()V", at = @At("HEAD"), require = 0)
    private void ticksleuth$head(CallbackInfo ci) {
        if (MobDiag.active) {
            MobDiag.enter(MobDiag.GOALS);
        }
    }

    @Inject(method = "tick()V", at = @At("RETURN"), require = 0)
    private void ticksleuth$ret(CallbackInfo ci) {
        if (MobDiag.active) {
            MobDiag.exit(MobDiag.GOALS, false);
        }
    }

    @Inject(method = "tickRunningGoals(Z)V", at = @At("HEAD"), require = 0)
    private void ticksleuth$runHead(CallbackInfo ci) {
        if (MobDiag.active) {
            MobDiag.enter(MobDiag.GOALS);
        }
    }

    @Inject(method = "tickRunningGoals(Z)V", at = @At("RETURN"), require = 0)
    private void ticksleuth$runRet(CallbackInfo ci) {
        if (MobDiag.active) {
            MobDiag.exit(MobDiag.GOALS, false);
        }
    }
}
