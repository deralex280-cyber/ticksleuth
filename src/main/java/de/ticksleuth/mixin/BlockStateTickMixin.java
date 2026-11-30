package de.ticksleuth.mixin;

import de.ticksleuth.instrument.Instrumentation;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockBehaviour;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Misst Random Ticks und geplante (scheduled) Block-Ticks pro Block.
 * <p>
 * Ziele (1.21.1, Mojmap, geprüft):
 * {@code BlockBehaviour$BlockStateBase#randomTick(ServerLevel, BlockPos, RandomSource)} – aufgerufen
 * von {@code ServerLevel#tickChunk}, und
 * {@code BlockBehaviour$BlockStateBase#tick(ServerLevel, BlockPos, RandomSource)} – aufgerufen von
 * {@code ServerLevel#tickBlock} für geplante Ticks. Beide delegieren an den Block.
 * Nur HEAD/RETURN, ändert kein Verhalten.
 */
@Mixin(BlockBehaviour.BlockStateBase.class)
public abstract class BlockStateTickMixin {

    @Inject(method = "randomTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V",
            at = @At("HEAD"), require = 0)
    private void ticksleuth$randomTickHead(ServerLevel level, BlockPos pos, RandomSource random, CallbackInfo ci) {
        Instrumentation.randomTickStart(((BlockBehaviour.BlockStateBase) (Object) this).getBlock());
    }

    @Inject(method = "randomTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V",
            at = @At("RETURN"), require = 0)
    private void ticksleuth$randomTickReturn(ServerLevel level, BlockPos pos, RandomSource random, CallbackInfo ci) {
        Instrumentation.randomTickEnd(((BlockBehaviour.BlockStateBase) (Object) this).getBlock(), level, pos);
    }

    @Inject(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V",
            at = @At("HEAD"), require = 0)
    private void ticksleuth$tickHead(ServerLevel level, BlockPos pos, RandomSource random, CallbackInfo ci) {
        Instrumentation.scheduledTickStart(((BlockBehaviour.BlockStateBase) (Object) this).getBlock());
    }

    @Inject(method = "tick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/util/RandomSource;)V",
            at = @At("RETURN"), require = 0)
    private void ticksleuth$tickReturn(ServerLevel level, BlockPos pos, RandomSource random, CallbackInfo ci) {
        Instrumentation.scheduledTickEnd(((BlockBehaviour.BlockStateBase) (Object) this).getBlock(), level, pos);
    }
}
