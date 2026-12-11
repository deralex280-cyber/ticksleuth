package de.ticksleuth.instrument;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;

import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Rohdaten eines Profiling-Fensters. Wird ausschließlich vom Server-Thread beschrieben und erst
 * nach dem Ende des Fensters (wenn niemand mehr schreibt) an die Auswertung übergeben.
 * <p>
 * Lookups über {@link IdentityHashMap} allozieren nichts; nur das erste Auftreten eines Typs
 * legt ein {@link TypeStats}-Objekt an.
 */
public final class ProfileData {

    /** Wozu das Fenster gedient hat. */
    public enum Kind { LAG, MANUAL, NORMAL_SAMPLE, CLIENT }

    public final Kind kind;
    public final long startNanos;
    public long endNanos;
    /** Anzahl Server-Ticks im Fenster. */
    public int serverTicks;
    /** Summe der Server-Tick-Dauer im Fenster. */
    public long serverTickNanos;

    @SuppressWarnings("unchecked")
    private final IdentityHashMap<Object, TypeStats>[] byCategory = new IdentityHashMap[Category.values().length];
    /** Dimension → {gesamt, Ticks, Pre-Handler, Post-Handler} in ns (siehe Instrumentation, Dimensionen). */
    private final IdentityHashMap<ResourceKey<Level>, long[]> levelNanos = new IdentityHashMap<>();
    /** Dimension → (Chunk-Position als long → Kosten). Phase 6: räumliche Hotspots. */
    private final IdentityHashMap<ResourceKey<Level>, Long2ObjectOpenHashMap<ChunkCost>> chunks = new IdentityHashMap<>();
    private ResourceKey<Level> lastChunkDim;
    private Long2ObjectOpenHashMap<ChunkCost> lastChunkMap;
    /** Einzelne teure Entities (Contraptions, Bosse …), Schlüssel = Entity-ID. */
    private final Int2ObjectOpenHashMap<EntityCost> expensiveEntities = new Int2ObjectOpenHashMap<>();
    /** Ab dieser Tick-Dauer wird eine einzelne Entity gesondert verfolgt. */
    static final long EXPENSIVE_ENTITY_NANOS = 100_000;
    /** Obergrenze, damit tausende teure Mobs den Speicher nicht füllen. */
    private static final int MAX_EXPENSIVE_ENTITIES = 2000;

    /**
     * Ortsdaten (Chunks, Einzel-Entities) werden nur in jedem {@code SPATIAL_STRIDE}-ten Tick erfasst
     * (spart ~3/4 des Zusatzaufwands); bei der Auswertung wird mit diesem Faktor hochgerechnet.
     */
    public static final int SPATIAL_STRIDE = 4;
    /** true in Ticks, in denen Ortsdaten erfasst werden (vom Server-Thread zu Tickbeginn gesetzt). */
    boolean spatialTick;
    /** Anzahl Ticks mit Ortsdaten (für die Hochrechnung). */
    public int spatialTicks;

    /** Spielzeit der Overworld (Level#getDayTime) beim Start, -1 = unbekannt (8c: Tageszeit macht Vergleiche unfair). */
    public volatile long dayTimeStart = -1;
    /** Welt-Momentaufnahme am Ende des Fensters (Server-Thread), gesetzt vom Lag-Detektor. */
    public volatile de.ticksleuth.environment.WorldScan worldScan;
    /** Weltgenerierungs-Messung des Fensters (oder null). */
    public volatile WorldgenStats.Window worldgen;

    /**
     * Kosten eines Chunks im Fenster. Felder werden nur vom Server-Thread geschrieben.
     */
    public static final class ChunkCost {
        public final long pos;
        public final long[] nanos = new long[Category.values().length];
        public final long[] calls = new long[Category.values().length];
        /** Typ → {ns, Aufrufe} */
        public final IdentityHashMap<Object, long[]> types = new IdentityHashMap<>(8);
        /** Y-Koordinate der teuersten Einzelmessung (Ziel für Teleport) */
        public int y;
        long maxNanos;

        ChunkCost(long pos) {
            this.pos = pos;
        }

        public long totalNanos() {
            long t = 0;
            for (long n : nanos) {
                t += n;
            }
            return t;
        }
    }

    /** Eine einzelne, teure Entity. */
    public static final class EntityCost {
        public final Entity entity;
        public final ResourceKey<Level> dimension;
        public long nanos;
        public long calls;
        public long maxNanos;
        /** 1.0.1: Ende der längsten Messung (System.nanoTime) */
        public long maxEndNanos;

        EntityCost(Entity entity, ResourceKey<Level> dimension) {
            this.entity = entity;
            this.dimension = dimension;
        }
    }

    ProfileData(Kind kind, long startNanos) {
        this.kind = kind;
        this.startNanos = startNanos;
        for (int i = 0; i < byCategory.length; i++) {
            byCategory[i] = new IdentityHashMap<>();
        }
    }

    /** @param endNanos System.nanoTime() am Ende der Messung (für die GC-Korrektur des Maximums) */
    void add(Category category, Object type, Class<?> sampleClass, long nanos, long endNanos) {
        IdentityHashMap<Object, TypeStats> map = byCategory[category.ordinal()];
        TypeStats stats = map.get(type);
        if (stats == null) {
            stats = new TypeStats(type, sampleClass);
            map.put(type, stats);
        }
        stats.add(nanos, endNanos);
    }

    void addLevel(ResourceKey<Level> dimension, long nanos, long preHandlerNanos, long postHandlerNanos) {
        long[] v = levelNanos.get(dimension);
        if (v == null) {
            v = new long[4];
            levelNanos.put(dimension, v);
        }
        v[0] += nanos;
        v[1]++;
        v[2] += preHandlerNanos;
        v[3] += postHandlerNanos;
    }

    /** Ordnet eine Messung zusätzlich ihrem Chunk zu (keine Allokation außer beim ersten Mal pro Chunk/Typ). */
    void addChunk(ResourceKey<Level> dimension, long chunkPos, int y, Category category, Object type, long nanos) {
        if (!spatialTick) {
            return;
        }
        Long2ObjectOpenHashMap<ChunkCost> map;
        if (dimension == lastChunkDim) {
            map = lastChunkMap;
        } else {
            map = chunks.get(dimension);
            if (map == null) {
                map = new Long2ObjectOpenHashMap<>();
                chunks.put(dimension, map);
            }
            lastChunkDim = dimension;
            lastChunkMap = map;
        }
        ChunkCost c = map.get(chunkPos);
        if (c == null) {
            c = new ChunkCost(chunkPos);
            map.put(chunkPos, c);
        }
        int i = category.ordinal();
        if (nanos > c.maxNanos) {
            c.maxNanos = nanos;
            c.y = y;
        }
        c.nanos[i] += nanos;
        c.calls[i]++;
        long[] t = c.types.get(type);
        if (t == null) {
            t = new long[2];
            c.types.put(type, t);
        }
        t[0] += nanos;
        t[1]++;
    }

    /** Verfolgt eine einzelne Entity, sobald ein Tick von ihr teuer war (dann alle weiteren Ticks). */
    void addEntity(Entity entity, ResourceKey<Level> dimension, long nanos, long endNanos) {
        if (!spatialTick) {
            return;
        }
        EntityCost e = expensiveEntities.get(entity.getId());
        if (e == null) {
            if (nanos < EXPENSIVE_ENTITY_NANOS || expensiveEntities.size() >= MAX_EXPENSIVE_ENTITIES) {
                return;
            }
            e = new EntityCost(entity, dimension);
            expensiveEntities.put(entity.getId(), e);
        }
        e.nanos += nanos;
        e.calls++;
        if (nanos > e.maxNanos) {
            e.maxNanos = nanos;
            e.maxEndNanos = endNanos;
        }
    }

    /** @return Dimension → Chunk-Kosten (nur nach Ende des Fensters lesen) */
    public Map<ResourceKey<Level>, Long2ObjectOpenHashMap<ChunkCost>> chunks() {
        return chunks;
    }

    /** @return einzeln verfolgte teure Entities (nur nach Ende des Fensters lesen) */
    public Int2ObjectOpenHashMap<EntityCost> expensiveEntities() {
        return expensiveEntities;
    }

    /** @return Messwerte einer Kategorie (nur nach Ende des Fensters lesen) */
    public Map<Object, TypeStats> stats(Category category) {
        return byCategory[category.ordinal()];
    }

    /** @return Anzahl aller Messpunkte im Fenster (für die Overhead-Schätzung) */
    public long totalMeasurements() {
        long sum = 0;
        for (IdentityHashMap<Object, TypeStats> map : byCategory) {
            for (TypeStats s : map.values()) {
                sum += s.calls;
            }
        }
        for (long[] v : levelNanos.values()) {
            sum += v[1];
        }
        return sum;
    }

    /** @return Dimension → {ns gesamt, Ticks, ns Pre-Handler, ns Post-Handler} (nur nach Ende des Fensters lesen) */
    public Map<ResourceKey<Level>, long[]> levelNanos() {
        return levelNanos;
    }
}
