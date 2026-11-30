package de.ticksleuth.mixin;

import de.ticksleuth.instrument.Instrumentation;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Misst die Tick-Zeit jeder tickenden Block Entity.
 * <p>
 * Ziel (1.21.1, Mojmap, geprüft): {@code LevelChunk$BoundTickingBlockEntity#tick()} – der Wrapper,
 * den {@code Level#tickBlockEntities} für jede tickende Block Entity aufruft. Er enthält den
 * eigentlichen {@code BlockEntityTicker#tick}-Aufruf (plus isRemoved/isTicking-Prüfungen).
 * Kein NeoForge-Event vorhanden, daher Mixin. Nur HEAD/RETURN, ändert kein Verhalten.
 */
@Mixin(targets = "net.minecraft.world.level.chunk.LevelChunk$BoundTickingBlockEntity")
public abstract class BlockEntityTickMixin {

    @Shadow
    @Final
    private BlockEntity blockEntity;

    @Inject(method = "tick()V", at = @At("HEAD"), require = 0)
    private void ticksleuth$tickHead(CallbackInfo ci) {
        Instrumentation.blockEntityStart(this.blockEntity);
    }

    @Inject(method = "tick()V", at = @At("RETURN"), require = 0)
    private void ticksleuth$tickReturn(CallbackInfo ci) {
        Instrumentation.blockEntityEnd(this.blockEntity);
    }
}
