package de.ticksleuth.client;

import com.mojang.blaze3d.platform.GlUtil;
import com.mojang.blaze3d.platform.Monitor;
import com.mojang.blaze3d.platform.VideoMode;
import com.mojang.blaze3d.platform.Window;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.environment.ClientSnapshot;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.neoforged.neoforge.client.event.ClientTickEvent;

import java.util.Locale;

/**
 * Erfasst GPU, Fenster und Grafikeinstellungen auf dem Render-Thread und veröffentlicht sie
 * als {@link ClientSnapshot}, damit der (integrierte) Server sie unter /ticksleuth system anzeigen kann.
 * <p>
 * GL-Strings dürfen nur mit aktivem GL-Kontext gelesen werden – deshalb im ClientTickEvent
 * (Render-Thread) und nicht im Hintergrund-Thread. Die Einstellungen werden alle
 * {@value #REFRESH_TICKS} Ticks neu gelesen; dazwischen kostet der Listener nur einen Zähler.
 */
public final class ClientEnvironmentDetector {

    /** Aktualisierungsintervall in Client-Ticks (100 = 5 Sekunden). */
    private static final int REFRESH_TICKS = 100;

    private static int tickCounter = REFRESH_TICKS; // sofort beim ersten Tick erfassen
    private static String gpuRenderer;
    private static String gpuVendor;
    private static String glVersion;

    private ClientEnvironmentDetector() {
    }

    /** Listener für {@link ClientTickEvent.Post} auf dem NeoForge-Spiel-Bus. */
    public static void onClientTick(ClientTickEvent.Post event) {
        if (++tickCounter < REFRESH_TICKS) {
            return;
        }
        tickCounter = 0;
        try {
            capture();
        } catch (Throwable t) {
            // Nie das Spiel stören; bei Fehlern einfach keine Client-Daten anzeigen.
            TickSleuth.LOGGER.debug("[TickSleuth] Could not read the client environment", t);
        }
    }

    private static void capture() {
        Minecraft mc = Minecraft.getInstance();
        if (gpuRenderer == null) {
            gpuRenderer = nonNull(GlUtil.getRenderer());
            gpuVendor = nonNull(GlUtil.getVendor());
            glVersion = nonNull(GlUtil.getOpenGLVersion());
            TickSleuth.LOGGER.info("[TickSleuth] GPU detected: {} ({}), OpenGL {}", gpuRenderer, gpuVendor, glVersion);
        }

        Window window = mc.getWindow();
        int monitorW = 0;
        int monitorH = 0;
        int refresh = 0;
        Monitor monitor = window.findBestMonitor();
        if (monitor != null) {
            VideoMode mode = monitor.getCurrentMode();
            monitorW = mode.getWidth();
            monitorH = mode.getHeight();
            refresh = mode.getRefreshRate();
        }

        Options o = mc.options;
        ClientSnapshot.publish(new ClientSnapshot(
                gpuRenderer, gpuVendor, glVersion,
                window.getWidth(), window.getHeight(),
                monitorW, monitorH, refresh,
                window.isFullscreen(),
                o.renderDistance().get(),
                o.simulationDistance().get(),
                o.framerateLimit().get(),
                o.enableVsync().get(),
                o.graphicsMode().get().name().toLowerCase(Locale.ROOT),
                o.particles().get().name().toLowerCase(Locale.ROOT),
                o.cloudStatus().get().name().toLowerCase(Locale.ROOT),
                o.entityDistanceScaling().get(),
                o.biomeBlendRadius().get(),
                o.mipmapLevels().get(),
                o.ambientOcclusion().get()));
    }

    private static String nonNull(String s) {
        return s == null ? "unbekannt" : s;
    }
}
