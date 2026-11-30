package de.ticksleuth.client;

import de.ticksleuth.TickSleuth;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Client-Einstiegspunkt. Wird durch {@code dist = Dist.CLIENT} ausschließlich auf dem
 * physischen Client geladen – der Dedicated Server lädt diese Klasse (und damit alle
 * Client-Klassen wie Minecraft, Screen, RenderSystem) nie.
 * <p>
 * Alles in {@code de.ticksleuth.client} darf Client-Klassen verwenden; Code außerhalb dieses
 * Pakets darf NIE direkt auf {@code de.ticksleuth.client} zugreifen.
 */
@Mod(value = TickSleuth.MODID, dist = Dist.CLIENT)
public final class TickSleuthClient {

    public TickSleuthClient(IEventBus modBus, ModContainer container) {
        // Mod-Liste → TickSleuth → "Konfiguration" öffnet einen automatisch erzeugten Einstellungs-Screen.
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
        modBus.addListener(TickSleuthClient::onClientSetup);

        // Phase 10, Teil B: TickSleuth-Sprache (eigene Wahl oder Spielsprache) an den Render-Thread binden (Fenster, HUD, lokale
        // Chat-Meldungen) und beim Betreten eines Servers mit TickSleuth abgleichen
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, ClientLang::onClientTick);
        NeoForge.EVENT_BUS.addListener(ClientLang::onLoggingIn);
        // GPU, Fenster und Grafikeinstellungen für die Umgebungserkennung (/ticksleuth system)
        NeoForge.EVENT_BUS.addListener(ClientEnvironmentDetector::onClientTick);

        // Dauer-Monitor für FPS und Frame-Zeiten (frühestmöglich im Bild, damit das Intervall stimmt)
        // Teil B2: der Bild-Listener wird je nach Einstellung (FPS-Überwachung an/aus) an- und abgemeldet
        NeoForge.EVENT_BUS.addListener(ClientMonitorControl::onClientTick);
        NeoForge.EVENT_BUS.addListener(ClientMonitorControl::register);

        // Phase 8: /ticksleuthopen – öffnet Berichte aus Chat-Links im Browser
        NeoForge.EVENT_BUS.addListener(OpenFileCommand::register);

        // Phase 9: Fenster, HUD, Tastenkürzel, Client-Einstellungen (config/ticksleuth-client.toml)
        container.registerConfig(net.neoforged.fml.config.ModConfig.Type.CLIENT, de.ticksleuth.client.gui.TickSleuthClientConfig.SPEC);
        modBus.addListener(de.ticksleuth.client.gui.TickSleuthKeys::register);
        modBus.addListener(de.ticksleuth.client.gui.HudOverlay::register);
        NeoForge.EVENT_BUS.addListener(de.ticksleuth.client.gui.TickSleuthKeys::onClientTick);
        NeoForge.EVENT_BUS.addListener(de.ticksleuth.client.gui.HighlightMarker::onClientTick);
        NeoForge.EVENT_BUS.addListener(de.ticksleuth.client.gui.OpenGuiCommand::register);
        NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent.LoggingOut e) ->
                de.ticksleuth.client.gui.GuiClient.clear());
        // Nur für Entwickler-Tests: Der UI-Testtreiber liegt in src/devtest und ist nicht in der Release-JAR.
        if (System.getProperty("ticksleuth.uiTest") != null) {
            try {
                Class.forName("de.ticksleuth.client.gui.UiTestDriver").getMethod("register").invoke(null);
            } catch (ReflectiveOperationException | LinkageError e) {
                TickSleuth.LOGGER.warn("[TickSleuth] ticksleuth.uiTest is set, but no UI test driver is present: {}", e.toString());
            }
        }
    }

    private static void onClientSetup(FMLClientSetupEvent event) {
        TickSleuth.LOGGER.debug("[TickSleuth] Client part initialized.");
    }
}
