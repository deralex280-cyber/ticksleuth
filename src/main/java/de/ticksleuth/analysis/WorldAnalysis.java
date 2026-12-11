package de.ticksleuth.analysis;

import de.ticksleuth.environment.WorldScan;
import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Txt;
import de.ticksleuth.instrument.Category;

import java.util.List;
import java.util.Map;

/**
 * Räumliche Auswertung eines Analysefensters (Phase 6): Dimensionen, Hotspots, dauerhaft geladene
 * Chunks nach Quelle und Weltgenerierung. Zeiten in ms pro Server-Tick, sofern nicht anders benannt.
 *
 * @param dimensions        Dimensionen, teuerste zuerst
 * @param dimensionsTotalMs Summe aller Dimensions-Ticks
 * @param emptyDimensionsMs davon Dimensionen ohne Spieler
 * @param levelTickHandlers LevelTickEvent-Handler nach Verursacher ("Mod: X" → ms/Tick), über alle Dimensionen
 * @param hotspots          räumliche Hotspots (Cluster benachbarter Chunks), teuerste zuerst
 * @param sources           dauerhaft geladene Chunks nach Quelle, über alle Dimensionen
 * @param worldgen          Weltgenerierung im Fenster (null, wenn keine Messung)
 * @param entities          einzeln teure Entities (Contraptions, Bosse …)
 * @param suggestedType     "WORLDGEN"/"CHUNK_IO", wenn der Lag daraus entstand, sonst null
 * @param suggestedReason   Begründung dazu (Text erst bei der Anzeige übersetzt)
 * @param chunkWaitMs       Server-Thread wartete auf Chunks (ms/Tick, Sampler)
 */
public record WorldAnalysis(List<DimensionCost> dimensions, double dimensionsTotalMs, double emptyDimensionsMs,
                            Map<String, Double> levelTickHandlers, List<Hotspot> hotspots, List<SourceCost> sources,
                            WorldgenResult worldgen, List<WorldScan.EntityInfo> entities,
                            String suggestedType, Txt suggestedReason, double chunkWaitMs, List<PlayerSpot> players,
                            long dayTimeStart, long dayTimeEnd) {

    /** Position eines Spielers am Ende der Analyse (Phase 8: Vergleichbarkeit zweier Berichte). */
    public record PlayerSpot(String name, String dimension, int x, int y, int z) {
    }

    /** @return die Dimension oder null */
    public DimensionCost dimension(String id) {
        for (DimensionCost d : dimensions) {
            if (d.id().equals(id)) {
                return d;
            }
        }
        return null;
    }

    /**
     * Eine Dimension.
     *
     * @param msPerTick       gesamter Tick der Dimension (LevelTickEvent.Pre bis .Post)
     * @param vanillaMs       davon Vanilla-Tick (ServerLevel#tick)
     * @param preHandlersMs   davon LevelTickEvent.Pre-Handler anderer Mods
     * @param postHandlersMs  davon LevelTickEvent.Post-Handler anderer Mods
     * @param hotspotMs       gemessene Kosten in Chunks dieser Dimension (Entities, Block Entities, Block-Ticks)
     * @param verdict         Kurzurteil ("leer", "ohne Spieler, 25 Chunks ticken", "Spieler anwesend")
     * @param recommendations Empfehlungen (Text erst bei der Anzeige übersetzt)
     */
    public record DimensionCost(String id, double msPerTick, double share, double vanillaMs, double preHandlersMs,
                                double postHandlersMs, int players, List<String> playerNames, int loadedChunks,
                                int tickingChunks, int entities, int blockEntityTickers, int forcedChunks, double hotspotMs,
                                List<SourceSummary> sources, Txt verdict, List<Rec> recommendations) {
    }

    /**
     * Eine Empfehlung zu einer Dimension.
     *
     * @param source Schlüssel der Ticket-Quelle, auf die sie sich bezieht ({@link SourceSummary#key()}), sonst null
     */
    public record Rec(String source, Txt text) {
        @Override
        public String toString() {
            return text.get();
        }
    }

    /**
     * Eine Ticket-Quelle innerhalb einer Dimension.
     *
     * @param key   sprachunabhängiger Schlüssel ("forced", "start", "neoforge:…|ftbchunks:chunks" …)
     * @param label Anzeigename (Text erst bei der Anzeige übersetzt)
     */
    public record SourceSummary(String key, Txt label, String kind, String modId, String modName, int tickets, int bestLevel,
                                int tickingChunks, int loadedChunks, double chunkCostMs, List<String> examples) {
    }

    /**
     * Ein Hotspot: direkt benachbarte teure Kern-Chunks plus angrenzende günstigere Chunks.
     *
     * @param x            Mittelpunkt (Block-Koordinaten, nach Kosten gewichtet)
     * @param y            Höhe der teuersten Einzelmessung (Teleport-Ziel)
     * @param chunks       Anzahl Chunks im Cluster
     * @param mainType     teuerster Typ (Registry-ID)
     * @param mainInstances Ø Instanzen des teuersten Typs pro Tick (bei Block-Ticks: Ticks pro Sekunde)
     * @param mainCategory Kategorie des teuersten Typs ({@link Category}-Name)
     * @param patterns     erkannte Muster (Schlüssel "ticksleuth.pattern.…" mit Zahlen), leer = keins
     * @param verdictKind  {@link #VERDICT_TOO_MANY} (normale Kosten pro Instanz, aber viele), {@link #VERDICT_EXPENSIVE} oder null
     * @param topTypes     die teuersten Typen als Text
     * @param holders      Ticket-Quellen, die diesen Bereich laden (ohne Spieler)
     */
    public record Hotspot(String dimension, int x, int y, int z, int chunks, int minChunkX, int minChunkZ, int maxChunkX,
                          int maxChunkZ, double msPerTick, double share, String mainType, String mainCategory,
                          String mainMod, double mainInstances, double microsPerInstance, List<Txt> patterns,
                          String verdictKind, String nearestPlayer, double nearestDistance, List<Txt> topTypes,
                          List<Txt> holders) {

        public static final String VERDICT_TOO_MANY = "too_many";
        public static final String VERDICT_EXPENSIVE = "expensive_per_instance";

        /** @return erkannte Muster als Text ("; "-getrennt) oder null */
        public String patternText() {
            return patterns.isEmpty() ? null : Txt.join("; ", patterns).get();
        }

        /** @return erstes erkanntes Muster oder null */
        public Txt firstPattern() {
            return patterns.isEmpty() ? null : patterns.get(0);
        }

        /** @return Anzeigename der Kategorie des teuersten Typs */
        public String mainCategoryLabel() {
            try {
                return Category.valueOf(mainCategory).displayName();
            } catch (IllegalArgumentException e) {
                return mainCategory;
            }
        }

        /** @return Einschätzung in der aktuellen Sprache oder null */
        public String verdictLabel() {
            return verdictKind == null ? null : L.tr("ticksleuth.hotspot.verdict." + verdictKind);
        }
    }

    /** Dauerhaft geladene Chunks einer Quelle, über alle Dimensionen ({@code key} wie {@link SourceSummary#key()}). */
    public record SourceCost(String key, Txt label, String kind, String modName, int tickets, int tickingChunks,
                             int loadedChunks, double chunkCostMs, List<String> dimensions, List<String> examples) {
    }

    /**
     * Weltgenerierung im Fenster. Zeiten in ms über das ganze Fenster (CPU-Zeit aller Threads).
     *
     * @param seconds          Fensterlänge
     * @param featuresActive   ob der Feature-Mixin im Fenster aufgerufen wurde
     * @param samplerWorldgen  Sampler: Mods auf den Worldgen-/Chunk-Threads (ms über das Fenster)
     */
    public record WorldgenResult(double seconds, boolean featuresActive, List<WorldgenCost> features,
                                 List<WorldgenCost> structurePlace, List<WorldgenCost> structureStart,
                                 WorldgenCost chunkSave, WorldgenCost chunkLoad, Map<String, Double> samplerWorldgen,
                                 double samplerWorldgenThreadsMs) {
    }

    /**
     * @param serverMs   davon auf dem Server-Thread (blockiert das Spiel direkt)
     * @param maxMs      längste einzelne Platzierung (ohne GC-Pausen und ohne Zeit im Code anderer Mods)
     * @param foreignMs  1.0.1: Zeit im Code anderer Mods während dieser Platzierungen (nicht in totalMs) – z. B. ein Mixin,
     *                   das sofort Nachbar-Chunks lädt; 0 = keine festgestellt
     * @param foreignMod Anzeigename der Mod mit dem größten Teil von foreignMs oder null
     */
    public record WorldgenCost(String id, String modName, long calls, double totalMs, double serverMs, double avgMs,
                               double maxMs, double foreignMs, String foreignMod) {
    }
}
