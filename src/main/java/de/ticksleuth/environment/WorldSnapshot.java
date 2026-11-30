package de.ticksleuth.environment;

import java.util.List;

/**
 * Momentaufnahme des laufenden Servers und seiner Dimensionen.
 * Muss auf dem Server-Thread erzeugt werden (siehe {@link WorldDetector}).
 *
 * @param dedicated          true = Dedicated Server, false = integrierter Server (Einzelspieler/LAN)
 * @param published          true = Einzelspielerwelt ist im LAN geöffnet
 * @param playerCount        aktuelle Spieleranzahl
 * @param maxPlayers         maximale Spieleranzahl
 * @param viewDistance       Sichtweite des Servers in Chunks
 * @param simulationDistance Simulationsweite des Servers in Chunks
 * @param dimensions         Daten pro geladener Dimension
 */
public record WorldSnapshot(
        boolean dedicated,
        boolean published,
        int playerCount,
        int maxPlayers,
        int viewDistance,
        int simulationDistance,
        List<DimensionStats> dimensions) {

    /**
     * Kennzahlen einer Dimension.
     *
     * @param dimensionId          z. B. minecraft:overworld
     * @param loadedChunks         geladene Chunks
     * @param forcedChunks         erzwungen geladene Chunks (Chunk-Loader, /forceload)
     * @param entities             Entities
     * @param tickingBlockEntities tickende Block Entities
     * @param scheduledBlockTicks  geplante Block-Ticks
     * @param scheduledFluidTicks  geplante Flüssigkeits-Ticks
     * @param players              Spieler in dieser Dimension
     */
    public record DimensionStats(
            String dimensionId,
            int loadedChunks,
            int forcedChunks,
            int entities,
            int tickingBlockEntities,
            int scheduledBlockTicks,
            int scheduledFluidTicks,
            int players) {
    }

}
