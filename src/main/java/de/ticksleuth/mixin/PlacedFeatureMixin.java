package de.ticksleuth.mixin;

import de.ticksleuth.instrument.WorldgenStats;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Misst die Platzierung jedes Features der Weltgenerierung (Erze, Bäume, Seen, Mod-Features).
 * <p>
 * Ziel (1.21.1, Mojmap, geprüft): {@code PlacedFeature#placeWithBiomeCheck(WorldGenLevel,
 * ChunkGenerator, RandomSource, BlockPos)Z} – so ruft {@code ChunkGenerator#applyBiomeDecoration}
 * jedes Feature eines Chunks auf. Verschachtelte Features zählen zum äußeren. Kein NeoForge-Event
 * vorhanden. Nur HEAD/RETURN, ändert kein Verhalten; thread-sicher (läuft auf Worker-Threads).
 */
@Mixin(PlacedFeature.class)
public abstract class PlacedFeatureMixin {

    @Inject(method = "placeWithBiomeCheck(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z",
            at = @At("HEAD"), require = 0)
    private void ticksleuth$placeHead(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos pos,
                                   CallbackInfoReturnable<Boolean> cir) {
        if (!WorldgenStats.featureHookSeen) {
            WorldgenStats.featureHookSeen = true;
        }
        WorldgenStats.start(WorldgenStats.FEATURE, this);
    }

    @Inject(method = "placeWithBiomeCheck(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/core/BlockPos;)Z",
            at = @At("RETURN"), require = 0)
    private void ticksleuth$placeReturn(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos pos,
                                     CallbackInfoReturnable<Boolean> cir) {
        WorldgenStats.end(WorldgenStats.FEATURE, this);
    }
}
