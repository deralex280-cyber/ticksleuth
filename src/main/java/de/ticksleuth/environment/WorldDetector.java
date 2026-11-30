package de.ticksleuth.environment;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;

import java.util.ArrayList;
import java.util.List;

/**
 * Erfasst Server- und Weltdaten. MUSS auf dem Server-Thread aufgerufen werden, weil
 * Entity- und Chunk-Listen nicht thread-sicher sind.
 * <p>
 * Kosten: ein Durchlauf über alle Entities je Dimension – unkritisch für einen
 * Befehlsaufruf, wird aber bewusst nicht pro Tick ausgeführt.
 */
public final class WorldDetector {

    private WorldDetector() {
    }

    public static WorldSnapshot capture(MinecraftServer server) {
        List<WorldSnapshot.DimensionStats> dims = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            int entities = 0;
            for (Entity ignored : level.getAllEntities()) {
                entities++;
            }
            dims.add(new WorldSnapshot.DimensionStats(
                    level.dimension().location().toString(),
                    level.getChunkSource().getLoadedChunksCount(),
                    level.getForcedChunks().size(),
                    entities,
                    // Feld per Access Transformer öffentlich gemacht (META-INF/accesstransformer.cfg)
                    level.blockEntityTickers.size(),
                    level.getBlockTicks().count(),
                    level.getFluidTicks().count(),
                    level.players().size()));
        }
        return new WorldSnapshot(
                server.isDedicatedServer(),
                server.isPublished(),
                server.getPlayerCount(),
                server.getMaxPlayers(),
                server.getPlayerList().getViewDistance(),
                server.getPlayerList().getSimulationDistance(),
                List.copyOf(dims));
    }
}
