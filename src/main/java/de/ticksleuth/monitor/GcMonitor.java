package de.ticksleuth.monitor;

import com.sun.management.GarbageCollectionNotificationInfo;
import com.sun.management.GcInfo;
import de.ticksleuth.TickSleuth;

import javax.management.Notification;
import javax.management.NotificationEmitter;
import javax.management.NotificationListener;
import javax.management.openmbean.CompositeData;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Überwacht Garbage-Collection-Pausen über JMX-Benachrichtigungen der GC-MXBeans.
 * <p>
 * Die JVM ruft den Listener in einem eigenen Thread auf; die Daten landen in einem kleinen,
 * synchronisierten Ringpuffer. GCs passieren höchstens einige Male pro Sekunde, deshalb ist
 * die Synchronisation hier unkritisch. Beans mit "Cycles" im Namen (ZGC, Shenandoah) melden
 * nebenläufige Zyklen statt Pausen und werden ignoriert.
 */
public final class GcMonitor {

    /**
     * Eine GC-Pause.
     *
     * @param nanoTime      System.nanoTime() beim Eintreffen der Meldung
     * @param epochMillis   Endzeit der GC (Unix-Zeit in ms)
     * @param gcName        z. B. "G1 Young Generation"
     * @param action        z. B. "end of minor GC"
     * @param cause         z. B. "G1 Evacuation Pause"
     * @param durationMs    Dauer der Pause
     * @param heapBefore    Heap-Belegung vorher (Bytes)
     * @param heapAfter     Heap-Belegung nachher (Bytes)
     * @param heapMax       maximaler Heap (Bytes)
     * @param lagMs         1.0.1: RuntimeMXBean#getUptime() beim Eintreffen minus GcInfo#getEndTime() – Grundlage für
     *                      {@link #pauseIntervals} (Zustellverzögerung plus fester Uhren-Versatz, siehe {@link #minLagMs})
     */
    public record GcEvent(long nanoTime, long epochMillis, String gcName, String action, String cause,
                          long durationMs, long heapBefore, long heapAfter, long heapMax, long lagMs) {

        /** @return Heap-Belegung nach der GC in Prozent des Maximums */
        public int heapAfterPercent() {
            return heapMax > 0 ? (int) (heapAfter * 100 / heapMax) : 0;
        }
    }

    /**
     * Wiederverwendbarer Ergebnis-Container für {@link #collect}, damit die sekündliche
     * Abfrage nichts alloziert.
     */
    public static final class Window {
        public int count;
        public long pauseMs;
        public long maxPauseMs;
        public int maxHeapAfterPercent;

        void reset() {
            count = 0;
            pauseMs = 0;
            maxPauseMs = 0;
            maxHeapAfterPercent = 0;
        }
    }

    private static final int CAPACITY = 512;
    private static final GcEvent[] RING = new GcEvent[CAPACITY];
    private static int next;
    private static long total;
    private static volatile boolean installed;
    private static volatile GcEvent last;

    private static long jvmStartMillis;
    /**
     * Kleinster bisher gesehener {@link GcEvent#lagMs}. GcInfo-Zeiten zählen in HotSpot ab Management::init, getUptime() ab
     * os::init – der feste Versatz (gemessen ~22 ms) verschöbe jede Pause. Statt ihn zu kennen, wird das Ende jeder Pause am
     * Eintreffen ihrer Meldung festgemacht: lagMs = Versatz + Zustellverzögerung, das Minimum über alle Meldungen ≈ Versatz.
     * Gemessen (Testprogramm, G1, 222 Pausen gegen echte Stillstände eines Spin-Threads): höchstens 1,4 ms Abweichung.
     */
    private static long minLagMs = Long.MAX_VALUE;
    private static Set<String> heapPools = Set.of();

    private GcMonitor() {
    }

    /** Meldet den Listener bei allen GC-MXBeans an (einmal pro JVM). */
    /** Wer die Überwachung gerade braucht ("server" = Tick-Monitor, "client" = FPS-Monitor). */
    private static final Set<String> OWNERS = new HashSet<>();
    private static final NotificationListener LISTENER = GcMonitor::onNotification;
    private static final List<NotificationEmitter> EMITTERS = new ArrayList<>();

    /**
     * Teil B2: Die GC-Benachrichtigungen sind nur angemeldet, solange jemand sie braucht (Server-Monitor im Modus auto bzw. während
     * einer Messung, Client-FPS-Monitor). Im Modus "off" ist kein Listener angemeldet.
     */
    public static synchronized void setNeeded(String owner, boolean needed) {
        boolean changed = needed ? OWNERS.add(owner) : OWNERS.remove(owner);
        if (!changed) {
            return;
        }
        if (!OWNERS.isEmpty() && !installed) {
            install();
        } else if (OWNERS.isEmpty() && installed) {
            uninstall();
        }
    }

    /** @return true, wenn {@code owner} die Überwachung gerade braucht */
    public static synchronized boolean isNeededBy(String owner) {
        return OWNERS.contains(owner);
    }

    /** @return true, wenn die GC-Benachrichtigungen angemeldet sind */
    public static boolean isInstalled() {
        return installed;
    }

    private static void install() {
        installed = true;
        jvmStartMillis = ManagementFactory.getRuntimeMXBean().getStartTime();
        Set<String> pools = new HashSet<>();
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            if (pool.getType() == MemoryType.HEAP) {
                pools.add(pool.getName());
            }
        }
        heapPools = Set.copyOf(pools);

        List<String> watched = new ArrayList<>();
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            if (gc.getName().contains("Cycles")) {
                continue;
            }
            if (gc instanceof NotificationEmitter emitter) {
                emitter.addNotificationListener(LISTENER, null, null);
                EMITTERS.add(emitter);
                watched.add(gc.getName());
            }
        }
        TickSleuth.LOGGER.debug("[TickSleuth] GC monitoring active for: {}", watched);
    }

    private static void uninstall() {
        for (NotificationEmitter emitter : EMITTERS) {
            try {
                emitter.removeNotificationListener(LISTENER);
            } catch (Exception ignored) {
                // war nicht (mehr) angemeldet
            }
        }
        EMITTERS.clear();
        installed = false;
        TickSleuth.LOGGER.debug("[TickSleuth] GC monitoring stopped.");
    }

    private static void onNotification(Notification notification, Object handback) {
        if (!GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION.equals(notification.getType())) {
            return;
        }
        try {
            GarbageCollectionNotificationInfo info =
                    GarbageCollectionNotificationInfo.from((CompositeData) notification.getUserData());
            GcInfo gcInfo = info.getGcInfo();
            long before = heapSum(gcInfo.getMemoryUsageBeforeGc());
            long after = heapSum(gcInfo.getMemoryUsageAfterGc());
            long nowNanos = System.nanoTime();
            long lagMs = ManagementFactory.getRuntimeMXBean().getUptime() - gcInfo.getEndTime();
            GcEvent event = new GcEvent(nowNanos, jvmStartMillis + gcInfo.getEndTime(),
                    info.getGcName(), info.getGcAction(), info.getGcCause(), gcInfo.getDuration(),
                    before, after, Runtime.getRuntime().maxMemory(), lagMs);
            synchronized (GcMonitor.class) {
                minLagMs = Math.min(minLagMs, lagMs);
                RING[next] = event;
                next = (next + 1) % CAPACITY;
                total++;
            }
            last = event;
        } catch (RuntimeException e) {
            TickSleuth.LOGGER.debug("[TickSleuth] Cannot read GC notification", e);
        }
    }

    private static long heapSum(Map<String, MemoryUsage> usage) {
        long sum = 0;
        for (Map.Entry<String, MemoryUsage> e : usage.entrySet()) {
            if (heapPools.contains(e.getKey())) {
                sum += e.getValue().getUsed();
            }
        }
        return sum;
    }

    /**
     * Fasst alle GC-Pausen zusammen, deren Meldung nach {@code sinceNanos} eintraf.
     * Keine Allokation – das Ergebnis wird in {@code out} geschrieben.
     */
    public static synchronized void collect(long sinceNanos, Window out) {
        out.reset();
        int n = (int) Math.min(total, CAPACITY);
        for (int i = 1; i <= n; i++) {
            GcEvent e = RING[(next - i + CAPACITY) % CAPACITY];
            if (e.nanoTime() - sinceNanos < 0) {
                break; // ältere Einträge folgen nur noch
            }
            out.count++;
            out.pauseMs += e.durationMs();
            out.maxPauseMs = Math.max(out.maxPauseMs, e.durationMs());
            out.maxHeapAfterPercent = Math.max(out.maxHeapAfterPercent, e.heapAfterPercent());
        }
    }

    /** @return alle gespeicherten GC-Pausen seit {@code sinceNanos}, älteste zuerst (für Berichte). */
    public static synchronized List<GcEvent> eventsSince(long sinceNanos) {
        List<GcEvent> out = new ArrayList<>();
        int n = (int) Math.min(total, CAPACITY);
        for (int i = n; i >= 1; i--) {
            GcEvent e = RING[(next - i + CAPACITY) % CAPACITY];
            if (e.nanoTime() - sinceNanos >= 0) {
                out.add(e);
            }
        }
        return out;
    }

    /** @return die letzte GC-Pause oder null */
    public static GcEvent last() {
        return last;
    }

    // ----------------------------------------------- 1.0.1: Pausen aus Einzelmessungen herausrechnen

    /**
     * Stop-the-World-Pausen, die das Intervall [fromNanos, toNanos] berühren, als flaches Array {s0, e0, s1, e1, …}
     * (System.nanoTime). Grundlage für {@link #overlapNanos}: Eine GC-Pause hält alle Java-Threads an – fällt sie in eine
     * gemessene Entity-/Block-Entity-/Feature-Platzierung, steckt sie in deren Dauer. Im Fall eines Nutzers stand so ein Zombie
     * einer Mod mit "24,7 ms in einem Tick" im Bericht, obwohl es eine GC-Pause war.
     */
    public static synchronized long[] pauseIntervals(long fromNanos, long toNanos) {
        int n = (int) Math.min(total, CAPACITY);
        long[] tmp = new long[n * 2];
        int k = 0;
        for (int i = 1; i <= n; i++) {
            GcEvent e = RING[(next - i + CAPACITY) % CAPACITY];
            if (e.durationMs() <= 0) {
                continue;
            }
            // Ende = Eintreffen der Meldung minus deren Verzögerung über der kleinsten bisher gesehenen
            long end = e.nanoTime() - (e.lagMs() - minLagMs) * 1_000_000L;
            long start = end - e.durationMs() * 1_000_000L;
            if (end < fromNanos || start > toNanos) {
                continue;
            }
            tmp[k++] = start;
            tmp[k++] = end;
        }
        return java.util.Arrays.copyOf(tmp, k);
    }

    /**
     * @param pauses Ergebnis von {@link #pauseIntervals}
     * @return wie viele ns des Intervalls [fromNanos, toNanos] in GC-Pausen lagen (höchstens toNanos − fromNanos)
     */
    public static long overlapNanos(long[] pauses, long fromNanos, long toNanos) {
        long sum = 0;
        for (int i = 0; i + 1 < pauses.length; i += 2) {
            long s = Math.max(pauses[i], fromNanos);
            long e = Math.min(pauses[i + 1], toNanos);
            if (e > s) {
                sum += e - s;
            }
        }
        return Math.min(sum, Math.max(0, toNanos - fromNanos));
    }

    /**
     * Rechnet die GC-Pausen aus einer einzelnen Messung heraus. Nur für Messungen ab 2 ms – die Pausenzeiten sind auf ~1 ms
     * genau, bei kürzeren Messungen würde die Rundung mehr verfälschen als die Korrektur bringt.
     *
     * @param nanos    gemessene Dauer
     * @param endNanos System.nanoTime() am Ende der Messung (0 = unbekannt)
     * @return Dauer ohne GC-Pausen
     */
    public static long withoutPauses(long[] pauses, long nanos, long endNanos) {
        if (endNanos == 0 || nanos < 2_000_000L || pauses.length == 0) {
            return nanos;
        }
        return Math.max(0, nanos - overlapNanos(pauses, endNanos - nanos, endNanos));
    }
}
