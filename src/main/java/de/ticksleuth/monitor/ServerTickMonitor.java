package de.ticksleuth.monitor;

import de.ticksleuth.core.IntRingBuffer;
import de.ticksleuth.instrument.Instrumentation;
import net.minecraft.server.MinecraftServer;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Leichter Dauer-Monitor für den Server-Tick (läuft immer, ab Serverstart).
 * <p>
 * Pro Tick: zwei {@code System.nanoTime()}-Aufrufe, ein paar Additionen und ein Schreibzugriff
 * in einen primitiven Ringpuffer – keine Allokation, kein Boxing. Einmal pro Sekunde werden die
 * Werte zu einem Sekunden-Datensatz verdichtet und an den {@link ServerLagDetector} übergeben.
 * <p>
 * Gemessen wird von {@link ServerTickEvent.Pre} (Priorität HIGHEST) bis {@link ServerTickEvent.Post}
 * (Priorität LOWEST). Das umfasst {@code MinecraftServer#tickServer} fast vollständig, inklusive
 * aller Tick-Listener anderer Mods und des Autosaves. Arbeit ZWISCHEN den Ticks (z. B. Tasks, die
 * der Server beim Warten abarbeitet) erscheint nicht in der MSPT, wohl aber in den TPS.
 * <p>
 * Alle Methoden laufen auf dem Server-Thread; Lesezugriffe aus Befehlen ebenso.
 */
public final class ServerTickMonitor {

    /** 10 Minuten Tick-Verlauf bei 20 TPS. */
    public static final int TICK_CAPACITY = 20 * 60 * 10;
    /** 1 Stunde Sekunden-Verlauf. */
    public static final int SECOND_CAPACITY = 3600;

    private static final long SECOND_NANOS = 1_000_000_000L;

    /** Dauer jedes Ticks in µs. */
    static final IntRingBuffer TICK_MICROS = new IntRingBuffer(TICK_CAPACITY);
    /** Pro Sekunde: Ø Tick-Dauer in µs. */
    static final IntRingBuffer SEC_AVG_MICROS = new IntRingBuffer(SECOND_CAPACITY);
    /** Pro Sekunde: längster Tick in µs. */
    static final IntRingBuffer SEC_MAX_MICROS = new IntRingBuffer(SECOND_CAPACITY);
    /** Pro Sekunde: Anzahl Ticks. */
    static final IntRingBuffer SEC_TICKS = new IntRingBuffer(SECOND_CAPACITY);
    /** Pro Sekunde: tatsächlich vergangene Zeit in µs (≈ 1 s, bei Einfrieren mehr). */
    static final IntRingBuffer SEC_ELAPSED_MICROS = new IntRingBuffer(SECOND_CAPACITY);
    /** Pro Sekunde: Summe der GC-Pausen in ms. */
    static final IntRingBuffer SEC_GC_PAUSE_MS = new IntRingBuffer(SECOND_CAPACITY);

    private static final GcMonitor.Window GC_WINDOW = new GcMonitor.Window();

    private static MinecraftServer server;
    private static volatile long startedNanos;
    private static long tickStartNanos;
    private static long lastTickStartNanos;
    private static long lastTickDurationNanos;

    // Akkumulatoren der laufenden Sekunde
    private static long secondStartNanos;
    private static long secSumNanos;
    private static long secMaxNanos;
    private static int secTicks;

    private ServerTickMonitor() {
    }

    /** Setzt alle Werte zurück; bei jedem Serverstart (auch neuer Einzelspielerwelt) aufrufen. */
    public static void reset(MinecraftServer newServer) {
        server = newServer;
        startedNanos = System.nanoTime();
        tickStartNanos = 0;
        lastTickStartNanos = 0;
        lastTickDurationNanos = 0;
        resetSecond(0);
        TICK_MICROS.clear();
        SEC_AVG_MICROS.clear();
        SEC_MAX_MICROS.clear();
        SEC_TICKS.clear();
        SEC_ELAPSED_MICROS.clear();
        SEC_GC_PAUSE_MS.clear();
    }

    /**
     * Startet die Aufwärmzeit neu. Aufruf bei ServerStarted und – im Einzelspieler – wenn der
     * Besitzer der Welt beitritt: Erst dann werden die Chunks um den Spieler geladen/generiert,
     * was sonst fälschlich als Lag gewertet würde.
     */
    public static void restartWarmup() {
        startedNanos = System.nanoTime();
    }

    /**
     * Teil B2: Die Listener waren abgemeldet (Modus manual/off) und werden wieder angemeldet – die Lücke darf nicht als langer
     * Tick oder niedrige TPS zählen.
     */
    public static void resumeAfterGap() {
        secOwnNanos = 0;
        tickStartNanos = 0;
        lastTickStartNanos = 0;
        lastTickDurationNanos = 0;
        resetSecond(0);
    }

    // ------------------------------------------------------------ eigene Kosten (Teil B2, für /ticksleuth status)

    /** Eigene Rechenzeit der Tick-Listener in der laufenden Sekunde (ns). */
    private static long secOwnNanos;
    /** Eigene Kosten pro Tick in ns je Sekunde (nur Sekunden ohne Analyse), letzte 60 s. */
    private static final de.ticksleuth.core.IntRingBuffer OWN_NANOS_PER_TICK = new de.ticksleuth.core.IntRingBuffer(60);

    /**
     * @return eigene Kosten des Dauer-Monitors pro Tick in ms (Median der letzten 60 s ohne Analysen – robust gegen einzelne
     * Ausreißer, z. B. eine GC-Pause oder die JIT-Übersetzung direkt nach dem Anmelden) oder -1, wenn noch nicht gemessen
     */
    public static double ownCostMsPerTick() {
        int[] v = OWN_NANOS_PER_TICK.copyLast(OWN_NANOS_PER_TICK.size());
        if (v.length < 5) {
            return -1;
        }
        java.util.Arrays.sort(v);
        return v[v.length / 2] / 1_000_000.0;
    }

    /** Server läuft nicht mehr: keine Ticks auswerten. */
    public static void stop() {
        server = null;
    }

    private static void resetSecond(long now) {
        secondStartNanos = now;
        secSumNanos = 0;
        secMaxNanos = 0;
        secTicks = 0;
    }

    /** Teil B2: Aufrufe der beiden Tick-Listener (Nachweis für /ticksleuth monitor: im Modus off bleibt die Zahl stehen). */
    private static volatile long listenerCalls;

    public static long listenerCalls() {
        return listenerCalls;
    }

    /** Listener: Beginn des Server-Ticks (Priorität HIGHEST). */
    public static void onTickPre(ServerTickEvent.Pre event) {
        long now = System.nanoTime();
        listenerCalls++;
        if (lastTickStartNanos != 0) {
            long interval = now - lastTickStartNanos;
            // Einzelspieler-Pause: Der integrierte Server ruft dann keinen Tick auf. Eine große Lücke
            // bei kurzem Vortick ist daher eine Pause und kein Lag → angefangene Sekunde verwerfen.
            if (interval > SECOND_NANOS && lastTickDurationNanos < interval / 2
                    && server != null && !server.isDedicatedServer()) {
                resetSecond(now);
                ServerLagDetector.onPauseGap(interval);
            }
        }
        if (secondStartNanos == 0) {
            secondStartNanos = now;
        }
        lastTickStartNanos = now;
        tickStartNanos = now;
        Instrumentation.onServerTickStart(now);
        secOwnNanos += System.nanoTime() - now;
    }

    /** Listener: Ende des Server-Ticks (Priorität LOWEST). */
    public static void onTickPost(ServerTickEvent.Post event) {
        listenerCalls++;
        if (tickStartNanos == 0 || server == null) {
            return;
        }
        long now = System.nanoTime();
        long duration = now - tickStartNanos;
        lastTickDurationNanos = duration;
        TICK_MICROS.add(toMicros(duration));
        Instrumentation.onServerTick(duration);
        SelfTest.onTick(duration);
        de.ticksleuth.mob.MobDiag.onServerTick();
        secSumNanos += duration;
        secTicks++;
        if (duration > secMaxNanos) {
            secMaxNanos = duration;
        }
        long elapsed = now - secondStartNanos;
        if (elapsed >= SECOND_NANOS) {
            finishSecond(now, elapsed);
        }
        secOwnNanos += System.nanoTime() - now;
    }

    private static void finishSecond(long now, long elapsed) {
        int ticks = secTicks;
        // eigene Kosten nur aus Sekunden ohne Messung (eine Analyse kostet mehr – das ist der Messaufwand, nicht der Dauer-Monitor)
        if (ticks > 0 && !de.ticksleuth.core.Profiling.active) {
            OWN_NANOS_PER_TICK.add((int) Math.min(Integer.MAX_VALUE, secOwnNanos / ticks));
        }
        secOwnNanos = 0;
        double avgMs = secSumNanos / (double) ticks / 1_000_000.0;
        double maxMs = secMaxNanos / 1_000_000.0;
        SEC_AVG_MICROS.add(toMicros(secSumNanos / ticks));
        SEC_MAX_MICROS.add(toMicros(secMaxNanos));
        SEC_TICKS.add(ticks);
        SEC_ELAPSED_MICROS.add(toMicros(elapsed));
        GcMonitor.collect(secondStartNanos, GC_WINDOW);
        SEC_GC_PAUSE_MS.add((int) Math.min(Integer.MAX_VALUE, GC_WINDOW.pauseMs));
        double target = targetTps();
        Instrumentation.setTickBudget(target);
        double tps = Math.min(target, ticks * (double) SECOND_NANOS / elapsed);
        resetSecond(now);
        ServerLagDetector.onSecond(server, avgMs, maxMs, tps, ticks, GC_WINDOW, now);
    }

    private static int toMicros(long nanos) {
        return (int) Math.min(Integer.MAX_VALUE, nanos / 1000L);
    }

    // ------------------------------------------------------------ Abfragen

    /** @return Ziel-TPS (normal 20, mit /tick rate änderbar) */
    public static double targetTps() {
        MinecraftServer s = server;
        return s != null ? s.tickRateManager().tickrate() : 20.0;
    }

    /** @return Ø MSPT der letzten {@code ticks} Ticks in ms */
    public static double msptOverTicks(int ticks) {
        return TICK_MICROS.mean(ticks) / 1000.0;
    }

    /** @return Ø MSPT der letzten {@code seconds} Sekunden-Durchschnitte in ms */
    public static double msptOverSeconds(int seconds) {
        return SEC_AVG_MICROS.mean(seconds) / 1000.0;
    }

    /** @return TPS über die letzten {@code seconds} Sekunden (gedeckelt auf die Ziel-TPS) */
    public static double tps(int seconds) {
        long elapsed = SEC_ELAPSED_MICROS.sum(seconds);
        if (elapsed <= 0) {
            return targetTps();
        }
        return Math.min(targetTps(), SEC_TICKS.sum(seconds) * 1_000_000.0 / elapsed);
    }

    /** @return längster der letzten {@code ticks} Ticks in ms */
    public static double maxTickMsOverTicks(int ticks) {
        return TICK_MICROS.max(ticks) / 1000.0;
    }

    /** @return längster Tick der letzten {@code seconds} Sekunden in ms */
    public static double maxTickMs(int seconds) {
        return SEC_MAX_MICROS.max(seconds) / 1000.0;
    }

    /** @return Summe der GC-Pausen der letzten {@code seconds} Sekunden in ms */
    public static long gcPauseMs(int seconds) {
        return SEC_GC_PAUSE_MS.sum(seconds);
    }

    /** @return Anzahl bereits erfasster Sekunden (höchstens die Kapazität) */
    public static int recordedSeconds() {
        return SEC_AVG_MICROS.size();
    }

    /** @return Sekunden seit dem Serverstart */
    public static long secondsSinceStart() {
        return (System.nanoTime() - startedNanos) / SECOND_NANOS;
    }

    /** @return true, solange ein Server läuft und überwacht wird */
    public static boolean running() {
        return server != null && MonitorControl.ticking(); // Teil B2: in manual/off ohne Messung keine (veralteten) Live-Werte
    }

    /** Kopiert den Sekunden-Verlauf der letzten {@code seconds} Sekunden (für Berichte). */
    public static ServerTimeline timeline(int seconds) {
        return new ServerTimeline(
                SEC_AVG_MICROS.copyLast(seconds),
                SEC_MAX_MICROS.copyLast(seconds),
                SEC_TICKS.copyLast(seconds),
                SEC_ELAPSED_MICROS.copyLast(seconds),
                SEC_GC_PAUSE_MS.copyLast(seconds));
    }

    /**
     * Sekundenweiser Verlauf, älteste Sekunde zuerst; alle Arrays sind gleich lang.
     *
     * @param avgMsptMicros Ø Tick-Dauer in µs
     * @param maxTickMicros längster Tick in µs
     * @param ticks         Anzahl Ticks
     * @param elapsedMicros vergangene Zeit in µs
     * @param gcPauseMs     GC-Pausen in ms
     */
    public record ServerTimeline(int[] avgMsptMicros, int[] maxTickMicros, int[] ticks,
                                 int[] elapsedMicros, int[] gcPauseMs) {
    }
}
