package de.ticksleuth.instrument;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * Messung der Weltgenerierung und des Chunk-Speicherns/-Ladens (Phase 6).
 * <p>
 * Anders als die übrige Instrumentierung läuft das auf vielen Threads gleichzeitig (Vanilla-Worker,
 * C2ME-Worker, teils der Server-Thread). Deshalb: Startzeiten pro Thread in einem ThreadLocal-Array
 * (einmal pro Thread angelegt), Summen in {@link LongAdder}s. Neue Einträge (erstes Auftreten eines
 * Features/einer Struktur im Fenster) legen ein Objekt an, sonst keine Allokation.
 * <p>
 * Aktiv nur während eines Analysefensters ({@link #window} != null). Verschachtelte Aufrufe derselben
 * Art (z. B. ein Feature, das per placeWithBiomeCheck ein weiteres platziert) zählen nur außen.
 */
public final class WorldgenStats {

    /** Messarten (Index in das Thread-Array). */
    public static final int FEATURE = 0;
    public static final int STRUCTURE_PLACE = 1;
    public static final int STRUCTURE_START = 2;
    public static final int CHUNK_SAVE = 3;
    public static final int CHUNK_LOAD = 4;
    private static final int KINDS = 5;

    /** Beleg, dass die Mixins wirklich aufgerufen werden (unter C2ME nicht selbstverständlich). */
    public static volatile boolean featureHookSeen;
    public static volatile boolean structurePlaceHookSeen;
    public static volatile boolean structureStartHookSeen;
    public static volatile boolean chunkSaveHookSeen;
    public static volatile boolean chunkLoadHookSeen;

    /** Laufendes Fenster oder null. */
    private static volatile Window window;

    /** Pro Thread: [Art*2] = Startzeit, [Art*2+1] = Verschachtelungstiefe. */
    private static final ThreadLocal<long[]> STARTS = ThreadLocal.withInitial(() -> new long[KINDS * 2]);

    private WorldgenStats() {
    }

    /** Ein Eintrag (Feature, Struktur oder Chunk-IO-Topf). */
    public static final class Entry {
        public final Object key;
        public final LongAdder nanos = new LongAdder();
        public final LongAdder calls = new LongAdder();
        /** davon auf dem Server-Thread (blockiert das Spiel direkt) */
        public final LongAdder serverNanos = new LongAdder();
        public volatile long maxNanos;

        Entry(Object key) {
            this.key = key;
        }

        void add(long n, boolean server) {
            nanos.add(n);
            calls.increment();
            if (server) {
                serverNanos.add(n);
            }
            if (n > maxNanos) {
                maxNanos = n; // Rennen möglich, für ein Maximum unkritisch
            }
        }
    }

    /** Daten eines Fensters. */
    public static final class Window {
        public final ConcurrentHashMap<Object, Entry> features = new ConcurrentHashMap<>();
        public final ConcurrentHashMap<Object, Entry> structurePlace = new ConcurrentHashMap<>();
        public final ConcurrentHashMap<Object, Entry> structureStart = new ConcurrentHashMap<>();
        public final Entry chunkSave = new Entry("save");
        public final Entry chunkLoad = new Entry("load");
        public final long startNanos = System.nanoTime();
        public volatile long endNanos;
    }

    /** Startet ein Fenster (Server-Thread, zusammen mit der Instrumentierung). */
    public static void begin() {
        window = new Window();
    }

    /** Beendet das Fenster und gibt seine Daten zurück (null, wenn keins lief). */
    public static Window end() {
        Window w = window;
        window = null;
        if (w != null) {
            w.endNanos = System.nanoTime();
        }
        return w;
    }

    // ------------------------------------------------------------- Hooks

    public static void start(int kind) {
        if (window == null) {
            return;
        }
        long[] s = STARTS.get();
        if (s[kind * 2 + 1]++ == 0) {
            s[kind * 2] = System.nanoTime();
        }
    }

    /**
     * @param key Feature- bzw. Strukturobjekt (bei Chunk-IO ignoriert)
     */
    public static void end(int kind, Object key) {
        Window w = window;
        long[] s;
        if (w == null) {
            // Fenster während des Aufrufs beendet: Tiefe trotzdem abbauen, sonst bliebe sie hängen
            s = STARTS.get();
            if (s[kind * 2 + 1] > 0) {
                s[kind * 2 + 1]--;
            }
            return;
        }
        s = STARTS.get();
        long depth = s[kind * 2 + 1];
        if (depth <= 0) {
            return; // Start lag vor dem Fenster
        }
        s[kind * 2 + 1] = depth - 1;
        if (depth != 1) {
            return; // innerer, verschachtelter Aufruf
        }
        long n = System.nanoTime() - s[kind * 2];
        boolean server = Thread.currentThread().threadId() == Instrumentation.serverThreadId();
        Entry e;
        switch (kind) {
            case FEATURE -> e = entry(w.features, key);
            case STRUCTURE_PLACE -> e = entry(w.structurePlace, key);
            case STRUCTURE_START -> e = entry(w.structureStart, key);
            case CHUNK_SAVE -> e = w.chunkSave;
            default -> e = w.chunkLoad;
        }
        e.add(n, server);
    }

    private static Entry entry(ConcurrentHashMap<Object, Entry> map, Object key) {
        if (key == null) {
            key = "?";
        }
        Entry e = map.get(key);
        if (e == null) {
            e = map.computeIfAbsent(key, Entry::new);
        }
        return e;
    }
}
