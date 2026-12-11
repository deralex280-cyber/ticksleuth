package de.ticksleuth;

import com.mojang.logging.LogUtils;
import de.ticksleuth.command.TickSleuthCommand;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.core.TickSleuthWorker;
import de.ticksleuth.monitor.ServerLagDetector;
import de.ticksleuth.monitor.ServerTickMonitor;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLLoadCompleteEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerAboutToStartEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import org.slf4j.Logger;

/**
 * Haupteinstiegspunkt von TickSleuth (läuft auf Client UND Dedicated Server).
 * <p>
 * Hier wird ausschließlich Code registriert, der auf beiden Seiten existiert.
 * Client-spezifischer Code liegt in {@link de.ticksleuth.client.TickSleuthClient}
 * und wird von NeoForge nur auf dem physischen Client geladen.
 * <p>
 * Während des (parallelen) Mod-Ladens tut TickSleuth bewusst nichts außer Listener und Config zu
 * registrieren. Eigene Arbeit (Umgebungserkennung, GC-Überwachung) beginnt erst mit
 * {@link FMLLoadCompleteEvent}, damit TickSleuth das Laden anderer Mods nicht beeinflusst.
 */
@Mod(TickSleuth.MODID)
public final class TickSleuth {

    /** Mod-ID, muss mit neoforge.mods.toml übereinstimmen. */
    public static final String MODID = "ticksleuth";

    /** Gemeinsamer Logger, Ausgaben erscheinen in logs/latest.log mit Präfix [TickSleuth]. */
    public static final Logger LOGGER = LogUtils.getLogger();

    /** Versionsstring der Mod, wird beim Konstruieren aus den Metadaten gelesen. */
    private static String version = "unbekannt";

    public TickSleuth(IEventBus modBus, ModContainer container) {
        version = container.getModInfo().getVersion().toString();
        // Daten der Vorgängerversion LagLens einmalig kopieren – vor registerConfig, damit NeoForge schon die übernommene
        // ticksleuth-common.toml liest
        de.ticksleuth.core.LegacyMigration.run();

        // config/ticksleuth-common.toml (Standard-Dateiname für COMMON-Configs)
        container.registerConfig(ModConfig.Type.COMMON, TickSleuthConfig.SPEC);

        // Mod-Bus: Lebenszyklus-Events der Mod
        modBus.addListener(this::onLoadComplete);
        // Phase 8b: optionale Pakete für /ticksleuth share setup (Zwischenablage → Server)
        modBus.addListener(de.ticksleuth.share.ShareNetwork::register);
        // Phase 9: optionale Pakete für das TickSleuth-Fenster und das HUD
        modBus.addListener(de.ticksleuth.gui.GuiNetwork::register);

        // Spiel-Bus: Befehle und Server-Lebenszyklus
        NeoForge.EVENT_BUS.addListener(TickSleuthCommand::onRegisterCommands);
        // Kurzform /ts zuletzt anmelden – nur, wenn keine andere Mod "ts" belegt
        NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, TickSleuthCommand::registerAlias);
        NeoForge.EVENT_BUS.addListener(TickSleuth::onServerAboutToStart);
        NeoForge.EVENT_BUS.addListener(TickSleuth::onServerStarted);
        NeoForge.EVENT_BUS.addListener(TickSleuth::onServerStopping);
        NeoForge.EVENT_BUS.addListener(TickSleuth::onPlayerLoggedIn);

        // Dauer-Monitor: Die Tick-Listener (Pre so früh wie möglich, Post so spät wie möglich) meldet MonitorControl je nach
        // Modus an (Teil B2: auto immer, manual nur während einer Messung, off nie).
        // Hand-Änderungen an ticksleuth-common.toml (z. B. monitor.mode) sofort umsetzen
        modBus.addListener((net.neoforged.fml.event.config.ModConfigEvent.Reloading e) -> {
            if (e.getConfig().getSpec() == TickSleuthConfig.SPEC) {
                de.ticksleuth.monitor.MonitorControl.onConfigReloaded();
            }
        });

        // Entity- und Level-Tick-Listener (Instrumentierung, Mob-Diagnose) meldet instrument/TickListeners nur an, solange
        // gemessen wird – ohne Analyse kosten sie so nichts.

        LOGGER.info("[TickSleuth] Loading version {}.", version);
    }

    private void onLoadComplete(FMLLoadCompleteEvent event) {
        // Einmalige Start-Arbeit im Hintergrund (Umgebungserkennung, Mod-Zuordnung, Mixin-Selbsttest, Mod-Inhalte, Kalibrierung) –
        // Teil B2: im Monitor-Modus "off" erst, wenn TickSleuth wieder gebraucht wird
        de.ticksleuth.monitor.MonitorControl.onLoadComplete();
        // Alte LagLens-JAR noch installiert? Dann würden beide messen (eigene Klasse der Vorgängerversion, nicht nur die Mod-ID –
        // eine fremde Mod mit der ID "laglens" ist kein Problem)
        try {
            Class.forName("de.laglens.LagLens", false, TickSleuth.class.getClassLoader());
            LOGGER.warn("[TickSleuth] The old version (LagLens, laglens-*.jar) is still installed – please remove it from the mods "
                    + "folder, otherwise both measure. Its data has already been taken over.");
        } catch (ClassNotFoundException | LinkageError ignored) {
            // nicht installiert – gut
        }
        // Letzte Selbsttest-Ergebnisse laden (für /ticksleuth status und Berichte nach einem Neustart)
        TickSleuthWorker.submit("Load self-test results", de.ticksleuth.monitor.SelfTest::loadSaved);
    }

    private static void onServerAboutToStart(ServerAboutToStartEvent event) {
        // Jede (auch neue Einzelspieler-)Welt beginnt mit frischem Monitor und neuer Basislinie.
        ServerTickMonitor.reset(event.getServer());
        ServerLagDetector.reset(event.getServer());
        de.ticksleuth.monitor.MonitorControl.onServerStarting(event.getServer());
    }

    private static void onServerStarted(ServerStartedEvent event) {
        // Aufwärmzeit erst ab hier zählen – das Laden der Welt davor ist kein Lag.
        ServerTickMonitor.restartWarmup();
        de.ticksleuth.monitor.LoadingPhase.SERVER.begin(System.nanoTime());
        de.ticksleuth.monitor.MonitorMode mode = de.ticksleuth.monitor.MonitorControl.mode();
        LOGGER.info("[TickSleuth] Server started ({}). Monitor mode: {}.",
                event.getServer().isDedicatedServer() ? "dedicated server" : "singleplayer/integrated server",
                mode == de.ticksleuth.monitor.MonitorMode.AUTO ? "auto (continuous monitor and lag detection active)"
                        : mode == de.ticksleuth.monitor.MonitorMode.MANUAL ? "manual (measuring only with /ticksleuth start, mob, selftest)"
                        : "off (idle)");
    }

    private static void onPlayerLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        // Einzelspieler: Erst wenn der Besitzer beitritt, werden die Chunks um ihn geladen bzw.
        // generiert. Diese Phase gehört zur Aufwärmzeit und wird nicht als Lag gemeldet.
        if (event.getEntity() instanceof ServerPlayer player && !player.server.isDedicatedServer()
                && player.server.isSingleplayerOwner(player.getGameProfile())) {
            ServerTickMonitor.restartWarmup();
            de.ticksleuth.monitor.LoadingPhase.SERVER.begin(System.nanoTime());
        }
    }

    private static void onServerStopping(ServerStoppingEvent event) {
        ServerLagDetector.onServerStopping(event.getServer());
        ServerTickMonitor.stop();
        de.ticksleuth.monitor.MonitorControl.onServerStopped();
    }

    /** @return die Version der Mod aus neoforge.mods.toml. */
    public static String version() {
        return version;
    }
}
