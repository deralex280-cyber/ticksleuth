package de.ticksleuth.instrument;

import de.ticksleuth.attribution.ModKey;

import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.concurrent.atomic.LongAdder;

/**
 * Messung der Weltgenerierung und des Chunk-Speicherns/-Ladens (Phase 6).
 * <p>
 * Anders als die übrige Instrumentierung läuft das auf vielen Threads gleichzeitig (Vanilla-Worker,
 * C2ME-Worker, teils der Server-Thread). Deshalb: Zustand pro Thread in einem {@link ThreadState}
 * (einmal pro Thread angelegt), Summen in {@link LongAdder}s. Neue Einträge (erstes Auftreten eines
 * Features/einer Struktur im Fenster) legen ein Objekt an, sonst keine Allokation.
 * <p>
 * Aktiv nur während eines Analysefensters ({@link #window} != null). Verschachtelte Aufrufe derselben
 * Art (z. B. ein Feature, das per placeWithBiomeCheck ein weiteres platziert) zählen nur außen.
 * <p>
 * <b>1.0.1 – Zeit anderer Mods in einer Platzierung.</b> Die Messung ist Wanduhrzeit. Lädt eine andere Mod per Mixin mitten in
 * der Platzierung einen Nachbar-Chunk und wartet darauf (Fall eines Nutzers: Sable bei Schlamm-Features von Through Mud,
 * Spitzen von 181 ms), stand diese Zeit bisher beim Feature. Jetzt veröffentlicht jeder Thread, welche Platzierung gerade läuft
 * ({@link ThreadState#current}); die Worldgen-Sonde des Samplers ({@code sampler.WorldgenProbe}) schaut bei Platzierungen ab
 * 20 ms in den Stack und bucht Zeit im Code einer anderen Mod als "fremd" ({@link #addForeign}). Diese Zeit wird von der
 * Platzierung abgezogen und beim Eintrag unter der verursachenden Mod geführt ({@link Entry#foreignBy}).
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

    /** Alle Threads, die schon einmal gemessen haben (für die Worldgen-Sonde; tote Threads entfernt die Sonde). */
    private static final ConcurrentHashMap<Thread, ThreadState> THREADS = new ConcurrentHashMap<>();
    private static final ThreadLocal<ThreadState> STATE = ThreadLocal.withInitial(() -> {
        ThreadState s = new ThreadState(Thread.currentThread());
        THREADS.put(s.thread, s);
        return s;
    });

    private WorldgenStats() {
    }

    /** Zustand eines Threads. Felder ohne Sperre: geschrieben vom Thread selbst, gelesen von der Worldgen-Sonde. */
    public static final class ThreadState {
        public final Thread thread;
        /** [Art*2] = Startzeit, [Art*2+1] = Verschachtelungstiefe (nur der Thread selbst) */
        final long[] starts = new long[KINDS * 2];
        /** Schlüssel der laufenden äußeren Messung je Art (Feature, Struktur), sonst null */
        private final AtomicReferenceArray<Object> current = new AtomicReferenceArray<>(KINDS);
        /** Startzeit der laufenden äußeren Messung je Art – für die Sonde (veröffentlicht vor {@link #current}) */
        private final long[] currentStart = new long[KINDS];
        /** von der Sonde festgestellte Zeit im Code anderer Mods während der laufenden Messung (ns) */
        private final AtomicLongArray foreign = new AtomicLongArray(KINDS);
        /** Mod, der die Sonde diese Zeit zuletzt zugeordnet hat (geschrieben vor {@link #foreign}) */
        private final AtomicReferenceArray<ModKey> foreignMod = new AtomicReferenceArray<>(KINDS);
        /** nur Sonde: bis wann die laufende Messung schon ausgewertet ist (System.nanoTime) */
        public final long[] probedUntil = new long[KINDS];

        ThreadState(Thread thread) {
            this.thread = thread;
        }

        /** @return Schlüssel der laufenden äußeren Messung dieser Art oder null */
        public Object current(int kind) {
            return current.get(kind);
        }

        /** @return Startzeit der laufenden äußeren Messung (nur gültig, solange {@link #current} sie zeigt) */
        public long currentStart(int kind) {
            return currentStart[kind];
        }
    }

    /** Ein Eintrag (Feature, Struktur oder Chunk-IO-Topf). */
    public static final class Entry {
        public final Object key;
        public final LongAdder nanos = new LongAdder();
        public final LongAdder calls = new LongAdder();
        /** davon auf dem Server-Thread (blockiert das Spiel direkt) */
        public final LongAdder serverNanos = new LongAdder();
        public volatile long maxNanos;
        /** 1.0.1: Ende der längsten Messung (System.nanoTime) – um eine GC-Pause darin herauszurechnen */
        public volatile long maxEndNanos;
        /** 1.0.1: Zeit im Code anderer Mods während dieser Platzierungen (aus {@link #nanos} herausgerechnet) */
        public final ConcurrentHashMap<ModKey, LongAdder> foreignBy = new ConcurrentHashMap<>(2);

        Entry(Object key) {
            this.key = key;
        }

        void add(long n, boolean server, long endNanos) {
            nanos.add(n);
            calls.increment();
            if (server) {
                serverNanos.add(n);
            }
            if (n > maxNanos) {
                maxNanos = n; // Rennen möglich, für ein Maximum unkritisch
                maxEndNanos = endNanos;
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

    /** @return true, solange ein Fenster läuft */
    public static boolean active() {
        return window != null;
    }

    // ------------------------------------------------------------- Hooks

    /**
     * @param key Feature- bzw. Strukturobjekt (bei Chunk-IO null) – für die Worldgen-Sonde
     */
    public static void start(int kind, Object key) {
        if (window == null) {
            return;
        }
        ThreadState st = STATE.get();
        long[] s = st.starts;
        if (s[kind * 2 + 1]++ == 0) {
            long now = System.nanoTime();
            s[kind * 2] = now;
            if (key != null) {
                if (st.foreign.get(kind) != 0) {
                    st.foreign.set(kind, 0); // verspätete Sonden-Buchung der vorigen Platzierung verwerfen
                }
                st.currentStart[kind] = now;
                st.current.lazySet(kind, key); // Release: wer den Schlüssel sieht, sieht auch die Startzeit
            }
        }
    }

    /**
     * @param key Feature- bzw. Strukturobjekt (bei Chunk-IO ignoriert)
     */
    public static void end(int kind, Object key) {
        Window w = window;
        ThreadState st = STATE.get();
        long[] s = st.starts;
        if (w == null) {
            // Fenster während des Aufrufs beendet: Tiefe trotzdem abbauen, sonst bliebe sie hängen
            if (s[kind * 2 + 1] > 0 && --s[kind * 2 + 1] == 0) {
                clear(st, kind);
            }
            return;
        }
        long depth = s[kind * 2 + 1];
        if (depth <= 0) {
            return; // Start lag vor dem Fenster
        }
        s[kind * 2 + 1] = depth - 1;
        if (depth != 1) {
            return; // innerer, verschachtelter Aufruf
        }
        long now = System.nanoTime();
        long n = now - s[kind * 2];
        long foreign = Math.min(clear(st, kind), n);
        n -= foreign; // Zeit im Code anderer Mods gehört nicht zu diesem Feature
        boolean server = Thread.currentThread().threadId() == Instrumentation.serverThreadId();
        Entry e;
        switch (kind) {
            case FEATURE -> e = entry(w.features, key);
            case STRUCTURE_PLACE -> e = entry(w.structurePlace, key);
            case STRUCTURE_START -> e = entry(w.structureStart, key);
            case CHUNK_SAVE -> e = w.chunkSave;
            default -> e = w.chunkLoad;
        }
        e.add(n, server, now);
        if (foreign > 0) {
            // abziehen und gutschreiben am selben Ort mit demselben Wert – so kann nichts doppelt zählen
            ModKey mod = st.foreignMod.get(kind);
            if (mod != null) {
                e.foreignBy.computeIfAbsent(mod, k -> new LongAdder()).add(foreign);
            }
        }
    }

    /** Beendet die Veröffentlichung der laufenden Messung; @return von der Sonde gebuchte Fremdzeit (ns) */
    private static long clear(ThreadState st, int kind) {
        if (st.current.get(kind) != null) {
            st.current.lazySet(kind, null);
        }
        return st.foreign.get(kind) != 0 ? st.foreign.getAndSet(kind, 0) : 0;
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

    // ----------------------------------------------------- Worldgen-Sonde (1.0.1)

    /** @return alle bekannten Thread-Zustände (für die Sonde) */
    public static Collection<ThreadState> threads() {
        return THREADS.values();
    }

    /** Vergisst einen beendeten Thread. */
    public static void forget(ThreadState st) {
        THREADS.remove(st.thread, st);
    }

    /**
     * Sonde: {@code ns} der laufenden Messung {@code kind}/{@code key} (Beginn {@code start}) auf Thread {@code st} lagen im Code
     * von {@code mod} (nicht der Mod des Features bzw. der Struktur). Gebucht wird beim Thread; {@link #end} zieht die Zeit von
     * der Platzierung ab und schreibt sie dem Eintrag gut. Ist die Messung schon vorbei, verfällt die Buchung.
     */
    public static void addForeign(ThreadState st, int kind, Object key, long start, ModKey mod, long ns) {
        if (window == null || ns <= 0 || st.current.get(kind) != key || st.currentStart[kind] != start) {
            return;
        }
        st.foreignMod.set(kind, mod); // vor foreign: wer die Zeit sieht, sieht auch die Mod
        st.foreign.addAndGet(kind, ns);
    }
}
