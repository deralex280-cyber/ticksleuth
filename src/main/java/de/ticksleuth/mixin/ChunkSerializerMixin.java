package de.ticksleuth.mixin;

import de.ticksleuth.instrument.WorldgenStats;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.storage.ChunkSerializer;
import net.minecraft.world.level.chunk.storage.RegionStorageInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Misst das Umwandeln von Chunks in NBT (Speichern) und zurück (Laden). In Vanilla geschieht beides
 * auf dem Server-Thread; C2ME verlagert es auf eigene Threads – getrennt ausgewiesen.
 * <p>
 * Ziele (1.21.1, Mojmap, geprüft), beide statisch:
 * {@code ChunkSerializer#write(ServerLevel, ChunkAccess)CompoundTag} und
 * {@code ChunkSerializer#read(ServerLevel, PoiManager, RegionStorageInfo, ChunkPos, CompoundTag)ProtoChunk}.
 * Das eigentliche Schreiben auf die Festplatte läuft danach asynchron (IO-Worker) und ist nicht enthalten.
 * Nur HEAD/RETURN, ändert kein Verhalten; thread-sicher.
 */
@Mixin(ChunkSerializer.class)
public abstract class ChunkSerializerMixin {

    @Inject(method = "write(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ChunkAccess;)Lnet/minecraft/nbt/CompoundTag;",
            at = @At("HEAD"), require = 0)
    private static void ticksleuth$writeHead(ServerLevel level, ChunkAccess chunk, CallbackInfoReturnable<CompoundTag> cir) {
        if (!WorldgenStats.chunkSaveHookSeen) {
            WorldgenStats.chunkSaveHookSeen = true;
        }
        WorldgenStats.start(WorldgenStats.CHUNK_SAVE, null);
    }

    @Inject(method = "write(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/level/chunk/ChunkAccess;)Lnet/minecraft/nbt/CompoundTag;",
            at = @At("RETURN"), require = 0)
    private static void ticksleuth$writeReturn(ServerLevel level, ChunkAccess chunk, CallbackInfoReturnable<CompoundTag> cir) {
        WorldgenStats.end(WorldgenStats.CHUNK_SAVE, null);
    }

    @Inject(method = "read(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/ai/village/poi/PoiManager;Lnet/minecraft/world/level/chunk/storage/RegionStorageInfo;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/nbt/CompoundTag;)Lnet/minecraft/world/level/chunk/ProtoChunk;",
            at = @At("HEAD"), require = 0)
    private static void ticksleuth$readHead(ServerLevel level, PoiManager poi, RegionStorageInfo info, ChunkPos pos, CompoundTag tag,
                                         CallbackInfoReturnable<ProtoChunk> cir) {
        if (!WorldgenStats.chunkLoadHookSeen) {
            WorldgenStats.chunkLoadHookSeen = true;
        }
        WorldgenStats.start(WorldgenStats.CHUNK_LOAD, null);
    }

    @Inject(method = "read(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/ai/village/poi/PoiManager;Lnet/minecraft/world/level/chunk/storage/RegionStorageInfo;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/nbt/CompoundTag;)Lnet/minecraft/world/level/chunk/ProtoChunk;",
            at = @At("RETURN"), require = 0)
    private static void ticksleuth$readReturn(ServerLevel level, PoiManager poi, RegionStorageInfo info, ChunkPos pos, CompoundTag tag,
                                           CallbackInfoReturnable<ProtoChunk> cir) {
        WorldgenStats.end(WorldgenStats.CHUNK_LOAD, null);
    }
}
