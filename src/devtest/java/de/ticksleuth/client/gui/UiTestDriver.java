package de.ticksleuth.client.gui;

import com.google.gson.JsonObject;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.client.ClientFrameMonitor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;

/**
 * Nur für Entwickler-Tests (Phase 9): mit {@code -Dticksleuth.uiTest=<name>} (z. B. über JAVA_TOOL_OPTIONS beim runClient)
 * verbindet sich der Dev-Client mit {@code -Dticksleuth.uiTest.server=localhost}, startet Analysen, öffnet jeden Tab bei
 * mehreren GUI-Skalierungen und in einem kleinen Fenster, macht Screenshots (run/screenshots/ticksleuth_<name>_…), prüft das
 * HUD und schreibt pro Seite eine Zusammenfassung ins Log ("[TickSleuth-UITest] …"). Danach beendet er das Spiel.
 * Ohne die Eigenschaft tut diese Klasse nichts.
 */
public final class UiTestDriver {

    private static final String NAME = System.getProperty("ticksleuth.uiTest");
    private static final String SERVER = System.getProperty("ticksleuth.uiTest.server");

    private static final List<Runnable> STEPS = new ArrayList<>();
    private static int wait;
    private static int step;
    private static boolean started;
    private static int ticksInWorld;
    private static int menuTicks;

    private UiTestDriver() {
    }

    public static boolean enabled() {
        return NAME != null && !NAME.isBlank();
    }

    /** Aufgerufen per Reflection aus {@code TickSleuthClient}, wenn {@code -Dticksleuth.uiTest} gesetzt ist. */
    public static void register() {
        if (enabled()) {
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(UiTestDriver::onClientTick);
        }
    }

    public static void onClientTick(ClientTickEvent.Post event) {
        if (!enabled()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (!started && "language".equals(System.getProperty("ticksleuth.uiTest.mode")) && menuTicks >= 0) {
            // Teil B: Config-Bildschirm im Hauptmenü – schon hier in der TickSleuth-Sprache (lokal gespeichert)
            if (menuTicks == 0 && mc.screen instanceof TitleScreen) {
                mc.setScreen(new net.neoforged.neoforge.client.gui.ConfigurationScreen(
                        net.neoforged.fml.ModList.get().getModContainerById(TickSleuth.MODID).orElseThrow(), mc.screen));
                menuTicks = 1;
            } else if (menuTicks > 0 && ++menuTicks == 40) {
                shot(mc, "menu_config");
                logLang("Hauptmenü");
            } else if (menuTicks == 50) {
                mc.setScreen(new TitleScreen());
                menuTicks = -1;
            }
            return;
        }
        if (!started) {
            if (mc.screen instanceof TitleScreen && SERVER != null) {
                started = true;
                mc.options.pauseOnLostFocus = false; // Testfenster hat oft keinen Fokus – kein Pausenmenü
                TickSleuth.LOGGER.info("[TickSleuth-UITest] Verbinde mit {}", SERVER);
                ConnectScreen.startConnecting(mc.screen, mc, ServerAddress.parseString(SERVER), new ServerData("dev", SERVER, ServerData.Type.OTHER),
                        false, null);
            }
            return;
        }
        if (mc.player == null || mc.level == null) {
            return;
        }
        if (++ticksInWorld == 1) {
            plan(mc);
        }
        if (wait > 0) {
            wait--;
            return;
        }
        if (step < STEPS.size()) {
            try {
                STEPS.get(step++).run();
            } catch (RuntimeException e) {
                TickSleuth.LOGGER.warn("[TickSleuth-UITest] Schritt {} fehlgeschlagen", step, e);
            }
        }
    }

    private static void then(int waitTicks, Runnable r) {
        STEPS.add(() -> {
            r.run();
            wait = waitTicks;
        });
    }

    /**
     * Phase 9b ({@code -Dticksleuth.uiTest.mode=settings}): (1) Client-Analyse bei offenem TickSleuth-Fenster muss nach 10 s enden,
     * (2) Sichtweite während einer Analyse erhöhen → Problem "Sichtweite erhöht" im Bericht.
     */
    private static void planSettings(Minecraft mc) {
        final int origRender = mc.options.renderDistance().get();
        final int origSim = mc.options.simulationDistance().get();
        then(300, () -> {
            mc.options.renderDistance().set(6);
            mc.options.simulationDistance().set(5);
            TickSleuth.LOGGER.info("[TickSleuth-UITest] Einstellungs-Test, Sichtweite 6, Simulationsweite 5");
        });
        then(300, () -> {
            mc.setScreen(new TickSleuthScreen("overview", null));
            TickSleuth.LOGGER.info("[TickSleuth-UITest] Analyse bei offenem Fenster gestartet: {}", ClientFrameMonitor.startManual(10));
        });
        then(10, () -> TickSleuth.LOGGER.info("[TickSleuth-UITest] nach 15 s: verbleibend {} (−1 = beendet)", ClientFrameMonitor.remainingSeconds()));
        then(100, () -> {
            mc.setScreen(null);
            TickSleuth.LOGGER.info("[TickSleuth-UITest] Analyse 2 gestartet: {}", ClientFrameMonitor.startManual(15));
        });
        then(100, () -> {
            // Phase 10: zwei Einstellungen gleichzeitig → EIN zusammengefasstes Problem; nur die Sichtweite wird zurückgestellt
            mc.options.renderDistance().set(16);
            mc.options.simulationDistance().set(12);
            TickSleuth.LOGGER.info("[TickSleuth-UITest] Sichtweite 6 → 16, Simulationsweite 5 → 12");
        });
        then(300, () -> {
            mc.options.renderDistance().set(6);
            TickSleuth.LOGGER.info("[TickSleuth-UITest] Sichtweite 16 → 6");
        });
        then(20, () -> TickSleuth.LOGGER.info("[TickSleuth-UITest] verbleibend {} (−1 = beendet)", ClientFrameMonitor.remainingSeconds()));
        then(20, () -> {
            TickSleuth.LOGGER.info("[TickSleuth-UITest] Einstellungs-Test fertig");
            mc.options.renderDistance().set(origRender);
            mc.options.simulationDistance().set(origSim);
            mc.options.save();
            mc.stop();
        });
    }

    /**
     * 1.0.1 ({@code -Dticksleuth.uiTest.mode=loading}): Client-Analyse direkt nach dem Beitritt → als Ladephase gekennzeichnet
     * (nicht bewertet); nach dem Ende der Ladephase (warmupSeconds + 20 ruhige Sekunden) eine zweite → normal bewertet.
     */
    private static void planLoading(Minecraft mc) {
        then(100, () -> TickSleuth.LOGGER.info("[TickSleuth-UITest] Ladephase aktiv={} seit {} s; Analyse 1: {}",
                de.ticksleuth.monitor.LoadingPhase.CLIENT.active(),
                de.ticksleuth.monitor.LoadingPhase.CLIENT.seconds(System.nanoTime()), ClientFrameMonitor.startManual(4)));
        then(100, () -> mc.setScreen(new TickSleuthScreen("overview", null)));
        then(60, () -> {
            shot(mc, "loading_overview");
            mc.setScreen(null);
        });
        then(10, () -> {
        });
        STEPS.add(() -> {
            // warten, bis die Ladephase vorbei ist (höchstens 6 min)
            if (de.ticksleuth.monitor.LoadingPhase.CLIENT.active() && ticksInWorld < 20 * 400) {
                step--;
                wait = 20;
                return;
            }
            TickSleuth.LOGGER.info("[TickSleuth-UITest] Ladephase aktiv={} nach {} Ticks in der Welt; Analyse 2: {}",
                    de.ticksleuth.monitor.LoadingPhase.CLIENT.active(), ticksInWorld, ClientFrameMonitor.startManual(4));
            wait = 160;
        });
        then(60, () -> mc.setScreen(new TickSleuthScreen("overview", null)));
        then(40, () -> {
            shot(mc, "rated_overview");
            mc.setScreen(null);
        });
        then(20, () -> {
            TickSleuth.LOGGER.info("[TickSleuth-UITest] Ladephasen-Test fertig");
            mc.stop();
        });
    }

    private static void shot(Minecraft mc, String file) {
        Screenshot.grab(mc.gameDirectory, "ticksleuth_" + NAME + "_" + file + ".png", mc.getMainRenderTarget(), c -> {
        });
    }

    /** Teil B: Sprache von TickSleuth und von Minecraft an einigen Stellen ins Log. */
    private static void logLang(String where) {
        TickSleuth.LOGGER.info("[TickSleuth-UITest] Sprache ({}): Spiel={} Wahl={} TickSleuth={} | Config-Label='{}' Tooltip='{}' | Taste='{}' | "
                        + "Vanilla 'options.controls'='{}'", where, de.ticksleuth.client.ClientLang.gameCode(),
                de.ticksleuth.client.ClientLang.preference(), de.ticksleuth.client.ClientLang.current().code(),
                net.minecraft.network.chat.Component.translatable("ticksleuth.configuration.clientLanguage").getString(),
                net.minecraft.network.chat.Component.translatable("ticksleuth.configuration.monitorMode").getString(),
                TickSleuthKeys.HUD.getTranslatedKeyMessage().getString(),
                net.minecraft.network.chat.Component.translatable("options.controls").getString());
    }

    /**
     * Teil B ({@code -Dticksleuth.uiTest.mode=language}): /ticksleuth language, Auswahl im Fenster, HUD, Export, Config-Bildschirm,
     * danach umgekehrt (Spielsprache wechseln). Die Chat-Antworten stehen im Client-Log ("[CHAT]").
     */
    private static void planLanguage(Minecraft mc) {
        then(300, () -> logLang("in der Welt"));
        then(60, () -> mc.player.connection.sendCommand("ticksleuth language"));
        then(60, () -> mc.player.connection.sendCommand("ticksleuth language en"));
        then(10, () -> {
            logLang("nach /ticksleuth language en");
            mc.setScreen(new TickSleuthScreen("overview", null));
        });
        then(60, () -> shot(mc, "en_overview"));
        then(5, () -> {
            if (mc.screen instanceof TickSleuthScreen s) {
                s.open("settings", null);
            }
        });
        then(60, () -> shot(mc, "en_settings"));
        then(5, () -> {
            mc.setScreen(null);
            TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_ENABLED, true);
        });
        then(40, () -> shot(mc, "en_hud"));
        then(5, () -> {
            TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_ENABLED, false);
            mc.player.connection.sendCommand("ticksleuth status");
        });
        then(60, () -> mc.player.connection.sendCommand("ticksleuth start 5"));
        then(200, () -> mc.player.connection.sendCommand("ticksleuth export"));
        then(80, () -> mc.setScreen(new net.neoforged.neoforge.client.gui.ConfigurationScreen(
                net.neoforged.fml.ModList.get().getModContainerById(TickSleuth.MODID).orElseThrow(), null)));
        then(40, () -> {
            shot(mc, "en_config");
            logLang("Config-Bildschirm nach en");
            mc.setScreen(new TickSleuthScreen("settings", null));
        });
        // Auswahl im Fenster (wie ein Klick auf die Einstellung) → Deutsch
        then(20, () -> ClientViews.applyClientSetting("language", "de_de"));
        then(60, () -> {
            logLang("nach Fenster-Auswahl de_de");
            shot(mc, "de_settings");
            mc.setScreen(null);
            mc.player.connection.sendCommand("ticksleuth language");
        });
        // umgekehrt: Spielsprache Englisch, TickSleuth Deutsch
        then(60, () -> {
            mc.getLanguageManager().setSelected("en_us");
            mc.options.languageCode = "en_us";
            mc.reloadResourcePacks();
        });
        then(200, () -> {
            logLang("Spielsprache en_us, Wahl de_de");
            mc.setScreen(new TickSleuthScreen("overview", null));
        });
        then(60, () -> {
            shot(mc, "game_en_ts_de_overview");
            mc.setScreen(new net.neoforged.neoforge.client.gui.ConfigurationScreen(
                    net.neoforged.fml.ModList.get().getModContainerById(TickSleuth.MODID).orElseThrow(), null));
        });
        then(40, () -> {
            shot(mc, "game_en_ts_de_config");
            mc.setScreen(null);
            mc.player.connection.sendCommand("ticksleuth status");
        });
        // Endzustand für den nächsten Lauf (Hauptmenü-Test): Spielsprache zurück auf Deutsch, TickSleuth Englisch
        then(60, () -> mc.player.connection.sendCommand("ticksleuth language en"));
        then(40, () -> {
            mc.getLanguageManager().setSelected("de_de");
            mc.options.languageCode = "de_de";
            mc.options.save();
            logLang("Ende");
        });
        then(40, () -> {
            TickSleuth.LOGGER.info("[TickSleuth-UITest] Fertig – beende das Spiel.");
            mc.stop();
        });
    }

    /** Teil B2: FPS-Überwachung des Clients – Zustand und Nachweis ins Log. */
    private static void logMonitor(String where) {
        TickSleuth.LOGGER.info("[TickSleuth-UITest] Client-Monitor ({}): Einstellung={} angemeldet={} Bild-Listener-Aufrufe={} Kosten={} GC-Listener={}",
                where, de.ticksleuth.client.ClientMonitorControl.enabled(), de.ticksleuth.client.ClientMonitorControl.registered(),
                de.ticksleuth.client.ClientFrameMonitor.listenerCalls(), de.ticksleuth.client.ClientMonitorControl.cost(),
                de.ticksleuth.monitor.GcMonitor.isInstalled());
    }

    /** Teil B2 ({@code -Dticksleuth.uiTest.mode=monitor}): /ticksleuth client monitor, Fenster, Client-Analyse bei ausgeschalteter Überwachung. */
    private static void planMonitor(Minecraft mc) {
        then(300, () -> logMonitor("Start"));
        then(20, () -> mc.player.connection.sendCommand("ticksleuth client monitor"));
        then(40, () -> mc.player.connection.sendCommand("ticksleuth client monitor off"));
        then(40, () -> logMonitor("nach off"));
        then(100, () -> {
            logMonitor("5 s später (Aufrufe müssen gleich bleiben)");
            mc.setScreen(new TickSleuthScreen("settings", null));
        });
        then(60, () -> {
            shot(mc, "settings_off");
            mc.setScreen(new TickSleuthScreen("overview", null));
        });
        then(60, () -> {
            shot(mc, "overview_off");
            mc.setScreen(null);
            TickSleuth.LOGGER.info("[TickSleuth-UITest] Client-Analyse von Hand bei ausgeschalteter Überwachung: {}",
                    de.ticksleuth.client.ClientFrameMonitor.startManual(5));
        });
        then(40, () -> logMonitor("während Client-Analyse"));
        then(160, () -> logMonitor("nach Client-Analyse"));
        then(20, () -> mc.player.connection.sendCommand("ticksleuth monitor"));
        then(40, () -> mc.setScreen(new TickSleuthScreen("settings", null)));
        then(5, () -> ClientViews.applyClientSetting("fpsMonitor", "true"));
        then(60, () -> {
            logMonitor("nach Fenster: an");
            shot(mc, "settings_on");
            mc.setScreen(null);
        });
        then(40, () -> {
            TickSleuth.LOGGER.info("[TickSleuth-UITest] Fertig – beende das Spiel.");
            mc.stop();
        });
    }

    private static void plan(Minecraft mc) {
        if ("monitor".equals(System.getProperty("ticksleuth.uiTest.mode"))) {
            planMonitor(mc);
            return;
        }
        if ("settings".equals(System.getProperty("ticksleuth.uiTest.mode"))) {
            planSettings(mc);
            return;
        }
        if ("language".equals(System.getProperty("ticksleuth.uiTest.mode"))) {
            planLanguage(mc);
            return;
        }
        if ("loading".equals(System.getProperty("ticksleuth.uiTest.mode"))) {
            planLoading(mc);
            return;
        }
        then(500, () -> TickSleuth.LOGGER.info("[TickSleuth-UITest] In der Welt als {}", mc.player.getGameProfile().getName()));
        // Daten erzeugen: Server-Analyse, Client-Analyse, Mob-Diagnose (als Nicht-Admin lehnt der Server ab – auch das wird geprüft)
        then(20, () -> mc.player.connection.sendCommand("ticksleuth start 10"));
        then(20, () -> ClientFrameMonitor.startManual(10));
        then(560, () -> mc.player.connection.sendCommand("ticksleuth mob at ~ ~ ~ 24"));
        then(40, () -> mc.player.connection.sendCommand("ticksleuth compare"));
        int[] scales = java.util.Arrays.stream(System.getProperty("ticksleuth.uiTest.scales", "2,3,1").split(",")).mapToInt(Integer::parseInt).toArray();
        for (int scale : scales) {
            then(10, () -> {
                mc.options.guiScale().set(scale);
                mc.resizeDisplay();
                mc.setScreen(new TickSleuthScreen("overview", null));
            });
            for (String tab : TickSleuthScreen.TABS) {
                then(50, () -> {
                    if (mc.screen instanceof TickSleuthScreen s) {
                        s.open(tab, null);
                    }
                });
                then(5, () -> {
                    shot(mc, "s" + scale + "_" + tab);
                    logPage(tab, "");
                });
            }
        }
        // Mod-Details
        then(10, () -> {
            mc.options.guiScale().set(2);
            mc.resizeDisplay();
            if (mc.screen instanceof TickSleuthScreen s) {
                s.open("mods", "minecraft");
            }
        });
        then(50, () -> {
        });
        then(5, () -> {
            shot(mc, "s2_mods_detail");
            logPage("mods", "minecraft");
        });
        // kleinste GUI-Fläche: 1280×960 bei Größe 4 = 320×240 (Minecraft erlaubt nicht weniger) → Umschalter statt Seitenleiste
        then(10, () -> GLFW.glfwSetWindowSize(mc.getWindow().getWindow(), 1280, 960));
        then(20, () -> {
            mc.options.guiScale().set(4);
            mc.resizeDisplay();
        });
        for (String tab : TickSleuthScreen.TABS) {
            then(50, () -> {
                if (mc.screen instanceof TickSleuthScreen s) {
                    s.open(tab, null);
                }
            });
            then(5, () -> shot(mc, "small_" + tab));
        }
        then(10, () -> {
            GLFW.glfwSetWindowSize(mc.getWindow().getWindow(), 1280, 720);
            mc.options.guiScale().set(2);
            mc.resizeDisplay();
            mc.setScreen(null);
        });
        // HUD
        then(60, () -> {
            TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_ENABLED, true);
        });
        then(5, () -> shot(mc, "hud_topleft"));
        then(40, () -> {
            TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_CORNER, TickSleuthClientConfig.Corner.BOTTOM_RIGHT);
            TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_SCALE, 1.5);
        });
        then(5, () -> shot(mc, "hud_bottomright"));
        then(20, () -> mc.getDebugOverlay().toggleOverlay());
        then(5, () -> shot(mc, "hud_f3_hidden"));
        then(20, () -> {
            mc.getDebugOverlay().toggleOverlay();
            mc.options.hideGui = true;
        });
        then(5, () -> shot(mc, "hud_f1_hidden"));
        then(10, () -> {
            mc.options.hideGui = false;
            TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_ENABLED, false);
            TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_CORNER, TickSleuthClientConfig.Corner.TOP_LEFT);
            TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_SCALE, 1.0);
            // Rechte-Probe: eine Server-Einstellung ändern (als Nicht-Admin muss der Server ablehnen)
            GuiClient.setting("notifications.cooldownSeconds", "310");
        });
        then(40, () -> GuiClient.setting("notifications.cooldownSeconds", "300"));
        then(40, () -> {
            TickSleuth.LOGGER.info("[TickSleuth-UITest] Fertig – beende das Spiel.");
            mc.stop();
        });
    }

    private static void logPage(String tab, String arg) {
        JsonObject p = GuiClient.page(tab, arg);
        if (p == null) {
            TickSleuth.LOGGER.info("[TickSleuth-UITest] Seite {}/{}: keine Server-Seite (Server ohne TickSleuth oder noch nicht geladen)", tab, arg);
            return;
        }
        String json = p.toString();
        TickSleuth.LOGGER.info("[TickSleuth-UITest] Seite {}/{}: admin={} discord={} Blöcke={} Zeichen={} Teleport={} Koordinaten={} Discord-Text={} Webhook-URL={}",
                tab, arg, p.has("admin") ? p.get("admin").getAsBoolean() : "?", p.has("discord") ? p.get("discord").getAsBoolean() : "-",
                p.getAsJsonArray("blocks").size(), json.length(), json.contains("tp @s"), json.contains("\"where\"") || json.contains("\"Wo\""),
                json.toLowerCase().contains("discord") || json.toLowerCase().contains("webhook"), json.contains("/api/webhooks/"));
    }
}
