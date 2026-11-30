package de.ticksleuth.mixin;

import de.ticksleuth.mob.MobDiag;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Phase 7c – Mob-Diagnose: Zeit je Goal (canUse, canContinueToUse, start, stop, tick).
 * <p>
 * Ziel (1.21.1, Mojmap, gegen die dekompilierten Quellen geprüft): {@code WrappedGoal}. Nur HEAD/RETURN, ändert kein
 * Verhalten; ohne laufende Diagnose nur ein volatile-Lesen.
 */
@Mixin(WrappedGoal.class)
public abstract class MobWrappedGoalMixin {

    @Shadow
    @Final
    private Goal goal;

    @Inject(method = {"canUse()Z", "canContinueToUse()Z"}, at = @At("HEAD"), require = 0)
    private void ticksleuth$checkHead(CallbackInfoReturnable<Boolean> cir) {
        if (MobDiag.active) {
            MobDiag.enter(this.goal);
        }
    }

    @Inject(method = {"canUse()Z", "canContinueToUse()Z"}, at = @At("RETURN"), require = 0)
    private void ticksleuth$checkReturn(CallbackInfoReturnable<Boolean> cir) {
        if (MobDiag.active) {
            MobDiag.exit(this.goal, cir.getReturnValueZ());
        }
    }

    @Inject(method = {"start()V", "stop()V", "tick()V"}, at = @At("HEAD"), require = 0)
    private void ticksleuth$head(CallbackInfo ci) {
        if (MobDiag.active) {
            MobDiag.enter(this.goal);
        }
    }

    @Inject(method = {"start()V", "stop()V", "tick()V"}, at = @At("RETURN"), require = 0)
    private void ticksleuth$ret(CallbackInfo ci) {
        if (MobDiag.active) {
            MobDiag.exit(this.goal, false);
        }
    }
}
