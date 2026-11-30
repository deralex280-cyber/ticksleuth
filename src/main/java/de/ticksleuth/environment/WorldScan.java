package de.ticksleuth.environment;

import de.ticksleuth.attribution.ModKey;

import java.util.List;

/**
 * Momentaufnahme der geladenen Welt (Phase 6): pro Dimension Spieler, geladene und tickende Chunks
 * sowie alle Tickets, gruppiert nach Quelle. Wird auf dem Server-Thread erstellt
 * ({@link WorldScanner}) und ist danach unveränderlich – die Auswertung läuft im Worker.
 *
 * @param timeMillis  Zeitpunkt der Aufnahme
 * @param dimensions  alle Dimensionen des Servers
 * @param entities    einzeln verfolgte teure Entities aus dem Analysefenster (Contraptions, Bosse …)
 */
public record WorldScan(long timeMillis, List<Dimension> dimensions, List<EntityInfo> entities, long dayTimeStart, long dayTimeEnd) {

    /** @return die Dimension mit dieser ID oder null */
    public Dimension dimension(String id) {
        for (Dimension d : dimensions) {
            if (d.id().equals(id)) {
                return d;
            }
        }
        return null;
    }

    /**
     * Eine Dimension.
     *
     * @param id                 z. B. "minecraft:overworld"
     * @param players            Spieler in der Dimension (Name + Position)
     * @param loadedChunks       vollständig geladene Chunks (ServerChunkCache#getLoadedChunksCount)
     * @param tickingChunks      davon tickende Chunks (ChunkHolder#getTickingChunk != null)
     * @param entities           Anzahl Entities
     * @param blockEntityTickers Anzahl tickender Block Entities
     * @param forcedChunks       per /forceload erzwungene Chunks
     * @param spawnChunkRadius   Gamerule spawnChunkRadius (nur Oberwelt relevant, sonst -1)
     * @param sources            Tickets nach Quelle
     */
    public record Dimension(String id, List<PlayerPos> players, int loadedChunks, int tickingChunks, int entities,
                            int blockEntityTickers, int forcedChunks, int spawnChunkRadius, List<TicketSource> sources) {
    }

    public record PlayerPos(String name, double x, double y, double z) {
    }

    /** Art einer Ticket-Quelle. */
    public enum SourceKind {
        PLAYER("ticksleuth.source.kind.player"),
        FORCED("ticksleuth.source.kind.forced"),
        SPAWN("ticksleuth.source.kind.spawn"),
        PORTAL("ticksleuth.source.kind.portal"),
        MOD("ticksleuth.source.kind.mod"),
        TEMPORARY("ticksleuth.source.kind.temporary"),
        OTHER("ticksleuth.source.kind.other");

        private final String key;

        SourceKind(String key) {
            this.key = key;
        }

        /** @return Anzeigename in der aktuellen Sprache */
        public String displayName() {
            return de.ticksleuth.i18n.L.tr(key);
        }
    }

    /**
     * Alle Tickets einer Quelle in einer Dimension.
     *
     * @param key           eindeutiger Schlüssel (Ticket-Typ bzw. "neoforge:…|controller-id")
     * @param label         lesbarer Name, z. B. "Mod-Ticket ftbchunks:chunks" (Text erst bei der Anzeige übersetzt)
     * @param kind          Art
     * @param mod           Mod, die die Tickets hält
     * @param tickets       Anzahl Tickets
     * @param bestLevel     niedrigstes Ticket-Level (31 = Entities ticken, 32 = Blöcke ticken, 33 = nur geladen)
     * @param tickingChunks Chunks, die durch diese Quelle ticken (Blöcke), als ChunkPos-long, sortiert
     * @param loadedChunks  Chunks, die durch diese Quelle mindestens geladen sind
     * @param examples      bis zu 5 Beispiele (Chunk-Koordinaten und Besitzer)
     */
    public record TicketSource(String key, de.ticksleuth.i18n.Txt label, SourceKind kind, ModKey mod, int tickets, int bestLevel,
                               long[] tickingChunks, int loadedChunks, List<String> examples) {
    }

    /**
     * Eine einzeln verfolgte teure Entity.
     *
     * @param typeId      Registry-ID des Entity-Typs
     * @param mod         Mod des Typs
     * @param name        Anzeigename
     * @param dimension   Dimension
     * @param x           Position
     * @param blocks      bei Create-Contraptions die Anzahl Blöcke, sonst -1
     * @param msPerTick   Kosten im Analysefenster (ms pro Tick, bezogen auf alle Server-Ticks)
     * @param maxMs       teuerster einzelner Tick
     */
    public record EntityInfo(String typeId, ModKey mod, String name, String dimension, double x, double y, double z,
                             int blocks, double msPerTick, double maxMs) {
    }
}
