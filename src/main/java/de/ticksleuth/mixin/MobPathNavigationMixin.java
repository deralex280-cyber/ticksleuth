package de.ticksleuth.mixin;

import de.ticksleuth.mob.MobDiag;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Phase 7c – Mob-Diagnose: Pfad folgen (Navigation pro Tick).
 * <p>
 * Ziel (1.21.1, Mojmap, gegen die dekompilierten Quellen geprüft): {@code PathNavigation#tick()}. Nur HEAD/RETURN, ändert kein
 * Verhalten; ohne laufende Diagnose nur ein volatile-Lesen.
 */
@Mixin(PathNavigation.class)
public abstract class MobPathNavigationMixin {

    @Inject(method = "tick()V", at = @At("HEAD"), require = 0)
    private void ticksleuth$head(CallbackInfo ci) {
        if (MobDiag.active) {
            MobDiag.enter(MobDiag.NAVIGATION);
        }
    }

    @Inject(method = "tick()V", at = @At("RETURN"), require = 0)
    private void ticksleuth$ret(CallbackInfo ci) {
        if (MobDiag.active) {
            MobDiag.exit(MobDiag.NAVIGATION, false);
        }
    }
}
