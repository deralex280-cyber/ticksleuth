package de.ticksleuth.mixin;

import de.ticksleuth.mob.MobDiag;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.PathNavigationRegion;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathFinder;

import java.util.Set;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Phase 7c – Mob-Diagnose: Pfadsuche mit Dauer, Erfolg und Endpunkt (scheitert sie, wo endet der Pfad?).
 * <p>
 * Ziel (1.21.1, Mojmap, gegen die dekompilierten Quellen geprüft): {@code PathFinder#findPath(PathNavigationRegion, Mob, Set, float, int, float)} (öffentliche Variante). Nur HEAD/RETURN, ändert kein
 * Verhalten; ohne laufende Diagnose nur ein volatile-Lesen.
 */
@Mixin(PathFinder.class)
public abstract class MobPathFinderMixin {

    private static final String FIND = "findPath(Lnet/minecraft/world/level/PathNavigationRegion;Lnet/minecraft/world/entity/Mob;"
            + "Ljava/util/Set;FIF)Lnet/minecraft/world/level/pathfinder/Path;";

    @Inject(method = FIND, at = @At("HEAD"), require = 0)
    private void ticksleuth$head(PathNavigationRegion region, Mob mob, Set<BlockPos> targets, float maxRange, int accuracy,
                              float depthMultiplier, CallbackInfoReturnable<Path> cir) {
        if (MobDiag.active) {
            MobDiag.enter(MobDiag.PATHFINDING);
        }
    }

    @Inject(method = FIND, at = @At("RETURN"), require = 0)
    private void ticksleuth$ret(PathNavigationRegion region, Mob mob, Set<BlockPos> targets, float maxRange, int accuracy,
                             float depthMultiplier, CallbackInfoReturnable<Path> cir) {
        if (MobDiag.active) {
            MobDiag.pathDone(targets, cir.getReturnValue());
            MobDiag.exit(MobDiag.PATHFINDING, false);
        }
    }
}
