package de.ticksleuth.mixin;

import de.ticksleuth.instrument.WorldgenStats;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Predicate;

/**
 * Misst das Planen einer Struktur (Standortsuche, Jigsaw-Zusammenbau) – bei großen Jigsaw-Strukturen
 * oft teurer als das Platzieren der Blöcke.
 * <p>
 * Ziel (1.21.1, Mojmap, geprüft): {@code Structure#generate(RegistryAccess, ChunkGenerator, BiomeSource,
 * RandomState, StructureTemplateManager, long, ChunkPos, int, LevelHeightAccessor, Predicate)StructureStart},
 * aufgerufen aus {@code ChunkGenerator#tryGenerateStructure}. Schlüssel ist die Struktur selbst.
 * Nur HEAD/RETURN, ändert kein Verhalten; thread-sicher.
 */
@Mixin(Structure.class)
public abstract class StructureGenerateMixin {

    private static final String GENERATE = "generate(Lnet/minecraft/core/RegistryAccess;Lnet/minecraft/world/level/chunk/ChunkGenerator;"
            + "Lnet/minecraft/world/level/biome/BiomeSource;Lnet/minecraft/world/level/levelgen/RandomState;"
            + "Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;JLnet/minecraft/world/level/ChunkPos;"
            + "ILnet/minecraft/world/level/LevelHeightAccessor;Ljava/util/function/Predicate;)"
            + "Lnet/minecraft/world/level/levelgen/structure/StructureStart;";

    @Inject(method = GENERATE, at = @At("HEAD"), require = 0)
    private void ticksleuth$generateHead(RegistryAccess registryAccess, ChunkGenerator generator, BiomeSource biomeSource,
                                      RandomState randomState, StructureTemplateManager templates, long seed, ChunkPos chunkPos,
                                      int references, LevelHeightAccessor height, Predicate<Holder<Biome>> validBiome,
                                      CallbackInfoReturnable<StructureStart> cir) {
        if (!WorldgenStats.structureStartHookSeen) {
            WorldgenStats.structureStartHookSeen = true;
        }
        WorldgenStats.start(WorldgenStats.STRUCTURE_START, this);
    }

    @Inject(method = GENERATE, at = @At("RETURN"), require = 0)
    private void ticksleuth$generateReturn(RegistryAccess registryAccess, ChunkGenerator generator, BiomeSource biomeSource,
                                        RandomState randomState, StructureTemplateManager templates, long seed, ChunkPos chunkPos,
                                        int references, LevelHeightAccessor height, Predicate<Holder<Biome>> validBiome,
                                        CallbackInfoReturnable<StructureStart> cir) {
        WorldgenStats.end(WorldgenStats.STRUCTURE_START, this);
    }
}
