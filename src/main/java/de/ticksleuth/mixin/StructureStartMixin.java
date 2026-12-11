package de.ticksleuth.mixin;

import de.ticksleuth.instrument.WorldgenStats;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Misst das Platzieren der Blöcke einer Struktur in einem Chunk (Dörfer, Dungeons, Mod-Strukturen).
 * <p>
 * Ziel (1.21.1, Mojmap, geprüft): {@code StructureStart#placeInChunk(WorldGenLevel, StructureManager,
 * ChunkGenerator, RandomSource, BoundingBox, ChunkPos)V}, aufgerufen aus
 * {@code ChunkGenerator#applyBiomeDecoration}. Schlüssel ist die Struktur ({@code getStructure()}).
 * Nur HEAD/RETURN, ändert kein Verhalten; thread-sicher.
 */
@Mixin(StructureStart.class)
public abstract class StructureStartMixin {

    @Inject(method = "placeInChunk(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Lnet/minecraft/world/level/ChunkPos;)V",
            at = @At("HEAD"), require = 0)
    private void ticksleuth$placeHead(WorldGenLevel level, StructureManager manager, ChunkGenerator generator, RandomSource random,
                                   BoundingBox box, ChunkPos chunkPos, CallbackInfo ci) {
        if (!WorldgenStats.structurePlaceHookSeen) {
            WorldgenStats.structurePlaceHookSeen = true;
        }
        WorldgenStats.start(WorldgenStats.STRUCTURE_PLACE, ((StructureStart) (Object) this).getStructure());
    }

    @Inject(method = "placeInChunk(Lnet/minecraft/world/level/WorldGenLevel;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/world/level/chunk/ChunkGenerator;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/level/levelgen/structure/BoundingBox;Lnet/minecraft/world/level/ChunkPos;)V",
            at = @At("RETURN"), require = 0)
    private void ticksleuth$placeReturn(WorldGenLevel level, StructureManager manager, ChunkGenerator generator, RandomSource random,
                                     BoundingBox box, ChunkPos chunkPos, CallbackInfo ci) {
        WorldgenStats.end(WorldgenStats.STRUCTURE_PLACE, ((StructureStart) (Object) this).getStructure());
    }
}
