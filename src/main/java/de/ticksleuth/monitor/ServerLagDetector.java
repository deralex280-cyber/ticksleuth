package de.ticksleuth.monitor;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.i18n.Bi;
import de.ticksleuth.i18n.Txt;
import de.ticksleuth.analysis.ModCostAnalyzer;
import de.ticksleuth.analysis.ProfileResult;
import de.ticksleuth.instrument.Instrumentation;
import de.ticksleuth.instrument.ProfileData;
import de.ticksleuth.sampler.SamplerSession;
import de.ticksleuth.sampler.StackSampler;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.core.Baseline;
import de.ticksleuth.core.BaselineStore;
import de.ticksleuth.core.TickSleuthWorker;
import de.ticksleuth.core.Profiling;
import de.ticksleuth.report.LagNotifier;
import de.ticksleuth.report.LagReportWriter;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerTickRateManager;
import net.minecraft.world.level.storage.LevelResource;

import java.nio.file.Path;

import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * Automatische Lag-Erkennung auf dem Server.
 * <p>
 * Wird einmal pro Sekunde vom {@link ServerTickMonitor} aufgerufen (Server-Thread):
 * <ol>
 *   <li>Normale Sekunden fließen in die {@link #BASELINE Normal-Basislinie} der MSPT.</li>
 *   <li>Wird ein Schwellwert überschritten (MSPT, TPS, Spike, GC-Pause, Heap-Druck), startet
 *       automatisch ein Profiling-Fenster ({@link Profiling#active} = true).</li>
 *   <li>Am Ende des Fensters wird die Lag-Art bestimmt, ein {@link LagEvent} erzeugt, ein Bericht
 *       im Hintergrund gespeichert und OPs per Chat benachrichtigt (mit Abklingzeit).</li>
 * </ol>
 * Lag-Sekunden und Profiling-Fenster verändern die Basislinie nicht.
 */
public final class ServerLagDetector {

    private static final long SECOND_NANOS = 1_000_000_000L;
    /** Sekunden Vorlauf vor dem Auslöser, die zusätzlich im Bericht landen. */
    private static final int REPORT_LEAD_SECONDS = 10;

    /**
     * Normal-Basislinie der Sekunden-MSPT: gilt nach 30 s als gelernt und mittelt danach über
     * ~30 Minuten, damit eine länger anhaltende Last die Basislinie nur langsam verschiebt.
     * Wird pro Welt gespeichert und beim nächsten Start geladen ({@link BaselineStore}).
     */
    public static final Baseline BASELINE = new Baseline(1800, 30);
    /** Speicherintervall der Basislinie in Sekunden (zusätzlich beim Beenden). */
    private static final int BASELINE_SAVE_INTERVAL = 300;
    private static String baselineKey;
    private static String baselineDescription;
    private static int secondsSinceSave;

    // ----------------------------------------------------- laufendes Fenster
    private static boolean active;
    private static boolean manual;
    private static long startNanos;
    private static long durationNanos;
    private static Instant startInstant;
    private static LagType triggerType;
    private static Txt triggerText;
    private static int seconds;
    private static int lagSeconds;
    private static int tpsOnlyLagSeconds;
    private static double sumMspt;
    private static double peakMspt;
    private static double maxTickMs;
    private static double minTps;
    private static double excessMs;
    private static int gcCount;
    private static long gcPauseMs;
    private static long maxGcPauseMs;
    private static int maxHeapAfterGc;
    /** 1.0.1: Fenster begann in der Ladephase – Sekunden seit deren Beginn, sonst -1. */
    private static int windowLoadingSeconds = -1;

    private static long lastSessionEndNanos;
    /** Automatische Analysen ohne Normalphase dazwischen; verlängert die Abklingzeit (gegen Berichtsflut). */
    private static int consecutiveSessions;
    /** Normale Sekunden am Stück; nach {@link #NORMAL_RESET_SECONDS} gilt die Lage als beruhigt. */
    private static int normalStreak;
    private static final int NORMAL_RESET_SECONDS = 60;
    /** Höchstens 2^5 = 32-fache Abklingzeit bei Dauerlast. */
    private static final int MAX_COOLDOWN_DOUBLINGS = 5;
    /** Zustand der letzten Sekunde für /ticksleuth status. */
    private static volatile boolean elevated;

    /** Art des laufenden Fensters. */
    private static volatile ProfileData.Kind kind;
    /** Letzte Normal-Stichprobe (Vergleichsbasis "welche Mod ist im Lag teurer geworden?"). */
    private static volatile ProfileResult lastNormal;
    private static volatile long lastNormalNanos;
    /** Letzte ausgewertete Lag- oder manuelle Analyse (für /ticksleuth mods). */
    private static volatile ProfileResult lastProfile;
    /** Sampler-Sitzung des laufenden Fensters (null ohne Sampler). */
    private static SamplerSession samplerSession;

    /** Normale Sekunden am Stück, bevor eine Normal-Stichprobe starten darf. */
    private static final int NORMAL_SAMPLE_MIN_STREAK = 30;

    private ServerLagDetector() {
    }

    /** Neuer Server: Basislinie und Zustand zurücksetzen. */
    public static void reset(MinecraftServer server) {
        BASELINE.reset();
        secondsSinceSave = 0;
        de.ticksleuth.environment.SettingsChanges.resetServer();
        try {
            // Weltordner, z. B. saves/New World bzw. world beim Dedicated Server
            Path world = server.getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
            String name = world.getFileName() != null ? world.getFileName().toString() : "world";
            baselineKey = BaselineStore.key("server", name, world.toString());
            baselineDescription = "Normal MSPT for world '" + name + "' (" + world + ")";
            BaselineStore.load(baselineKey, BASELINE, "server MSPT, world " + name);
        } catch (RuntimeException e) {
            baselineKey = null;
            TickSleuth.LOGGER.warn("[TickSleuth] Cannot determine the world path for the baseline: {}", e.toString());
        }
        active = false;
        Profiling.active = false;
        Instrumentation.end();
        StackSampler.stop(samplerSession);
        samplerSession = null;
        LoadingPhase.SERVER.reset();
        windowLoadingSeconds = -1;
        lastNormal = null;
        lastNormalNanos = 0;
        lastSessionEndNanos = 0;
        consecutiveSessions = 0;
        normalStreak = 0;
        elevated = false;
    }

    /** Einzelspieler-Pause erkannt: Ein laufendes Fenster wird um die Pausendauer verlängert. */
    static void onPauseGap(long gapNanos) {
        if (active) {
            durationNanos += gapNanos;
        }
    }

    /**
     * Auswertung einer abgeschlossenen Sekunde (Server-Thread). Liest Config-Werte einmal pro
     * Sekunde – das ist kein Hot Path.
     */
    static void onSecond(MinecraftServer server, double avgMs, double maxMs, double tps, int ticks,
                         GcMonitor.Window gc, long now) {
        // Phase 9b: Sicht-/Simulationsweite beobachten – eine Erhöhung kurz vor einem Lag ist oft die Ursache
        de.ticksleuth.environment.SettingsChanges.pollServer(server);
        if (++secondsSinceSave >= BASELINE_SAVE_INTERVAL) {
            secondsSinceSave = 0;
            saveBaseline(true);
        }
        // Teil B2: Modus off → nichts tun (die Listener sind dann normalerweise gar nicht angemeldet); manual → keine Automatik
        MonitorMode monitorMode = MonitorControl.mode();
        if (monitorMode == MonitorMode.OFF) {
            if (active) {
                finish(server, now, true);
            }
            return;
        }
        boolean automatic = monitorMode == MonitorMode.AUTO;
        if (!automatic && active && kind == ProfileData.Kind.NORMAL_SAMPLE) {
            abortNormalSample();
        }
        if (SelfTest.running()) {
            // Selbsttest schaltet die Messung selbst an und ab: keine Analysen, keine Basislinie
            normalStreak = 0;
            return;
        }
        ServerTickRateManager trm = server.tickRateManager();
        boolean special = trm.isSprinting() || trm.isFrozen();
        boolean warm = ServerTickMonitor.secondsSinceStart() >= TickSleuthConfig.get(TickSleuthConfig.WARMUP_SECONDS);
        double target = trm.tickrate();

        double msptThreshold = TickSleuthConfig.get(TickSleuthConfig.MSPT_THRESHOLD);
        double tpsThreshold = TickSleuthConfig.get(TickSleuthConfig.TPS_THRESHOLD) * target / 20.0;
        int spikeMs = TickSleuthConfig.get(TickSleuthConfig.SPIKE_THRESHOLD_MS);
        int gcThresholdMs = TickSleuthConfig.get(TickSleuthConfig.GC_PAUSE_THRESHOLD_MS);
        int heapPressure = TickSleuthConfig.get(TickSleuthConfig.HEAP_PRESSURE_PERCENT);
        double factor = TickSleuthConfig.get(TickSleuthConfig.RELATIVE_FACTOR);
        double relMin = TickSleuthConfig.get(TickSleuthConfig.RELATIVE_MIN_MSPT);

        double mean3 = ServerTickMonitor.msptOverSeconds(3);
        double tps5 = ServerTickMonitor.tps(5);
        boolean enoughHistory = ServerTickMonitor.recordedSeconds() >= 5;

        boolean msptLag = mean3 > msptThreshold;
        boolean relLag = factor > 0 && BASELINE.isLearned() && mean3 > BASELINE.mean() * factor && mean3 > relMin;
        boolean tpsLag = enoughHistory && tps5 < tpsThreshold;
        boolean spike = maxMs > spikeMs;
        boolean gcPause = gc.maxPauseMs > gcThresholdMs;
        boolean heapLag = gc.count > 0 && gc.maxHeapAfterPercent >= heapPressure;

        boolean secMsptLag = avgMs > msptThreshold;
        boolean secTpsLag = tps < tpsThreshold;
        boolean lagSecond = secMsptLag || secTpsLag || spike || gcPause;
        elevated = warm && !special && (msptLag || relLag || tpsLag);

        // 1.0.1: Ladephase nach Serverstart/Weltbeitritt – ruhig = keine Spitze, keine lange GC-Pause, mindestens halbe Ziel-TPS
        if (LoadingPhase.SERVER.onSecond(now, special ? null : !spike && !gcPause && tps >= target * 0.5,
                TickSleuthConfig.get(TickSleuthConfig.WARMUP_SECONDS)) && !active) {
            // Ladephase vorbei: Abklingzeit der Ladephasen-Analyse gilt nicht für echten Lag danach
            lastSessionEndNanos = 0;
            consecutiveSessions = 0;
        }
        boolean loading = LoadingPhase.SERVER.active();

        // Dauerlast-Bremse: erst nach einer Minute Normalbetrieb wieder die kurze Abklingzeit
        if (!lagSecond && !msptLag && !relLag && !tpsLag) {
            if (++normalStreak >= NORMAL_RESET_SECONDS) {
                consecutiveSessions = 0;
            }
        } else {
            normalStreak = 0;
        }

        // Normal-Stichprobe: abbrechen, sobald es nicht mehr normal ist; sonst nach Ablauf auswerten
        if (active && kind == ProfileData.Kind.NORMAL_SAMPLE) {
            if (lagSecond || msptLag || relLag || tpsLag || special) {
                abortNormalSample();
            } else if (now - startNanos >= durationNanos) {
                finishNormalSample(server, now);
            }
        }

        if (!active && automatic) {
            // 1) Basislinie nur mit eindeutig normalen Sekunden füttern (nicht in der Ladephase)
            if (warm && !special && !loading && !lagSecond && !msptLag && !relLag && !tpsLag) {
                BASELINE.add(avgMs);
            }
            // 2) Auslöser prüfen – in der Ladephase höchstens eine automatische Analyse
            boolean cooldownOver = lastSessionEndNanos == 0 || now - lastSessionEndNanos >= cooldownNanos();
            if (warm && !special && cooldownOver && !(loading && LoadingPhase.SERVER.autoAnalysed())
                    && TickSleuthConfig.get(TickSleuthConfig.AUTO_PROFILING)) {
                if (gcPause) {
                    start(now, false, LagType.GC, Txt.of("ticksleuth.trigger.gc_pause", gc.maxPauseMs), 0);
                } else if (heapLag) {
                    start(now, false, LagType.GC, Txt.of("ticksleuth.trigger.heap", gc.maxHeapAfterPercent), 0);
                } else if (spike) {
                    start(now, false, LagType.SPIKE, Txt.of("ticksleuth.trigger.spike", maxMs), 0);
                } else if (msptLag) {
                    start(now, false, LagType.SERVER_TICK, Txt.of("ticksleuth.trigger.mspt", mean3, msptThreshold), 0);
                } else if (relLag) {
                    start(now, false, LagType.SERVER_TICK, Txt.of("ticksleuth.trigger.mspt_relative", mean3, BASELINE.mean()), 0);
                } else if (tpsLag) {
                    LagType type = mean3 < 1000.0 / target * 0.8 ? LagType.OUTSIDE_TICK : LagType.SERVER_TICK;
                    start(now, false, type, Txt.of("ticksleuth.trigger.tps", tps5, tpsThreshold), 0);
                }
            }
            // 3) Ruhige Phase: gelegentlich eine kurze Normal-Stichprobe nehmen
            int intervalMinutes = TickSleuthConfig.get(TickSleuthConfig.NORMAL_SAMPLE_INTERVAL_MINUTES);
            if (!active && warm && !special && !loading && intervalMinutes > 0 && normalStreak >= NORMAL_SAMPLE_MIN_STREAK
                    && (lastNormalNanos == 0 || now - lastNormalNanos >= intervalMinutes * 60L * SECOND_NANOS)) {
                startNormalSample(now);
            }
        }

        if (active && kind != ProfileData.Kind.NORMAL_SAMPLE) {
            // Sekunde dem Fenster zurechnen
            seconds++;
            sumMspt += avgMs;
            peakMspt = Math.max(peakMspt, avgMs);
            maxTickMs = Math.max(maxTickMs, maxMs);
            minTps = Math.min(minTps, tps);
            double base = BASELINE.isLearned() ? BASELINE.mean() : 0;
            excessMs += Math.max(0, avgMs - base) * ticks;
            if (lagSecond) {
                lagSeconds++;
                if (secTpsLag && !secMsptLag && !spike && !gcPause) {
                    tpsOnlyLagSeconds++;
                }
            }
            gcCount += gc.count;
            gcPauseMs += gc.pauseMs;
            maxGcPauseMs = Math.max(maxGcPauseMs, gc.maxPauseMs);
            maxHeapAfterGc = Math.max(maxHeapAfterGc, gc.maxHeapAfterPercent);

            if (now - startNanos >= durationNanos) {
                finish(server, now, false);
            }
        }
    }

    /**
     * Startet ein Profiling-Fenster.
     *
     * @param seconds Dauer; 0 = Standarddauer aus der Config
     */
    private static void start(long now, boolean isManual, LagType type, Txt trigger, int seconds) {
        int duration = seconds > 0 ? seconds : TickSleuthConfig.get(TickSleuthConfig.AUTO_PROFILE_SECONDS);
        active = true;
        manual = isManual;
        startNanos = now;
        durationNanos = duration * SECOND_NANOS;
        startInstant = Instant.now();
        triggerType = type;
        triggerText = trigger;
        ServerLagDetector.seconds = 0;
        lagSeconds = 0;
        tpsOnlyLagSeconds = 0;
        sumMspt = 0;
        peakMspt = 0;
        maxTickMs = 0;
        minTps = Double.MAX_VALUE;
        excessMs = 0;
        gcCount = 0;
        gcPauseMs = 0;
        maxGcPauseMs = 0;
        maxHeapAfterGc = 0;
        kind = isManual ? ProfileData.Kind.MANUAL : ProfileData.Kind.LAG;
        windowLoadingSeconds = LoadingPhase.SERVER.seconds(now);
        if (windowLoadingSeconds >= 0 && !isManual) {
            LoadingPhase.SERVER.markAutoAnalysed();
        }
        Instrumentation.begin(kind);
        Profiling.active = true;
        samplerSession = StackSampler.start(SamplerSession.Scope.SERVER);
        TickSleuth.LOGGER.info("[TickSleuth] {} – analysis started for {} s ({}){}.",
                isManual ? "Manual profiling" : "Lag detected", duration, trigger.get(de.ticksleuth.i18n.Lang.EN),
                windowLoadingSeconds >= 0 ? ", loading phase after joining (" + windowLoadingSeconds + " s) – not rated" : "");
    }

    /** Manueller Start per /ticksleuth start. @return false, wenn bereits ein Fenster läuft */
    public static boolean startManual(int seconds) {
        if (active && kind == ProfileData.Kind.NORMAL_SAMPLE) {
            abortNormalSample();
        }
        if (active) {
            return false;
        }
        start(System.nanoTime(), true, LagType.SERVER_TICK, Txt.of("ticksleuth.trigger.manual"), seconds);
        MonitorControl.refresh(); // Modus manual: Tick-Listener für die Dauer der Messung anmelden
        return true;
    }

    /** Teil B2 (Modus off): laufendes Fenster ohne Chat-Meldung beenden. */
    public static void stopSilently(MinecraftServer server) {
        if (active && kind == ProfileData.Kind.NORMAL_SAMPLE) {
            abortNormalSample();
        } else if (active) {
            finish(server, System.nanoTime(), true);
        }
    }

    /** Manuelles Beenden per /ticksleuth stop. @return false, wenn kein Fenster läuft */
    public static boolean stopManual(MinecraftServer server) {
        if (!active || kind == ProfileData.Kind.NORMAL_SAMPLE) {
            return false;
        }
        finish(server, System.nanoTime(), false);
        return true;
    }

    /** Server wird beendet: laufendes Fenster ohne Chat-Meldung abschließen. */
    public static void onServerStopping(MinecraftServer server) {
        SelfTest.abort();
        de.ticksleuth.mob.MobDiag.abort();
        if (active) {
            finish(server, System.nanoTime(), true);
        }
        // Synchron speichern: beim Beenden des Dedicated Servers endet die JVM direkt danach.
        saveBaseline(false);
    }

    /** Speichert die Basislinie, sofern sie gelernt ist. */
    private static void saveBaseline(boolean async) {
        String key = baselineKey;
        if (key == null || !BASELINE.isLearned()) {
            return;
        }
        double mean = BASELINE.mean();
        double variance = BASELINE.variance();
        long samples = BASELINE.samples();
        String description = baselineDescription;
        if (async) {
            TickSleuthWorker.submit("Save baseline", () -> BaselineStore.save(key, description, "ms", mean, variance, samples));
        } else {
            BaselineStore.save(key, description, "ms", mean, variance, samples);
        }
    }

    // ------------------------------------------------------ Normal-Stichprobe

    /** Startet eine stille Normal-Stichprobe (keine Meldung, kein Bericht). */
    private static void startNormalSample(long now) {
        active = true;
        kind = ProfileData.Kind.NORMAL_SAMPLE;
        startNanos = now;
        startInstant = Instant.now();
        durationNanos = TickSleuthConfig.get(TickSleuthConfig.NORMAL_SAMPLE_SECONDS) * SECOND_NANOS;
        Instrumentation.begin(ProfileData.Kind.NORMAL_SAMPLE);
        Profiling.active = true;
        samplerSession = StackSampler.start(SamplerSession.Scope.SERVER);
        TickSleuth.LOGGER.debug("[TickSleuth] Normal sample started.");
    }

    /** Verwirft eine laufende Normal-Stichprobe (es wurde unruhig). */
    private static void abortNormalSample() {
        active = false;
        Profiling.active = false;
        Instrumentation.end();
        StackSampler.stop(samplerSession);
        samplerSession = null;
        MonitorControl.refresh();
        TickSleuth.LOGGER.debug("[TickSleuth] Normal sample discarded (performance not normal or monitor mode changed).");
    }

    /** Wertet eine Normal-Stichprobe im Hintergrund aus und merkt sie als Vergleichsbasis. */
    private static void finishNormalSample(MinecraftServer server, long now) {
        active = false;
        Profiling.active = false;
        ProfileData data = Instrumentation.end();
        MonitorControl.refresh(); // Modus manual: Tick-Listener wieder abmelden
        SamplerSession session = samplerSession;
        samplerSession = null;
        passMeasuredTicks(session, data);
        StackSampler.stop(session);
        lastNormalNanos = now;
        // Der Messaufwand wird nicht mehr hier geschätzt (eine 10-s-Stichprobe gegen die 10 s davor war bei
        // schwankender Grundlast unbrauchbar: 6–14 % im Modpack), sondern per /ticksleuth selftest gemessen.
        if (data == null || data.serverTicks == 0) {
            return;
        }
        // Phase 8: Normal-Stichproben werden als eigene Berichte gespeichert (normal_*.json) – Grundlage für einen
        // fairen Vergleich (/ticksleuth compare) statt einzelner Lags. Dafür auch hier Welt-Momentaufnahme und Bewertung.
        de.ticksleuth.environment.WorldSnapshot ws = null;
        try {
            ws = de.ticksleuth.environment.WorldDetector.capture(server);
            data.worldScan = de.ticksleuth.environment.WorldScanner.scan(server, data);
        } catch (RuntimeException e) {
            TickSleuth.LOGGER.debug("[TickSleuth] World snapshot of the normal sample failed: {}", e.toString());
        }
        final de.ticksleuth.environment.WorldSnapshot worldSnapshot = ws;
        int secs = (int) Math.max(1, (now - startNanos) / SECOND_NANOS);
        ServerTickMonitor.ServerTimeline timeline = ServerTickMonitor.timeline(Math.min(ServerTickMonitor.SECOND_CAPACITY, secs));
        List<GcMonitor.GcEvent> gcEvents = GcMonitor.eventsSince(startNanos);
        Instant start = startInstant;
        double baseline = BASELINE.isLearned() ? BASELINE.mean() : 0;
        double peak = ServerTickMonitor.maxTickMs(secs);
        TickSleuthWorker.submit("Evaluate normal sample", () -> {
            ProfileResult result = ModCostAnalyzer.analyze(data, session != null ? session.result() : null, null, -1);
            lastNormal = result;
            TickSleuth.LOGGER.debug("[TickSleuth] Normal sample: avg {} ms/tick, not attributed {} (instrumentation only {}), "
                            + "estimated overhead {}%.",
                    fmt(result.avgTickMs()), LagNotifier.percent(result.unattributedShare()),
                    LagNotifier.percent(result.instrUnattributedShare()), fmt(result.overhead().estimatedPercent()));
            LagEvent event = new LagEvent(0, start, secs, LagType.SERVER_TICK, "Server", false, Txt.of("ticksleuth.trigger.normal_sample"), 0,
                    result.avgTickMs(), result.avgTickMs(), (int) Math.round(peak), ServerTickMonitor.tps(secs), baseline,
                    0, 0, 0, 0, 0, 0, 0, 0, LagReportWriter.normalFileName(start), result, null, -1);
            try {
                var env = de.ticksleuth.environment.EnvironmentService.staticEnvironment();
                List<de.ticksleuth.environment.EnvironmentWarning> warnings = env != null
                        ? de.ticksleuth.environment.EnvironmentChecks.run(env, de.ticksleuth.environment.EnvironmentService.runtime(),
                                worldSnapshot, null)
                        : List.of();
                final LagEvent base = event;
                event = event.withAssessment(Bi.of(() -> de.ticksleuth.analysis.Assessor.assessServer(base, result, env, warnings, worldSnapshot)));
            } catch (RuntimeException ex) {
                TickSleuth.LOGGER.debug("[TickSleuth] Assessment of the normal sample failed: {}", ex.toString());
            }
            LagReportWriter.submit(event, timeline, gcEvents);
        });
    }

    /** Schließt das Fenster ab: Lag-Art bestimmen, Ereignis speichern, Bericht, Chat. */
    private static void finish(MinecraftServer server, long now, boolean silent) {
        if (kind == ProfileData.Kind.NORMAL_SAMPLE) {
            abortNormalSample();
            return;
        }
        active = false;
        Profiling.active = false;
        ProfileData data = Instrumentation.end();
        MonitorControl.refresh(); // Modus manual: Tick-Listener wieder abmelden
        SamplerSession session = samplerSession;
        samplerSession = null;
        passMeasuredTicks(session, data);
        StackSampler.stop(session);
        // Phase 7: Welt-Kennzahlen für die Umgebungsprüfungen (Distanzen, Entities …) – nur hier lesbar
        de.ticksleuth.environment.WorldSnapshot capturedWorld = null;
        try {
            capturedWorld = de.ticksleuth.environment.WorldDetector.capture(server);
        } catch (RuntimeException e) {
            TickSleuth.LOGGER.debug("[TickSleuth] Cannot determine world figures", e);
        }
        final de.ticksleuth.environment.WorldSnapshot worldSnapshot = capturedWorld;
        // Beim Beenden sind die Spieler schon fort – eine Welt-Momentaufnahme hielte dann z. B. die Overworld für leer.
        if (data != null && server.isRunning()) {
            // Phase 6: Welt-Momentaufnahme (Tickets, Chunks, Spieler) – nur hier auf dem Server-Thread lesbar
            try {
                long t0 = System.nanoTime();
                data.worldScan = de.ticksleuth.environment.WorldScanner.scan(server, data);
                TickSleuth.LOGGER.debug("[TickSleuth] World snapshot in {} ms.", (System.nanoTime() - t0) / 1_000_000);
            } catch (RuntimeException e) {
                TickSleuth.LOGGER.warn("[TickSleuth] World snapshot failed: {}", e.toString());
            }
        }
        ProfileResult normal = lastNormal;
        long normalAge = (now - lastNormalNanos) / SECOND_NANOS;
        int loadingAt = windowLoadingSeconds;
        windowLoadingSeconds = -1;
        if (!manual) {
            lastSessionEndNanos = now;
            if (loadingAt < 0) {
                consecutiveSessions++; // Ladephase zählt nicht zur Dauerlast-Bremse
            } else if (!LoadingPhase.SERVER.active()) {
                lastSessionEndNanos = 0; // Ladephase ist während der Analyse zu Ende gegangen
            }
        }

        // Sofort wieder beendet (z. B. /ticksleuth stop): Werte der letzten 20 Ticks verwenden
        if (seconds == 0) {
            seconds = 1;
            sumMspt = ServerTickMonitor.msptOverTicks(20);
            peakMspt = sumMspt;
            maxTickMs = ServerTickMonitor.maxTickMsOverTicks(20);
            minTps = ServerTickMonitor.tps(1);
        }
        int secs = seconds;
        LagType type = classify();
        double baseline = BASELINE.isLearned() ? BASELINE.mean() : 0;
        String reportFile = LagReportWriter.fileName(startInstant, "server", type);
        LagEvent event = new LagEvent(
                LagHistory.nextId(), startInstant, (int) ((now - startNanos) / SECOND_NANOS), type, "Server", manual,
                triggerText, lagSeconds,
                sumMspt / secs, peakMspt, (int) Math.round(maxTickMs),
                minTps == Double.MAX_VALUE ? ServerTickMonitor.targetTps() : minTps,
                baseline,
                0, 0, 0, 0,
                gcCount, gcPauseMs, maxGcPauseMs, maxHeapAfterGc,
                reportFile, null, null, loadingAt);

        TickSleuth.LOGGER.info("[TickSleuth] Analysis finished: {} – avg {} ms, peak {} ms, longest tick {} ms, min TPS {}, GC {} ms ({}x){}.",
                type.displayName(), fmt(event.avgMspt()), fmt(event.peakMspt()), event.maxTickMs(),
                fmt(event.minTps()), gcPauseMs, gcCount, loadingAt >= 0 ? " – loading phase, not rated" : "");

        // Daten auf dem Server-Thread kopieren; Auswertung, Bericht und Meldung im Hintergrund
        int timelineSeconds = Math.min(ServerTickMonitor.SECOND_CAPACITY, secs + REPORT_LEAD_SECONDS);
        ServerTickMonitor.ServerTimeline timeline = ServerTickMonitor.timeline(timelineSeconds);
        List<GcMonitor.GcEvent> gcEvents = GcMonitor.eventsSince(startNanos - REPORT_LEAD_SECONDS * SECOND_NANOS);
        TickSleuthWorker.submit("Lag analysis", () -> {
            ProfileResult analysedProfile = data != null && data.serverTicks > 0
                    ? ModCostAnalyzer.analyze(data, session != null ? session.result() : null, normal, normalAge)
                    : null;
            // 1.0.1: Ladephase – keine Hauptursache (die Werte gehören zum Laden der Welt, nicht zu einer Mod)
            ProfileResult profile = analysedProfile != null && event.loadingPhase()
                    ? analysedProfile.withoutMainCause(Txt.of("ticksleuth.cause.loading_phase")) : analysedProfile;
            LagEvent withProfile = event.withProfile(profile);
            // Phase 7: Bewertung – Lag-Arten mit Anteil, Ampel pro Mod, Probleme, Gesundheitswert.
            // Die größte Lag-Art wird zur Art des Ereignisses (Berichtsname passt sich an).
            if (profile != null) {
                try {
                    var env = de.ticksleuth.environment.EnvironmentService.staticEnvironment();
                    List<de.ticksleuth.environment.EnvironmentWarning> warnings = env != null
                            ? de.ticksleuth.environment.EnvironmentChecks.run(env, de.ticksleuth.environment.EnvironmentService.runtime(),
                                    worldSnapshot, null)
                            : List.of();
                    final LagEvent base = withProfile;
                    Bi<de.ticksleuth.analysis.Assessment> both = Bi.of(() -> de.ticksleuth.analysis.Assessor.assessServer(base, profile, env, warnings, worldSnapshot));
                    withProfile = withProfile.withAssessment(both);
                    de.ticksleuth.analysis.Assessment a = both.en();
                    if (!a.lagTypes().isEmpty()) {
                        LagType top = LagType.valueOf(a.lagTypes().get(0).type());
                        if (top != event.type()) {
                            withProfile = withProfile.withType(top, LagReportWriter.fileName(event.start(), "server", top));
                        }
                        TickSleuth.LOGGER.info("[TickSleuth] Lag types: {} · health score {}.", a.lagTypes().stream()
                                .map(de.ticksleuth.analysis.Assessment.LagShare::label).toList(),
                                a.health() < 0 ? "not rated (loading phase)" : a.health() + "/100");
                    }
                } catch (RuntimeException ex) {
                    TickSleuth.LOGGER.warn("[TickSleuth] Assessment failed: {}", ex.toString(), ex);
                }
            }
            final LagEvent analysed = withProfile;
            if (profile != null) {
                if (!event.loadingPhase()) {
                    lastProfile = profile; // /ticksleuth mods: Ladephasen-Werte nicht als letzte Analyse anzeigen
                }
                if (profile.mainCause() != null) {
                    TickSleuth.LOGGER.info("[TickSleuth] Main cause: {} – {} ms/tick ({} of the tick time){}, {}.",
                            profile.mainCause().mod().displayName(), fmt(profile.mainCause().bestMs()),
                            LagNotifier.percent(profile.mainCause().bestShare()),
                            profile.mainCauseDetail() != null ? ", mainly " + profile.mainCauseDetail() : "",
                            profile.mainCauseReason());
                }
                TickSleuth.LOGGER.debug("[TickSleuth] Attribution: not attributed {} (instrumentation only {}); sampler: {}; "
                                + "estimated overhead {}% of MSPT.",
                        LagNotifier.percent(profile.unattributedShare()), LagNotifier.percent(profile.instrUnattributedShare()),
                        profile.sampler() != null ? profile.sampler().backend() : "off",
                        fmt(profile.overhead().estimatedPercent()));
            }
            LagHistory.add(analysed);
            LagReportWriter.submit(analysed, timeline, gcEvents);
            // Phase 8b: bei schweren Lags optional an Discord (läuft nach dem Schreiben des Berichts im selben Worker)
            if (!analysed.loadingPhase()) { // Ladephase: nicht bewertet, nicht automatisch an Discord
                TickSleuthWorker.submit("Discord: automatic", () -> de.ticksleuth.share.DiscordShare.onAutoReport(analysed));
            }
            if (!silent) {
                // Chat-Nachrichten nur auf dem Server-Thread senden
                server.execute(() -> LagNotifier.notifyOps(server, analysed));
            }
        });
    }

    /** Bestimmt die Lag-Art aus den Daten des Fensters (verfeinert ab Phase 4/7). */
    private static LagType classify() {
        if (maxHeapAfterGc >= TickSleuthConfig.get(TickSleuthConfig.HEAP_PRESSURE_PERCENT) && gcCount > 0) {
            return LagType.GC;
        }
        // Phase 9b: nur wenn es überhaupt Mehrlast gab – sonst wurde jede ruhige manuelle Messung mit 100 ms GC "GC / RAM"
        if (gcPauseMs >= 100 && excessMs >= 100 && gcPauseMs >= excessMs * 0.5) {
            return LagType.GC;
        }
        if (lagSeconds == 0) {
            return triggerType == LagType.GC ? LagType.SPIKE : triggerType;
        }
        if (lagSeconds <= 2 && maxTickMs > TickSleuthConfig.get(TickSleuthConfig.SPIKE_THRESHOLD_MS)) {
            return LagType.SPIKE;
        }
        if (tpsOnlyLagSeconds * 2 > lagSeconds) {
            return LagType.OUTSIDE_TICK;
        }
        return LagType.SERVER_TICK;
    }

    // ------------------------------------------------------------ Abfragen

    /** Aktuelle Abklingzeit bis zur nächsten automatischen Analyse (verdoppelt sich bei Dauerlast). */
    private static long cooldownNanos() {
        long base = TickSleuthConfig.get(TickSleuthConfig.RETRIGGER_COOLDOWN_SECONDS) * SECOND_NANOS;
        return base << Math.min(Math.max(consecutiveSessions - 1, 0), MAX_COOLDOWN_DOUBLINGS);
    }

    /** @return Sekunden bis eine neue automatische Analyse starten darf (0 = sofort) */
    public static long cooldownRemainingSeconds() {
        if (lastSessionEndNanos == 0) {
            return 0;
        }
        return Math.max(0, (cooldownNanos() - (System.nanoTime() - lastSessionEndNanos)) / SECOND_NANOS);
    }

    /** @return true, wenn die Leistung in der letzten Sekunde über einem Schwellwert lag */
    public static boolean isElevated() {
        return elevated;
    }

    /** @return true, solange eine Lag- oder manuelle Analyse läuft (Normal-Stichproben zählen nicht) */
    public static boolean isActive() {
        return active && kind != ProfileData.Kind.NORMAL_SAMPLE;
    }

    /** @return true, solange eine stille Normal-Stichprobe läuft */
    public static boolean isNormalSampleRunning() {
        return active && kind == ProfileData.Kind.NORMAL_SAMPLE;
    }

    /** Bricht eine laufende Normal-Stichprobe ab (Server-Thread; z. B. vor einem Selbsttest). */
    public static void abortNormalSampleIfRunning() {
        if (active && kind == ProfileData.Kind.NORMAL_SAMPLE) {
            abortNormalSample();
        }
    }

    /** Gibt der Sampler-Sitzung die gemessene Tick-Zeit (Obergrenze der Hochrechnung). */
    private static void passMeasuredTicks(SamplerSession session, ProfileData data) {
        if (session != null && data != null && data.serverTicks > 0) {
            session.setMeasuredTickMs(data.serverTickNanos / 1e6);
        }
    }

    /** @return die letzte Normal-Stichprobe oder null */
    public static ProfileResult lastNormal() {
        return lastNormal;
    }

    /** @return Sekunden seit der letzten Normal-Stichprobe (-1 = noch keine) */
    public static long lastNormalAgeSeconds() {
        return lastNormalNanos == 0 ? -1 : (System.nanoTime() - lastNormalNanos) / SECOND_NANOS;
    }

    /** @return die letzte ausgewertete Lag- oder manuelle Analyse oder null */
    public static ProfileResult lastProfile() {
        return lastProfile;
    }

    /** @return verbleibende Sekunden des laufenden Fensters */
    public static long remainingSeconds() {
        return active ? Math.max(0, (durationNanos - (System.nanoTime() - startNanos)) / SECOND_NANOS) : 0;
    }

    public static Txt currentTrigger() {
        return active ? triggerText : null;
    }

    static String fmt(double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }
}
