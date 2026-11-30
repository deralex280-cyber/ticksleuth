package de.ticksleuth.mixin;

import de.ticksleuth.mob.MobDiag;
import net.minecraft.world.entity.ai.sensing.Sensor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Phase 7c – Mob-Diagnose: Zeit je Sensor (Umgebung scannen, POIs, Feinde …).
 * <p>
 * Ziel (1.21.1, Mojmap, gegen die dekompilierten Quellen geprüft): {@code Sensor#tick(ServerLevel, LivingEntity)} (final). Nur HEAD/RETURN, ändert kein
 * Verhalten; ohne laufende Diagnose nur ein volatile-Lesen.
 */
@Mixin(Sensor.class)
public abstract class MobSensorMixin {

    @Inject(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", at = @At("HEAD"), require = 0)
    private void ticksleuth$head(CallbackInfo ci) {
        if (MobDiag.active) {
            MobDiag.enter(this);
        }
    }

    @Inject(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/LivingEntity;)V", at = @At("RETURN"), require = 0)
    private void ticksleuth$ret(CallbackInfo ci) {
        if (MobDiag.active) {
            MobDiag.exit(this, false);
        }
    }
}
