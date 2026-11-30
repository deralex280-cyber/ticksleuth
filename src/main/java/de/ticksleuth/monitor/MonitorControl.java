package de.ticksleuth.monitor;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.core.TickSleuthWorker;
import net.minecraft.server.MinecraftServer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Teil B2: schaltet den Server-Monitor je nach Modus ({@link MonitorMode}) an und ab.
 * <p>
 * Die Tick-Listener ({@link ServerTickMonitor}) und die GC-Benachrichtigungen sind nur angemeldet, wenn sie gebraucht werden:
 * im Modus auto immer, in manual nur während einer Messung (/ticksleuth start, mob, selftest), in off nie. Die Mixins bleiben
 * geladen, prüfen aber nur ihr volatile Flag ({@link de.ticksleuth.core.Profiling#active}) – ohne Messung tun sie nichts.
 * <p>
 * Die Wahl steht in ticksleuth-common.toml (monitor.mode) und gilt damit nach einem Neustart weiter. Eine Pause
 * (/ticksleuth monitor pause &lt;minuten&gt;) wirkt wie manual und endet von selbst (nur bis zum Neustart).
 */
public final class MonitorControl {

    private static final Consumer<ServerTickEvent.Pre> PRE = ServerTickMonitor::onTickPre;
    private static final Consumer<ServerTickEvent.Post> POST = ServerTickMonitor::onTickPost;
    private static final AtomicBoolean STARTUP_DONE = new AtomicBoolean();

    private static volatile boolean ticking;
    private static volatile long pauseUntilMillis;
    private static int pauseGeneration;
    private static MinecraftServer server;
    /** Zeitpunkt der letzten An-/Abmeldung bzw. des letzten Moduswechsels (für /ticksleuth monitor). */
    private static volatile long sinceMillis = System.currentTimeMillis();
    /** Listener-Aufrufe zu diesem Zeitpunkt. */
    private static volatile long callsAtSince;

    /** @return Aufrufe der Tick-Listener seit {@link #sinceMillis()} */
    public static long callsSince() {
        return ServerTickMonitor.listenerCalls() - callsAtSince;
    }

    private static void mark() {
        sinceMillis = System.currentTimeMillis();
        callsAtSince = ServerTickMonitor.listenerCalls();
    }

    private MonitorControl() {
    }

    // ------------------------------------------------------------------ Zustand

    /** @return Modus laut Config (ohne Pause) */
    public static MonitorMode configured() {
        try {
            return MonitorMode.fromId(TickSleuthConfig.get(TickSleuthConfig.MONITOR_MODE));
        } catch (RuntimeException e) {
            return MonitorMode.AUTO;
        }
    }

    /** @return wirksamer Modus: während einer Pause manual, sonst der eingestellte */
    public static MonitorMode mode() {
        MonitorMode m = configured();
        return m == MonitorMode.AUTO && paused() ? MonitorMode.MANUAL : m;
    }

    public static boolean paused() {
        long until = pauseUntilMillis;
        return until != 0 && System.currentTimeMillis() < until;
    }

    /** @return verbleibende Pause in Sekunden oder -1 */
    public static long pauseRemainingSeconds() {
        return paused() ? Math.max(0, (pauseUntilMillis - System.currentTimeMillis()) / 1000) : -1;
    }

    /** @return true, wenn die Tick-Listener gerade angemeldet sind */
    public static boolean ticking() {
        return ticking;
    }

    /** @return seit wann der aktuelle Zustand (an/ab) gilt */
    public static long sinceMillis() {
        return sinceMillis;
    }

    // ------------------------------------------------------------------ Lebenszyklus

    /** Nach dem Laden aller Mods: einmalige Start-Arbeit – im Modus off erst, wenn TickSleuth gebraucht wird. */
    public static void onLoadComplete() {
        if (configured() != MonitorMode.OFF) {
            startupWork();
        } else {
            TickSleuth.LOGGER.info("[TickSleuth] Monitor mode 'off' – TickSleuth stays idle (switch on: /ticksleuth monitor auto).");
        }
    }

    /**
     * Einmalige Start-Arbeit im Hintergrund: Umgebungserkennung, Mod-Zuordnung, Mixin-Selbsttest, Mod-Inhalte, Kalibrierung.
     * Mehrfache Aufrufe sind harmlos.
     */
    public static void startupWork() {
        if (!STARTUP_DONE.compareAndSet(false, true)) {
            return;
        }
        de.ticksleuth.environment.EnvironmentService.startDetection();
        TickSleuthWorker.submit("Mod attribution", de.ticksleuth.attribution.ModResolver::init);
        TickSleuthWorker.submit("Check mixin detection", de.ticksleuth.attribution.MixinInspector::selfCheck);
        TickSleuthWorker.submit("Count mod contents", de.ticksleuth.analysis.ModContent::logSummary);
        TickSleuthWorker.submit("Calibrate overhead", de.ticksleuth.instrument.Instrumentation::calibrate);
    }

    /** Server startet (ServerAboutToStart). */
    public static void onServerStarting(MinecraftServer s) {
        server = s;
        refresh();
    }

    /** Server stoppt: alles abmelden, Pause vergessen. */
    public static void onServerStopped() {
        server = null;
        pauseUntilMillis = 0;
        pauseGeneration++;
        if (ticking) {
            unregister();
        }
    }

    /**
     * Server-Thread: meldet die Listener an bzw. ab, je nachdem, ob sie gerade gebraucht werden. Aufruf nach jedem
     * Moduswechsel und am Anfang/Ende jeder Messung.
     */
    public static void refresh() {
        boolean want = server != null && (mode() == MonitorMode.AUTO || ServerLagDetector.isActive()
                || de.ticksleuth.mob.MobDiag.running() || SelfTest.running());
        if (want && !ticking) {
            register();
        } else if (!want && ticking) {
            unregister();
        }
    }

    private static void register() {
        ServerTickMonitor.resumeAfterGap();
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, PRE);
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, POST);
        GcMonitor.setNeeded("server", true);
        ticking = true;
        mark();
        TickSleuth.LOGGER.debug("[TickSleuth] Server monitor listeners registered.");
    }

    private static void unregister() {
        NeoForge.EVENT_BUS.unregister(PRE);
        NeoForge.EVENT_BUS.unregister(POST);
        GcMonitor.setNeeded("server", false);
        ticking = false;
        mark();
        TickSleuth.LOGGER.debug("[TickSleuth] Server monitor listeners unregistered.");
    }

    // ------------------------------------------------------------------ Umschalten

    /**
     * Server-Thread: neuen Modus setzen und speichern (Befehl, Fenster). Beendet laufende Messungen, wenn sie im neuen Modus
     * nicht mehr erlaubt sind.
     */
    public static void setMode(MonitorMode m) {
        TickSleuthConfig.MONITOR_MODE.set(m.id);
        TickSleuthConfig.SPEC.save();
        TickSleuthConfig.MONITOR_MODE.clearCache();
        pauseUntilMillis = 0;
        pauseGeneration++;
        applyMode();
        TickSleuth.LOGGER.info("[TickSleuth] Monitor mode: {}", m.id);
    }

    /** Server-Thread: Pause (wirkt wie manual) für {@code minutes}, danach von selbst wieder auto. */
    public static void pause(int minutes) {
        pauseUntilMillis = System.currentTimeMillis() + minutes * 60_000L;
        int gen = ++pauseGeneration;
        CompletableFuture.runAsync(() -> {
            MinecraftServer srv = server;
            if (srv != null) {
                srv.execute(() -> endPause(gen));
            }
        }, CompletableFuture.delayedExecutor(minutes, TimeUnit.MINUTES));
        applyMode();
        TickSleuth.LOGGER.info("[TickSleuth] Monitor paused for {} min.", minutes);
    }

    private static void endPause(int gen) {
        if (gen != pauseGeneration || pauseUntilMillis == 0) {
            return; // inzwischen anders entschieden
        }
        pauseUntilMillis = 0;
        applyMode();
        TickSleuth.LOGGER.info("[TickSleuth] Monitor pause over – mode {} again.", configured().id);
        de.ticksleuth.command.MonitorModeCommand.announcePauseOver(server);
    }

    /** Config-Datei wurde von Hand geändert (NeoForge lädt sie neu). */
    public static void onConfigReloaded() {
        MinecraftServer s = server;
        if (s != null) {
            s.execute(MonitorControl::applyMode);
        }
    }

    /** Server-Thread: Folgen des wirksamen Modus umsetzen. */
    private static void applyMode() {
        MonitorMode m = mode();
        mark();
        if (m != MonitorMode.OFF) {
            startupWork();
        }
        if (m == MonitorMode.OFF) {
            // komplett ruhig: laufende Messungen beenden (ohne Chat)
            SelfTest.abort();
            de.ticksleuth.mob.MobDiag.abort();
            if (server != null) {
                ServerLagDetector.stopSilently(server);
            }
        } else if (m == MonitorMode.MANUAL) {
            ServerLagDetector.abortNormalSampleIfRunning();
        } else {
            // zurück auf auto: Aufwärmzeit neu, damit die Lücke nicht als Lag zählt
            ServerTickMonitor.restartWarmup();
        }
        refresh();
    }
}
