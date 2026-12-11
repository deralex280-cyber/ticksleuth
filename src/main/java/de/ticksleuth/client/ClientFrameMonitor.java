package de.ticksleuth.client;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Txt;
import de.ticksleuth.analysis.ModCostAnalyzer;
import de.ticksleuth.analysis.ProfileResult;
import de.ticksleuth.sampler.SamplerSession;
import de.ticksleuth.sampler.StackSampler;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.core.Baseline;
import de.ticksleuth.core.BaselineStore;
import de.ticksleuth.core.TickSleuthWorker;
import de.ticksleuth.core.IntRingBuffer;
import de.ticksleuth.monitor.ClientPerformance;
import de.ticksleuth.monitor.GcMonitor;
import de.ticksleuth.monitor.LagEvent;
import de.ticksleuth.monitor.LagHistory;
import de.ticksleuth.monitor.LagType;
import de.ticksleuth.report.LagNotifier;
import de.ticksleuth.report.LagReportWriter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.client.event.RenderFrameEvent;

import java.nio.file.Path;
import java.time.Instant;
import java.util.Locale;

/**
 * Dauer-Monitor für FPS und Frame-Zeiten auf dem Client (Render-Thread).
 * <p>
 * Pro Bild: ein {@code System.nanoTime()}, ein paar Vergleiche – keine Allokation. Einmal pro
 * Sekunde: FPS-Basislinie lernen, FPS-Einbrüche und Ruckler erkennen, ggf. ein Analyse-Fenster
 * starten und am Ende ein {@link LagEvent} samt Bericht erzeugen.
 * <p>
 * Sekunden, in denen ein Menü offen ist, das Fenster keinen Fokus hat oder gerade eine Welt
 * geladen wird, zählen weder für die Basislinie noch als Lag (dort begrenzt Minecraft die FPS
 * absichtlich).
 */
public final class ClientFrameMonitor {

    private static final long SECOND_NANOS = 1_000_000_000L;
    /** Aufwärmzeit nach einem Dimensionswechsel (neue Chunks werden gebaut). */
    private static final int DIMENSION_CHANGE_WARMUP_SECONDS = 15;
    /** Unterhalb dieser FPS gilt ein Einbruch als spürbar (300 → 140 FPS ist kein Problem). */
    private static final double NOTICEABLE_FPS = 60.0;
    private static final int TIMELINE_CAPACITY = 3600;
    private static final int REPORT_LEAD_SECONDS = 10;

    /**
     * Normal-Basislinie der FPS (gültige Sekunden), gilt nach 30 s als gelernt, mittelt danach
     * über ~30 Minuten. Wird pro Welt/Server gespeichert ({@link BaselineStore}).
     */
    public static final Baseline BASELINE = new Baseline(1800, 30);
    private static final int BASELINE_SAVE_INTERVAL = 300;
    private static String baselineKey;
    private static String baselineDescription;
    private static int secondsSinceSave;

    /** Verlauf pro Sekunde für Berichte: FPS×10 und längstes Bild in ms. */
    private static final IntRingBuffer SEC_FPS_TENTHS = new IntRingBuffer(TIMELINE_CAPACITY);
    private static final IntRingBuffer SEC_MAX_FRAME_MS = new IntRingBuffer(TIMELINE_CAPACITY);
    /** FPS×10 nur der gültigen Sekunden (für den 3-Sekunden-Schnitt). */
    private static final IntRingBuffer VALID_FPS_TENTHS = new IntRingBuffer(16);

    private static final GcMonitor.Window GC_WINDOW = new GcMonitor.Window();

    private static ClientLevel lastLevel;
    private static long warmupUntilNanos;
    private static long lastFrameNanos;
    private static long secondStartNanos;
    private static int frames;
    private static long secMaxFrameNanos;
    private static boolean secInvalid;

    // laufendes Analyse-Fenster
    private static boolean active;
    private static long startNanos;
    private static long durationNanos;
    private static Instant startInstant;
    private static Txt triggerText;
    private static int seconds;
    /** Phase 9b: Sekunden im Fenster mit offenem Menü bzw. Spiel im Hintergrund (zählen nicht zu den FPS-Werten). */
    private static int invalidSeconds;
    private static int lagSeconds;
    private static double sumFps;
    private static double minFps;
    private static int maxFrameMs;
    private static int gcCount;
    private static long gcPauseMs;
    private static long maxGcPauseMs;
    private static int maxHeapAfterGc;
    /** Bilder im laufenden Analysefenster (für ms pro Bild). */
    private static long sessionFrames;
    private static SamplerSession samplerSession;
    private static long lastSessionEndNanos;
    private static long lastChatNanos;
    /** Analysen ohne Normalphase dazwischen → Abklingzeit verdoppelt sich (max. 32-fach). */
    private static int consecutiveSessions;
    private static int normalStreak;
    /** 1.0.1: Fenster begann in der Ladephase nach dem Weltbeitritt – Sekunden seit deren Beginn, sonst -1. */
    private static int windowLoadingSeconds = -1;
    /** Mindestens so viele FPS gelten in der Ladephase als ruhige Sekunde. */
    private static final double LOADING_CALM_FPS = 5;

    private ClientFrameMonitor() {
    }

    // ------------------------------------------------------------ eigene Kosten (Teil B2)

    /** Eigene Rechenzeit des Bild-Listeners in der laufenden Sekunde (ns). */
    private static long secOwnNanos;
    /** Eigene Kosten pro Bild in ns je Sekunde (nur Sekunden ohne Analyse), letzte 60 s. */
    private static final IntRingBuffer OWN_NANOS_PER_FRAME = new IntRingBuffer(60);

    /** @return eigene Kosten der FPS-Überwachung pro Bild in ms (Median der letzten 60 s) oder -1 */
    public static double ownCostMsPerFrame() {
        int[] v = OWN_NANOS_PER_FRAME.copyLast(OWN_NANOS_PER_FRAME.size());
        if (v.length < 5) {
            return -1;
        }
        java.util.Arrays.sort(v);
        return v[v.length / 2] / 1_000_000.0;
    }

    /** Listener nach einer Lücke wieder angemeldet: der nächste "Weltbeitritt" ist keiner (keine neue Ladephase). */
    private static boolean resumedAfterGap;

    /** Teil B2: Aufrufe des Bild-Listeners (Nachweis: bei ausgeschalteter FPS-Überwachung bleibt die Zahl stehen). */
    private static volatile long listenerCalls;

    public static long listenerCalls() {
        return listenerCalls;
    }

    /** Teil B2: Listener wird (wieder) angemeldet – die Lücke zählt nicht; beim nächsten Bild wie neu betreten. */
    static void resumeAfterGap() {
        secOwnNanos = 0;
        resumedAfterGap = Minecraft.getInstance().level != null; // in einer Welt wieder angemeldet → kein neuer Beitritt
        lastLevel = null;
        lastFrameNanos = 0;
        resetSecond(0);
    }

    /** Teil B2: Listener wurde abgemeldet – Basislinie dieser Welt sichern, keine Werte mehr anzeigen. */
    static void onStopped() {
        if (lastLevel != null) {
            saveBaseline();
        }
        lastLevel = null;
        ClientPerformance.available = false;
    }

    /** Listener für {@link RenderFrameEvent.Pre} (NeoForge-Spiel-Bus, Render-Thread). */
    public static void onRenderFramePre(RenderFrameEvent.Pre event) {
        long now = System.nanoTime();
        listenerCalls++;
        try {
            onFrame(now);
        } finally {
            secOwnNanos += System.nanoTime() - now;
        }
    }

    private static void onFrame(long now) {
        RenderStats.onFrame();
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;

        if (level != lastLevel) {
            // Welt betreten/verlassen oder Dimension gewechselt
            boolean dimensionChange = lastLevel != null && level != null;
            int warmup = dimensionChange ? DIMENSION_CHANGE_WARMUP_SECONDS : TickSleuthConfig.get(TickSleuthConfig.WARMUP_SECONDS);
            if (lastLevel != null && level == null) {
                // Welt verlassen: Basislinie dieser Welt bzw. dieses Servers sichern
                saveBaseline();
                de.ticksleuth.monitor.LoadingPhase.CLIENT.reset();
            }
            if (lastLevel == null && level != null) {
                // Neue Welt / neuer Server: gespeicherte Basislinie laden oder neu lernen
                BASELINE.reset();
                VALID_FPS_TENTHS.clear();
                secondsSinceSave = 0;
                loadBaseline(mc);
                // 1.0.1: Ladephase (Chunks, Rezepte, Kreativ-Tabs, Suchbäume) – Analysen darin werden nicht bewertet
                if (!resumedAfterGap) {
                    de.ticksleuth.monitor.LoadingPhase.CLIENT.begin(now);
                }
            }
            if (level != null) {
                resumedAfterGap = false;
            }
            lastLevel = level;
            ClientSettingsWatcher.reset();
            warmupUntilNanos = now + warmup * SECOND_NANOS;
            lastFrameNanos = 0;
            resetSecond(0);
        }

        if (level == null) {
            ClientPerformance.available = false;
            if (active) {
                finish(now, true);
            }
            return;
        }

        if (lastFrameNanos != 0) {
            long frame = now - lastFrameNanos;
            frames++;
            if (frame > secMaxFrameNanos) {
                secMaxFrameNanos = frame;
            }
            if (mc.screen != null || !mc.isWindowActive()) {
                secInvalid = true;
            }
        }
        lastFrameNanos = now;
        if (secondStartNanos == 0) {
            secondStartNanos = now;
        }
        long elapsed = now - secondStartNanos;
        if (elapsed >= SECOND_NANOS && frames > 0) {
            finishSecond(now, elapsed);
        }
    }

    private static void resetSecond(long now) {
        secondStartNanos = now;
        frames = 0;
        secMaxFrameNanos = 0;
        secInvalid = false;
    }

    private static void finishSecond(long now, long elapsed) {
        if (frames > 0 && !active) {
            OWN_NANOS_PER_FRAME.add((int) Math.min(Integer.MAX_VALUE, secOwnNanos / frames));
        }
        secOwnNanos = 0;
        // Phase 9b: Grafikeinstellungen beobachten (auch mit offenem Menü – dort werden sie ja geändert)
        ClientSettingsWatcher.poll(Minecraft.getInstance());
        if (active) {
            sessionFrames += frames;
            RenderStats.countParticles();
        }
        double fps = frames * (double) SECOND_NANOS / elapsed;
        int maxFrame = (int) Math.min(Integer.MAX_VALUE, secMaxFrameNanos / 1_000_000L);
        boolean valid = !secInvalid;
        SEC_FPS_TENTHS.add((int) Math.round(fps * 10));
        SEC_MAX_FRAME_MS.add(maxFrame);
        GcMonitor.collect(secondStartNanos, GC_WINDOW);
        resetSecond(now);

        ClientPerformance.fps = fps;
        ClientPerformance.avgFrameMs = fps > 0 ? 1000.0 / fps : 0; // (frames ist hier schon zurückgesetzt)
        ClientPerformance.maxFrameMs = maxFrame;
        ClientPerformance.baselineFps = BASELINE.mean();
        ClientPerformance.baselineLearned = BASELINE.isLearned();
        ClientPerformance.available = true;

        int spikeMs = TickSleuthConfig.get(TickSleuthConfig.FRAME_SPIKE_MS);
        // 1.0.1: Ladephase – ruhig = kein langes Bild und mindestens 5 FPS; Sekunden mit offenem Menü zählen nur zur Höchstdauer
        if (de.ticksleuth.monitor.LoadingPhase.CLIENT.onSecond(now, valid ? maxFrame <= spikeMs && fps >= LOADING_CALM_FPS : null,
                TickSleuthConfig.get(TickSleuthConfig.WARMUP_SECONDS)) && !active) {
            lastSessionEndNanos = 0;
            consecutiveSessions = 0;
        }
        boolean loading = de.ticksleuth.monitor.LoadingPhase.CLIENT.active();
        if (!valid) {
            // Phase 9b: Die Analysezeit läuft auch mit offenem Menü weiter – vorher endete eine aus dem TickSleuth-Fenster
            // gestartete Analyse erst mit der nächsten gültigen Sekunde (im Modpack 389 s statt 30 s, 1 Messsekunde).
            if (active) {
                invalidSeconds++;
                if (now - startNanos >= durationNanos) {
                    finish(now, false);
                }
            }
            return;
        }
        VALID_FPS_TENTHS.add((int) Math.round(fps * 10));
        if (++secondsSinceSave >= BASELINE_SAVE_INTERVAL) {
            secondsSinceSave = 0;
            saveBaseline();
        }
        boolean warm = now - warmupUntilNanos >= 0;

        double dropFactor = 1.0 - TickSleuthConfig.get(TickSleuthConfig.FPS_DROP_PERCENT) / 100.0;
        double fps3 = VALID_FPS_TENTHS.mean(3) / 10.0;
        double limit = Math.min(NOTICEABLE_FPS, BASELINE.mean() * dropFactor);
        boolean drop = BASELINE.isLearned() && VALID_FPS_TENTHS.size() >= 3 && fps3 < limit;
        boolean spike = maxFrame > spikeMs;
        boolean lagSecond = (BASELINE.isLearned() && fps < limit) || spike;

        if (!lagSecond && !drop) {
            if (++normalStreak >= 60) {
                consecutiveSessions = 0;
            }
        } else {
            normalStreak = 0;
        }

        // Teil B2: FPS-Überwachung aus → keine Basislinie, keine automatischen Analysen (nur eine Analyse von Hand läuft)
        if (!active && ClientMonitorControl.enabled()) {
            if (warm && !loading && !lagSecond && !drop) {
                BASELINE.add(fps);
            }
            long cooldown = (TickSleuthConfig.get(TickSleuthConfig.RETRIGGER_COOLDOWN_SECONDS) * SECOND_NANOS)
                    << Math.min(Math.max(consecutiveSessions - 1, 0), 5);
            boolean cooldownOver = lastSessionEndNanos == 0 || now - lastSessionEndNanos >= cooldown;
            // in der Ladephase höchstens eine automatische Analyse
            if (warm && cooldownOver && !(loading && de.ticksleuth.monitor.LoadingPhase.CLIENT.autoAnalysed())
                    && TickSleuthConfig.get(TickSleuthConfig.AUTO_PROFILING)) {
                if (drop) {
                    start(now, Txt.of("ticksleuth.trigger.fps", fps3, BASELINE.mean()));
                } else if (spike) {
                    start(now, Txt.of("ticksleuth.trigger.frame", maxFrame));
                }
            }
        }

        if (active) {
            seconds++;
            sumFps += fps;
            minFps = Math.min(minFps, fps);
            maxFrameMs = Math.max(maxFrameMs, maxFrame);
            if (lagSecond) {
                lagSeconds++;
            }
            gcCount += GC_WINDOW.count;
            gcPauseMs += GC_WINDOW.pauseMs;
            maxGcPauseMs = Math.max(maxGcPauseMs, GC_WINDOW.maxPauseMs);
            maxHeapAfterGc = Math.max(maxHeapAfterGc, GC_WINDOW.maxHeapAfterPercent);
            if (now - startNanos >= durationNanos) {
                finish(now, false);
            }
        }
    }

    private static void start(long now, Txt trigger) {
        start(now, trigger, TickSleuthConfig.get(TickSleuthConfig.AUTO_PROFILE_SECONDS), false);
    }

    /**
     * Phase 9: Client-Analyse von Hand starten (Knopf im TickSleuth-Fenster). Render-Thread.
     *
     * @return false, wenn schon eine läuft oder keine Welt offen ist
     */
    public static boolean startManual(int seconds) {
        if (active || Minecraft.getInstance().level == null) {
            return false;
        }
        start(System.nanoTime(), Txt.of("ticksleuth.trigger.manual"), seconds, true);
        ClientMonitorControl.refresh(); // FPS-Überwachung aus: Listener für die Dauer der Analyse anmelden
        return true;
    }

    /** @return verbleibende Sekunden der laufenden Client-Analyse oder -1 */
    public static long remainingSeconds() {
        return active ? Math.max(0, (startNanos + durationNanos - System.nanoTime()) / SECOND_NANOS) : -1;
    }

    /** @return die letzten {@code n} Sekunden: {FPS, längstes Bild in ms}, älteste zuerst */
    public static int[][] history(int n) {
        int[] fps = SEC_FPS_TENTHS.copyLast(Math.min(n, SEC_FPS_TENTHS.size()));
        for (int i = 0; i < fps.length; i++) {
            fps[i] = Math.round(fps[i] / 10f);
        }
        return new int[][]{fps, SEC_MAX_FRAME_MS.copyLast(Math.min(n, SEC_MAX_FRAME_MS.size()))};
    }

    private static boolean manualSession;

    private static void start(long now, Txt trigger, int duration, boolean manual) {
        manualSession = manual;
        active = true;
        ClientPerformance.profiling = true;
        startNanos = now;
        durationNanos = duration * SECOND_NANOS;
        startInstant = Instant.now();
        triggerText = trigger;
        seconds = 0;
        invalidSeconds = 0;
        lagSeconds = 0;
        sumFps = 0;
        minFps = Double.MAX_VALUE;
        maxFrameMs = 0;
        gcCount = 0;
        gcPauseMs = 0;
        maxGcPauseMs = 0;
        maxHeapAfterGc = 0;
        sessionFrames = 0;
        windowLoadingSeconds = de.ticksleuth.monitor.LoadingPhase.CLIENT.seconds(now);
        if (windowLoadingSeconds >= 0 && !manual) {
            de.ticksleuth.monitor.LoadingPhase.CLIENT.markAutoAnalysed();
        }
        samplerSession = StackSampler.start(SamplerSession.Scope.CLIENT);
        RenderStats.begin();
        TickSleuth.LOGGER.info("[TickSleuth] Client: {} – analysis started for {} s ({}){}.", manual ? "manual analysis" : "performance drop detected",
                duration, trigger.get(de.ticksleuth.i18n.Lang.EN),
                windowLoadingSeconds >= 0 ? ", loading phase after joining (" + windowLoadingSeconds + " s) – not rated" : "");
    }

    private static void finish(long now, boolean silent) {
        active = false;
        ClientPerformance.profiling = false;
        lastSessionEndNanos = now;
        int loadingAt = windowLoadingSeconds;
        windowLoadingSeconds = -1;
        if (loadingAt < 0) {
            consecutiveSessions++; // Ladephase zählt nicht zur Dauerlast-Bremse
        } else if (!de.ticksleuth.monitor.LoadingPhase.CLIENT.active()) {
            lastSessionEndNanos = 0;
        }
        SamplerSession session = samplerSession;
        samplerSession = null;
        StackSampler.stop(session);
        de.ticksleuth.instrument.RenderSample render = RenderStats.end();
        long framesInWindow = sessionFrames;
        double windowSeconds = (now - startNanos) / 1e9;

        int secs = Math.max(1, seconds);
        // Phase 9b: ohne gültige Sekunde die FPS aus allen Bildern des Fensters (sonst stünde dort "Ø 0 FPS")
        double avgFps = seconds > 0 ? sumFps / secs : windowSeconds > 0 ? framesInWindow / windowSeconds : 0;
        double minFpsValue = seconds > 0 ? minFps : avgFps;
        Txt trigger = triggerText;
        if (invalidSeconds > 0 && invalidSeconds >= seconds) {
            trigger = Txt.of("ticksleuth.trigger.partial", trigger, seconds, seconds + invalidSeconds);
        }
        // GC als Ursache, wenn die längste GC-Pause einen Großteil des längsten Bildes erklärt
        LagType type = maxGcPauseMs >= 50 && maxGcPauseMs * 2 >= maxFrameMs ? LagType.GC : LagType.CLIENT_RENDER;
        String reportFile = LagReportWriter.fileName(startInstant, "client", type);
        LagEvent event = new LagEvent(
                LagHistory.nextId(), startInstant, (int) ((now - startNanos) / SECOND_NANOS), type, "Client", manualSession,
                trigger, lagSeconds,
                0, 0, 0, 0, 0,
                avgFps, minFpsValue,
                BASELINE.isLearned() ? BASELINE.mean() : 0, maxFrameMs,
                gcCount, gcPauseMs, maxGcPauseMs, maxHeapAfterGc,
                reportFile, null, null, loadingAt);
        TickSleuth.LOGGER.info("[TickSleuth] Client analysis finished: {} – {}{}", type.displayName(), LagNotifier.details(event),
                loadingAt >= 0 ? " – loading phase, not rated" : "");

        int timelineSeconds = Math.min(TIMELINE_CAPACITY, secs + REPORT_LEAD_SECONDS);
        int[][] timeline = {SEC_FPS_TENTHS.copyLast(timelineSeconds), SEC_MAX_FRAME_MS.copyLast(timelineSeconds)};
        for (int i = 0; i < timeline[0].length; i++) {
            timeline[0][i] = Math.round(timeline[0][i] / 10f);
        }
        var gcEvents = GcMonitor.eventsSince(startNanos - REPORT_LEAD_SECONDS * SECOND_NANOS);

        // Auswertung im Hintergrund (nach dem Stopp des Samplers), Meldung zurück auf dem Render-Thread
        TickSleuthWorker.submit("Client analysis", () -> {
            ProfileResult analysedProfile = session != null && session.result() != null
                    ? ModCostAnalyzer.analyzeClient(session.result(), (int) Math.min(Integer.MAX_VALUE, framesInWindow), windowSeconds, render)
                    : null;
            // 1.0.1: Ladephase – keine Hauptursache
            ProfileResult profile = analysedProfile != null && event.loadingPhase()
                    ? analysedProfile.withoutMainCause(Txt.of("ticksleuth.cause.loading_phase")) : analysedProfile;
            LagEvent withProfile = event.withProfile(profile);
            if (profile != null) {
                try {
                    var env = de.ticksleuth.environment.EnvironmentService.staticEnvironment();
                    var warnings = env != null ? de.ticksleuth.environment.EnvironmentChecks.run(env,
                            de.ticksleuth.environment.EnvironmentService.runtime(), null, de.ticksleuth.environment.ClientSnapshot.current())
                            : java.util.List.<de.ticksleuth.environment.EnvironmentWarning>of();
                    final LagEvent base = withProfile;
                    withProfile = withProfile.withAssessment(de.ticksleuth.i18n.Bi.of(() -> de.ticksleuth.analysis.Assessor.assessClient(base, profile, env, warnings)));
                } catch (RuntimeException ex) {
                    TickSleuth.LOGGER.warn("[TickSleuth] Client assessment failed: {}", ex.toString(), ex);
                }
            }
            final LagEvent analysed = withProfile;
            LagHistory.add(analysed);
            LagReportWriter.submit(analysed, null, timeline, gcEvents);
            if (!silent) {
                Minecraft.getInstance().execute(() -> notifyPlayer(analysed, System.nanoTime()));
            }
        });
    }

    /** Bestimmt den Schlüssel der aktuellen Welt bzw. des Servers und lädt die Basislinie. */
    private static void loadBaseline(Minecraft mc) {
        try {
            String readable;
            String unique;
            if (mc.getSingleplayerServer() != null) {
                Path world = mc.getSingleplayerServer().getWorldPath(LevelResource.ROOT).toAbsolutePath().normalize();
                readable = world.getFileName() != null ? world.getFileName().toString() : "world";
                unique = world.toString();
                baselineDescription = "Normal FPS for singleplayer world '" + readable + "'";
            } else {
                ServerData server = mc.getCurrentServer();
                readable = server != null ? server.ip : "unknown";
                unique = "server:" + readable;
                baselineDescription = "Normal FPS for server " + readable;
            }
            baselineKey = BaselineStore.key("client", readable, unique);
            BaselineStore.load(baselineKey, BASELINE, "client FPS, " + readable);
        } catch (RuntimeException e) {
            baselineKey = null;
            TickSleuth.LOGGER.warn("[TickSleuth] Cannot determine the key for the FPS baseline: {}", e.toString());
        }
    }

    /** Speichert die FPS-Basislinie im Hintergrund, sofern sie gelernt ist. */
    private static void saveBaseline() {
        String key = baselineKey;
        if (key == null || !BASELINE.isLearned()) {
            return;
        }
        double mean = BASELINE.mean();
        double variance = BASELINE.variance();
        long samples = BASELINE.samples();
        String description = baselineDescription;
        TickSleuthWorker.submit("Save FPS baseline",
                () -> BaselineStore.save(key, description, "FPS", mean, variance, samples));
    }

    /** Lokale Chat-Meldung (nur für diesen Spieler, kein Paket an den Server). */
    private static void notifyPlayer(LagEvent event, long now) {
        if (!TickSleuthConfig.get(TickSleuthConfig.CHAT_NOTIFICATIONS)) {
            return;
        }
        long cooldown = TickSleuthConfig.get(TickSleuthConfig.CHAT_COOLDOWN_SECONDS) * SECOND_NANOS;
        if (!event.manual() && lastChatNanos != 0 && now - lastChatNanos < cooldown) {
            return;
        }
        if (!event.manual() && LagNotifier.isRepeat(event, now)) {
            return; // gleiche, unveränderte Ursache wie zuletzt
        }
        if (!event.loadingPhase()) {
            // Ladephase: kurze Meldung, sperrt aber keine echte Lag-Meldung danach
            lastChatNanos = now;
            LagNotifier.remember(event, now);
        }
        Minecraft mc = Minecraft.getInstance();
        // Der Link zu /ticksleuth spikes funktioniert nur im Einzelspieler (Befehl läuft auf dem Server).
        mc.gui.getChat().addMessage(LagNotifier.buildMessage(event, mc.hasSingleplayerServer()).copy()
                .append(net.minecraft.network.chat.Component.literal(" " + L.tr("ticksleuth.chat.window_link")).withStyle(s -> s.withColor(net.minecraft.ChatFormatting.AQUA)
                        .withClickEvent(new net.minecraft.network.chat.ClickEvent(net.minecraft.network.chat.ClickEvent.Action.RUN_COMMAND,
                                "/ticksleuthgui problems"))
                        .withHoverEvent(new net.minecraft.network.chat.HoverEvent(net.minecraft.network.chat.HoverEvent.Action.SHOW_TEXT,
                                net.minecraft.network.chat.Component.literal(L.tr("ticksleuth.chat.window_link.hover")))))));
    }

}
