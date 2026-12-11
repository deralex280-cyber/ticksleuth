package de.ticksleuth.sampler;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.i18n.Txt;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.core.TickSleuthWorker;
import de.ticksleuth.instrument.Instrumentation;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Eigener Stack-Sampler. Läuft nur, solange mindestens eine {@link SamplerSession} offen ist
 * (Lag-Analyse, manuelle Analyse, Normal-Stichprobe, Client-Analyse) – nie dauerhaft.
 * <p>
 * <b>Backends:</b>
 * <ul>
 *   <li><b>JFR</b> (Standard): CPU-Samples aller Threads; dazu eine leichte <b>Warte-Sonde</b>
 *       (ThreadMXBean, nur Server-Thread, im selben Intervall), die erfasst, worauf der Server-Thread
 *       wartet – JFR sieht wartende Threads nicht.</li>
 *   <li><b>ThreadMXBean</b> (Fallback, oder per Config): die Sonde sampelt alle ausgewählten Threads
 *       mit begrenzter Stack-Tiefe.</li>
 * </ul>
 * Start und Stopp laufen im TickSleuth-Worker, nie auf dem Server- oder Render-Thread (JFR braucht beim
 * ersten Start einige hundert Millisekunden).
 */
public final class StackSampler {

    private static final CopyOnWriteArrayList<SamplerSession> SESSIONS = new CopyOnWriteArrayList<>();
    private static final ThreadMXBean MX = ManagementFactory.getThreadMXBean();
    private static final AtomicLong PROBE_CALLS = new AtomicLong();
    private static final AtomicLong PROBE_NANOS = new AtomicLong();

    // Nur im Worker-Thread verändert (volatile: der Sonden-Thread liest mit)
    private static volatile JfrBackend jfr;
    /** Phase 10: Warte-Stacks des Server-Threads höchstens so oft holen (ms); dazwischen nur Wartezeit sammeln. */
    private static final long WAIT_STACK_MIN_MS = 50;
    /** Obergrenze für das Gewicht eines Warte-Stacks (nach langer Pause nicht eine Sekunde auf einen Stack legen). */
    private static final long WAIT_STACK_MAX_WEIGHT_MS = 200;
    private static long waitPendingMs;
    private static long lastWaitStackMillis;
    /** JFR lieferte in dieser Spielsitzung keine Samples des Server-Threads → im Modus "auto" gleich ThreadMXBean. */
    private static volatile boolean jfrUnusable;
    private static ScheduledExecutorService probe;
    private static volatile boolean running;

    private static volatile boolean probeAllThreads;
    private static volatile int intervalMs = 10;
    private static volatile int maxDepth = 128;
    private static volatile Txt backendName = Txt.literal("-");
    /** JFR läuft: dann pausiert die Warte-Sonde nur den Server-Thread-Zustand (für die Aufwandsschätzung). */
    private static volatile boolean jfrBackend;
    private static volatile boolean probeErrorLogged;

    // Fallback: Auswahl der zu sampelnden Threads (alle 2 s neu bestimmt; nur Sonden-Thread)
    private static long[] selectedIds = new long[0];
    private static long lastRescan;

    // Abdeckung des Server-Threads durch JFR (nur innerhalb von Ticks, dort ist die Sonde verlässlich):
    // JFR-Arbeitszeit (Samples × Periode) gegenüber der Zeit, in der die Sonde ihn laufen sah.
    private static final AtomicLong JFR_IN_TICK_MS = new AtomicLong();
    private static final AtomicLong PROBE_IN_TICK_MS = new AtomicLong();
    private static long lastCoverageCheck;
    private static volatile long probeAtLastCheck;
    private static volatile boolean adapting;
    private static volatile int jfrPeriodMs;
    private static volatile boolean jfrAdapted;
    /**
     * Automatisch verkürztes JFR-Intervall, gemerkt für die ganze Spielsitzung (0 = noch keins): Spätere
     * Analysen starten gleich damit statt erst nach einigen Sekunden – genauere Daten von Anfang an, und
     * der Selbsttest misst denselben Aufwand wie eine echte Analyse.
     */
    private static volatile int rememberedPeriodMs;

    private StackSampler() {
    }

    // ------------------------------------------------------------ Sitzungen

    /**
     * Öffnet eine Sitzung (aus Server- oder Render-Thread aufrufbar, kehrt sofort zurück).
     *
     * @return die Sitzung oder null, wenn der Sampler per Config abgeschaltet ist
     */
    public static SamplerSession start(SamplerSession.Scope scope) {
        if (!TickSleuthConfig.get(TickSleuthConfig.SAMPLER_ENABLED)) {
            return null;
        }
        SamplerSession session = new SamplerSession(scope, System.currentTimeMillis());
        SESSIONS.add(session);
        TickSleuthWorker.submit("Start sampler", () -> {
            ensureRunning();
            ensureNativeSamples();
            if (scope == SamplerSession.Scope.SERVER) {
                // Abdeckung nur aus der Zeit beurteilen, in der eine Server-Sitzung lief
                JFR_IN_TICK_MS.set(0);
                PROBE_IN_TICK_MS.set(0);
                probeAtLastCheck = 0;
                lastCoverageCheck = System.currentTimeMillis();
            }
            session.samplingStartMillis = System.currentTimeMillis();
            session.cpuStartMs = samplerCpuMs();
            session.probeCallsStart = PROBE_CALLS.get();
            session.probeNanosStart = PROBE_NANOS.get();
        });
        return session;
    }

    /**
     * Schließt eine Sitzung. Die Auswertung erfolgt im TickSleuth-Worker; Aufgaben, die danach im
     * Worker eingereiht werden, finden das Ergebnis in {@link SamplerSession#result()}.
     */
    public static void stop(SamplerSession session) {
        if (session == null) {
            return;
        }
        session.markEnd(System.currentTimeMillis());
        TickSleuthWorker.submit("Stop sampler", () -> {
            double cpu = samplerCpuMs() - session.cpuStartMs;
            SESSIONS.remove(session);
            if (SESSIONS.isEmpty()) {
                stopBackends(); // JFR liefert dabei noch ausstehende Samples aus
            }
            double treeMin = TickSleuthConfig.get(TickSleuthConfig.SAMPLER_TREE_MIN_PERCENT) / 100.0;
            session.setResult(session.build(backendName, intervalMs,
                    PROBE_CALLS.get() - session.probeCallsStart, PROBE_NANOS.get() - session.probeNanosStart,
                    Math.max(0, cpu), treeMin));
        });
    }

    static boolean hasSessions() {
        return !SESSIONS.isEmpty();
    }

    /** @return Beschreibung des aktuell bzw. zuletzt verwendeten Backends */
    public static Txt backendName() {
        return backendName;
    }

    // -------------------------------------------------------------- Backends

    private static void ensureRunning() {
        if (running) {
            return;
        }
        intervalMs = TickSleuthConfig.get(TickSleuthConfig.SAMPLER_INTERVAL_MS);
        maxDepth = TickSleuthConfig.get(TickSleuthConfig.SAMPLER_MAX_DEPTH);
        String mode = TickSleuthConfig.get(TickSleuthConfig.SAMPLER_BACKEND).toLowerCase(Locale.ROOT);
        Txt reason = Txt.of("ticksleuth.sampler.reason_config");
        boolean jfrOk = false;
        if (jfrUnusable && mode.equals("auto")) {
            reason = Txt.of("ticksleuth.sampler.reason_no_samples");
        } else if (!mode.equals("mxbean")) {
            try {
                int remembered = TickSleuthConfig.get(TickSleuthConfig.SAMPLER_ADAPTIVE_JFR) ? rememberedPeriodMs : 0;
                int start = remembered > 0 && remembered < intervalMs ? remembered : intervalMs;
                JfrBackend backend = new JfrBackend();
                backend.start(start, needNativeSamples());
                jfr = backend;
                jfrOk = true;
                jfrPeriodMs = start;
                jfrAdapted = start != intervalMs;
            } catch (Throwable t) {
                reason = Txt.literal(t.getClass().getSimpleName() + ": " + t.getMessage());
                TickSleuth.LOGGER.warn("[TickSleuth] JFR not available ({}), using ThreadMXBean as sampler.", reason.get(de.ticksleuth.i18n.Lang.EN));
            }
        }
        probeAllThreads = !jfrOk;
        if (!jfrOk) {
            jfrPeriodMs = intervalMs;
            jfrAdapted = false;
        }
        jfrBackend = jfrOk;
        backendName = jfrOk ? jfrBackendName() : Txt.of("ticksleuth.sampler.backend_mxbean", reason, maxDepth);
        selectedIds = new long[0];
        lastRescan = 0;
        JFR_IN_TICK_MS.set(0);
        PROBE_IN_TICK_MS.set(0);
        probeAtLastCheck = 0;
        lastCoverageCheck = System.currentTimeMillis();
        probe = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "TickSleuth-Sampler");
            t.setDaemon(true);
            return t;
        });
        probe.scheduleAtFixedRate(StackSampler::probeTick, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
        running = true;
        TickSleuth.LOGGER.debug("[TickSleuth] Stack sampler started: {}, interval {} ms.", backendName.get(de.ticksleuth.i18n.Lang.EN), intervalMs);
    }

    private static Txt jfrBackendName() {
        return Txt.of(jfrAdapted ? "ticksleuth.sampler.backend_jfr_adapted" : "ticksleuth.sampler.backend_jfr", jfrPeriodMs);
    }

    /** @return true, wenn das zuletzt gestartete Backend JFR ist (sonst ThreadMXBean) */
    public static boolean jfrBackend() {
        return jfrBackend;
    }

    /**
     * Sonden-Thread, alle 2 s: Erfasst JFR den Server-Thread in weniger als 40 % der Zeit, in der er
     * im Tick lief, wird JFR mit kürzerer Periode neu gestartet (bis sampler.jfrMinimumPeriodMs). Ursache: JFR
     * nimmt pro Periode nur wenige Threads auf; bei vielen beschäftigten Threads (C2ME, Sodium,
     * Mod-Threads) kommt der Server-Thread nur selten an die Reihe.
     */
    private static void checkCoverage(long now) {
        if (now - lastCoverageCheck < 2000 || adapting || jfr == null) {
            return;
        }
        lastCoverageCheck = now;
        // JFR liefert Samples mit ~1 s Verzögerung aus, die Sonde zählt sofort. Deshalb werden alle
        // bisher eingetroffenen JFR-Samples nur mit dem Sondenstand der VORIGEN Prüfung (2 s alt)
        // verglichen – das überschätzt die Abdeckung eher, ein Fehlalarm ist so ausgeschlossen.
        long probeMs = probeAtLastCheck;
        probeAtLastCheck = PROBE_IN_TICK_MS.get();
        long jfrMs = JFR_IN_TICK_MS.get();
        if (probeMs < 500) {
            return; // zu wenig Tick-Zeit beobachtet (Anlauf, Leerlauf) – kein Urteil möglich
        }
        // Phase 10: JFR läuft, liefert für den Server-Thread aber gar nichts (eingeschränkte JVM, JFR-Ereignis abgeschaltet)
        // → im Modus "auto" auf ThreadMXBean wechseln, statt die ganze Analyse ohne Stack-Daten zu lassen
        if (jfrMs == 0 && probeMs >= 2000
                && !"jfr".equalsIgnoreCase(TickSleuthConfig.get(TickSleuthConfig.SAMPLER_BACKEND))) {
            adapting = true;
            TickSleuthWorker.submit("Sampler fallback", StackSampler::fallbackToMxBean);
            return;
        }
        // Phase 10: Verkürzen nur auf Wunsch (direkt gemessen: JFR alle 4 ms hält den Server-Thread ~6× so lange an wie alle 10 ms)
        if (!TickSleuthConfig.get(TickSleuthConfig.SAMPLER_ADAPTIVE_JFR)) {
            return;
        }
        double coverage = Math.min(1, jfrMs / (double) probeMs);
        int minPeriod = Math.min(intervalMs, TickSleuthConfig.get(TickSleuthConfig.SAMPLER_JFR_MIN_PERIOD_MS));
        // Schwache Hardware (≤ 4 Threads): JFR nicht unter 5 ms – die Sampler-Threads würden dort
        // spürbar CPU wegnehmen
        if (Runtime.getRuntime().availableProcessors() <= 4) {
            minPeriod = Math.min(intervalMs, Math.max(minPeriod, 5));
        }
        int current = jfrPeriodMs;
        if (coverage >= 0.4 || current <= minPeriod) {
            return;
        }
        // Ziel: etwa 60 % Abdeckung bezogen auf das Grund-Intervall
        int target = Math.max(minPeriod, (int) Math.floor(current * coverage / 0.6));
        if (target >= current) {
            return;
        }
        adapting = true;
        TickSleuthWorker.submit("Adjust JFR interval", () -> {
            try {
                if (!running || jfr == null) {
                    return;
                }
                // Erst den neuen Stream starten, dann den alten stoppen: schlägt der Start fehl, läuft
                // der alte weiter. (Kurze Überlappung: doppelte Samples gleichen sich in der Hochrechnung aus.)
                JfrBackend old = jfr;
                JfrBackend backend = new JfrBackend();
                backend.start(target, old.nativeSamples());
                jfr = backend;
                old.stop();
                jfrPeriodMs = target;
                jfrAdapted = true;
                rememberedPeriodMs = target;
                backendName = jfrBackendName();
                TickSleuth.LOGGER.debug("[TickSleuth] JFR captured the server thread in only {}% of its run time – "
                        + "JFR interval shortened from {} to {} ms.", Math.round(coverage * 100), current, target);
            } catch (Throwable t) {
                TickSleuth.LOGGER.warn("[TickSleuth] Restarting JFR with a shorter interval failed: {}", t.toString());
            } finally {
                JFR_IN_TICK_MS.set(0);
                PROBE_IN_TICK_MS.set(0);
                probeAtLastCheck = 0;
                adapting = false;
            }
        });
    }

    /** Worker: JFR beenden und ab sofort alle ausgewählten Threads per ThreadMXBean sampeln. */
    private static void fallbackToMxBean() {
        try {
            JfrBackend old = jfr;
            jfr = null;
            jfrUnusable = true;
            probeAllThreads = true;
            jfrPeriodMs = intervalMs;
            jfrAdapted = false;
            jfrBackend = false;
            backendName = Txt.of("ticksleuth.sampler.backend_mxbean", Txt.of("ticksleuth.sampler.reason_no_samples"), maxDepth);
            if (old != null) {
                old.stop();
            }
            TickSleuth.LOGGER.warn("[TickSleuth] JFR delivered no samples of the server thread – the sampler now uses ThreadMXBean.");
        } catch (Throwable t) {
            TickSleuth.LOGGER.debug("[TickSleuth] Stopping JFR during fallback failed", t);
        } finally {
            adapting = false;
        }
    }

    /** @return true, wenn eine Server-Sitzung läuft (Analyse, Normal-Stichprobe, Mob-Diagnose, Selbsttest) */
    private static boolean anyServerSession() {
        for (SamplerSession s : SESSIONS) {
            if (s.scope == SamplerSession.Scope.SERVER) {
                return true;
            }
        }
        return false;
    }

    /** Native Samples braucht nur eine Client-Analyse (Render-Thread: OpenGL-Treiber, VSync). */
    private static boolean needNativeSamples() {
        for (SamplerSession s : SESSIONS) {
            if (s.scope == SamplerSession.Scope.CLIENT) {
                return true;
            }
        }
        return false;
    }

    /** Worker: startet JFR mit nativen Samples neu, wenn eine Client-Sitzung dazukommt. */
    private static void ensureNativeSamples() {
        JfrBackend current = jfr;
        if (!running || current == null || current.nativeSamples() || !needNativeSamples()) {
            return;
        }
        try {
            JfrBackend backend = new JfrBackend();
            backend.start(current.periodMs(), true);
            jfr = backend;
            current.stop();
        } catch (Throwable t) {
            TickSleuth.LOGGER.warn("[TickSleuth] Restarting JFR with native samples failed: {}", t.toString());
        }
    }

    private static void stopBackends() {
        if (!running) {
            return;
        }
        running = false;
        JfrBackend.clearCache();
        if (jfr != null) {
            try {
                jfr.stop();
            } catch (Throwable t) {
                TickSleuth.LOGGER.debug("[TickSleuth] Stopping JFR failed", t);
            }
            jfr = null;
        }
        if (probe != null) {
            probe.shutdownNow();
            try {
                probe.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            probe = null;
        }
    }

    // ---------------------------------------------------------------- Sonde

    private static void probeTick() {
        if (SESSIONS.isEmpty()) {
            return;
        }
        try {
            long now = System.currentTimeMillis();
            if (probeAllThreads) {
                probeAll(now);
            } else if (anyServerSession()) {
                // Warte-Sonde und JFR-Abdeckung betreffen nur den Server-Thread – bei einer reinen Client-Analyse (Einzelspieler)
                // verwirft der JFR-Handler dessen Samples; vorher hielt die Abdeckungsprüfung das für "JFR liefert nichts" und
                // schaltete für die ganze Sitzung auf ThreadMXBean um (Modpack-Test 27.11.2026).
                probeServerWaits(now);
                checkCoverage(now);
            }
            // 1.0.1: lange Feature-/Struktur-Platzierungen – wartet oder arbeitet der Thread gerade im Code einer anderen Mod?
            if (anyServerSession()) {
                long spent = WorldgenProbe.tick(MX, maxDepth);
                if (spent > 0) {
                    PROBE_NANOS.addAndGet(spent);
                }
            }
        } catch (Throwable t) {
            if (!probeErrorLogged) {
                probeErrorLogged = true;
                TickSleuth.LOGGER.warn("[TickSleuth] Sampler probe failed: {}", t.toString());
            }
        }
    }

    /** JFR-Modus: nur den Server-Thread prüfen und nur wartende Zustände aufnehmen. */
    private static void probeServerWaits(long now) {
        long id = Instrumentation.serverThreadId();
        if (id <= 0) {
            return;
        }
        // Schritt 1: nur den Zustand lesen (ohne Stack – hält den Thread nicht an)
        long t0 = System.nanoTime();
        ThreadInfo state = MX.getThreadInfo(id, 0);
        PROBE_NANOS.addAndGet(System.nanoTime() - t0);
        PROBE_CALLS.incrementAndGet();
        if (state == null) {
            return;
        }
        if (state.getThreadState() == Thread.State.RUNNABLE) {
            // Läuft: Arbeit erfasst JFR; hier nur zählen (Maßstab für die Hochrechnung). Nur Zeit
            // innerhalb von Ticks ist verlässlich – zwischen den Ticks wartet der Server-Thread teils
            // aktiv (Thread.yield in waitForTasks) und erscheint dabei ebenfalls als RUNNABLE.
            boolean inTick = Instrumentation.inServerTick();
            if (inTick) {
                PROBE_IN_TICK_MS.addAndGet(intervalMs);
            }
            for (SamplerSession s : SESSIONS) {
                if (s.scope == SamplerSession.Scope.SERVER) {
                    s.noteServerRunnable(now, inTick);
                }
            }
            return;
        }
        // Phase 10: planmäßiges Warten auf den nächsten Tick (innerhalb des Tick-Budgets) kostet keine TPS – keinen Stack
        // holen. Vorher wurde hier bei 20 ms MSPT ~60 % der Zeit alle 10 ms ein Stack geholt und als Leerlauf verworfen.
        if (Instrumentation.idleWithinBudget(System.nanoTime())) {
            return;
        }
        // Schritt 2: Thread wartet (im Tick oder hinter dem Zeitplan) – Stack lesen, aber höchstens alle WAIT_STACK_MIN_MS:
        // Ein Stack-Abruf hält die JVM kurz an (im großen Modpack über 150 Threads). Die dazwischen beobachtete Wartezeit geht
        // als Gewicht an den nächsten Stack (Wartezeiten sind meist lang, z. B. Chunk laden – die Verteilung bleibt richtig).
        waitPendingMs += intervalMs;
        if (now - lastWaitStackMillis < WAIT_STACK_MIN_MS) {
            return;
        }
        ThreadInfo info = MX.getThreadInfo(id, maxDepth);
        if (info == null) {
            return;
        }
        int weight = (int) Math.min(waitPendingMs, WAIT_STACK_MAX_WEIGHT_MS);
        waitPendingMs = 0;
        lastWaitStackMillis = now;
        StackTraceElement[] st = info.getStackTrace();
        FrameInfo[] frames = resolve(st);
        dispatch(info.getThreadName(), id, frames, frames.length, st.length >= maxDepth, true, now, false, false, weight);
    }

    /** Fallback: alle ausgewählten Threads sampeln (Arbeit und Warten). */
    private static void probeAll(long now) {
        if (now - lastRescan > 2000) {
            lastRescan = now;
            long serverId = Instrumentation.serverThreadId();
            List<Long> ids = new ArrayList<>();
            for (ThreadInfo ti : MX.getThreadInfo(MX.getAllThreadIds(), 0)) {
                if (ti != null && ThreadGroups.classify(ti.getThreadName(), ti.getThreadId(), serverId) != null) {
                    ids.add(ti.getThreadId());
                }
            }
            selectedIds = ids.stream().mapToLong(Long::longValue).toArray();
        }
        if (selectedIds.length == 0) {
            return;
        }
        long t0 = System.nanoTime();
        ThreadInfo[] infos = MX.getThreadInfo(selectedIds, maxDepth);
        PROBE_NANOS.addAndGet(System.nanoTime() - t0);
        PROBE_CALLS.incrementAndGet();
        for (ThreadInfo info : infos) {
            if (info == null) {
                continue;
            }
            StackTraceElement[] st = info.getStackTrace();
            FrameInfo[] frames = resolve(st);
            boolean waiting = info.getThreadState() != Thread.State.RUNNABLE || (frames.length > 0 && frames[0].waitPrimitive());
            dispatch(info.getThreadName(), info.getThreadId(), frames, frames.length, st.length >= maxDepth, waiting, now,
                    false, false, intervalMs);
        }
    }

    private static FrameInfo[] resolve(StackTraceElement[] st) {
        FrameInfo[] frames = new FrameInfo[st.length];
        for (int i = 0; i < st.length; i++) {
            frames[i] = FrameResolver.resolve(st[i].getClassName(), st[i].getMethodName(), null);
        }
        return frames;
    }

    // ------------------------------------------------------------- Verteilen

    /**
     * Verteilt ein Sample an alle passenden Sitzungen.
     *
     * @param weightMs Gewicht des Samples (Periode der Quelle: JFR-Periode bzw. Sonden-Intervall)
     */
    /**
     * Phase 10: Schnelltest vor dem Auflösen eines JFR-Stacks – braucht irgendeine laufende Sitzung diese Gruppe? (Client-Threads
     * in einer reinen Server-Analyse, native Samples außerhalb des Render-Threads … werden sonst erst nach dem Auflösen verworfen.)
     */
    static boolean anyAccepts(String group, boolean nativeSample) {
        if (nativeSample && !group.equals(ThreadGroups.RENDER)) {
            return false;
        }
        for (SamplerSession s : SESSIONS) {
            if (s.accepts(group)) {
                return true;
            }
        }
        return false;
    }

    static void dispatch(String threadName, long threadId, FrameInfo[] frames, int count, boolean truncated,
                         boolean waiting, long timeMillis, boolean fromJfr, boolean nativeSample, int weightMs) {
        String group = ThreadGroups.classifyCached(threadName, threadId, Instrumentation.serverThreadId());
        if (group == null && fromJfr) {
            group = ThreadGroups.classifyByStack(threadName, frames, count);
        }
        if (group == null) {
            return;
        }
        // Native Samples nur für den Render-Thread (OpenGL/VSync); sonst meist Warten im Betriebssystem
        if (nativeSample && !group.equals(ThreadGroups.RENDER)) {
            return;
        }
        if (fromJfr && group.equals(ThreadGroups.SERVER)) {
            for (int i = count - 1; i >= 0; i--) {
                if (frames[i].tickMarker()) {
                    JFR_IN_TICK_MS.addAndGet(weightMs);
                    break;
                }
            }
        }
        for (SamplerSession s : SESSIONS) {
            if (s.accepts(group)) {
                s.add(group, threadId, frames, count, truncated, waiting, fromJfr, timeMillis, weightMs);
            }
        }
    }

    /** CPU-Zeit (ms) aller JFR-Threads und des Sampler-Threads – Messaufwand auf eigenen Threads. */
    private static double samplerCpuMs() {
        if (!MX.isThreadCpuTimeSupported()) {
            return 0;
        }
        long sum = 0;
        for (ThreadInfo ti : MX.getThreadInfo(MX.getAllThreadIds(), 0)) {
            if (ti == null) {
                continue;
            }
            String n = ti.getThreadName();
            if (n.startsWith("JFR") || n.equals("TickSleuth-Sampler")) {
                long cpu = MX.getThreadCpuTime(ti.getThreadId());
                if (cpu > 0) {
                    sum += cpu;
                }
            }
        }
        return sum / 1e6;
    }
}
