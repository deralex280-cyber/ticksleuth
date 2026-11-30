package de.ticksleuth.mixin;

import de.ticksleuth.instrument.Instrumentation;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Misst geplante und Random-Ticks von Flüssigkeiten pro Fluid.
 * <p>
 * Ziele (1.21.1, Mojmap inkl. NeoForge-Patches, geprüft):
 * {@code FluidState#tick(Level, BlockPos)} und {@code FluidState#randomTick(Level, BlockPos, RandomSource)}.
 * Nur HEAD/RETURN, ändert kein Verhalten.
 */
@Mixin(FluidState.class)
public abstract class FluidStateTickMixin {

    @Inject(method = "tick(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)V", at = @At("HEAD"), require = 0)
    private void ticksleuth$tickHead(Level level, BlockPos pos, CallbackInfo ci) {
        Instrumentation.fluidTickStart(((FluidState) (Object) this).getType());
    }

    @Inject(method = "tick(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;)V", at = @At("RETURN"), require = 0)
    private void ticksleuth$tickReturn(Level level, BlockPos pos, CallbackInfo ci) {
        Instrumentation.fluidTickEnd(((FluidState) (Object) this).getType(), level, pos);
    }

    @Inject(method = "randomTick(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V",
            at = @At("HEAD"), require = 0)
    private void ticksleuth$randomTickHead(Level level, BlockPos pos, RandomSource random, CallbackInfo ci) {
        Instrumentation.fluidTickStart(((FluidState) (Object) this).getType());
    }

    @Inject(method = "randomTick(Lnet/minecraft/world/level/Level;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V",
            at = @At("RETURN"), require = 0)
    private void ticksleuth$randomTickReturn(Level level, BlockPos pos, RandomSource random, CallbackInfo ci) {
        Instrumentation.fluidTickEnd(((FluidState) (Object) this).getType(), level, pos);
    }
}
