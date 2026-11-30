package de.ticksleuth.environment;

/**
 * Umgebungsdaten des Clients (GPU, Fenster, Grafikeinstellungen).
 * <p>
 * Diese Klasse liegt bewusst im gemeinsamen Paket und enthält nur einfache Werte, damit der
 * Server-Code sie lesen kann, ohne Client-Klassen zu laden. Befüllt wird sie ausschließlich
 * vom Client-Code ({@code de.ticksleuth.client.ClientEnvironmentDetector}).
 *
 * @param gpuRenderer        GL_RENDERER (Grafikkarte)
 * @param gpuVendor          GL_VENDOR (Hersteller)
 * @param glVersion          GL_VERSION (enthält meist die Treiberversion)
 * @param windowWidth        Framebuffer-Breite in Pixeln
 * @param windowHeight       Framebuffer-Höhe in Pixeln
 * @param monitorWidth       Auflösung des Monitors (0 = unbekannt)
 * @param monitorHeight      Auflösung des Monitors (0 = unbekannt)
 * @param monitorRefreshRate Bildwiederholrate des Monitors in Hz (0 = unbekannt)
 * @param fullscreen         Vollbildmodus aktiv
 * @param renderDistance     eingestellte Renderdistanz in Chunks
 * @param simulationDistance eingestellte Simulationsdistanz in Chunks
 * @param framerateLimit     FPS-Limit ({@link #UNLIMITED_FRAMERATE} = unbegrenzt)
 * @param vsync              VSync aktiv
 * @param graphicsMode       "fast", "fancy" oder "fabulous"
 * @param particles          "all", "decreased" oder "minimal"
 * @param clouds             "off", "fast" oder "fancy"
 * @param entityDistance     Entity-Sichtweite (Faktor, 1.0 = 100 %)
 * @param biomeBlend         Biom-Übergangsradius
 * @param mipmapLevels       Mipmap-Stufen
 * @param ambientOcclusion   weiche Beleuchtung aktiv
 */
public record ClientSnapshot(
        String gpuRenderer,
        String gpuVendor,
        String glVersion,
        int windowWidth,
        int windowHeight,
        int monitorWidth,
        int monitorHeight,
        int monitorRefreshRate,
        boolean fullscreen,
        int renderDistance,
        int simulationDistance,
        int framerateLimit,
        boolean vsync,
        String graphicsMode,
        String particles,
        String clouds,
        double entityDistance,
        int biomeBlend,
        int mipmapLevels,
        boolean ambientOcclusion) {

    /** Wert des FPS-Limits, den Minecraft als "unbegrenzt" anzeigt (Options.UNLIMITED_FRAMERATE_CUTOFF). */
    public static final int UNLIMITED_FRAMERATE = 260;

    /** Zuletzt vom Client gemeldete Daten; {@code null} auf dem Dedicated Server. */
    private static volatile ClientSnapshot current;

    /** Wird vom Client-Code regelmäßig aufgerufen. */
    public static void publish(ClientSnapshot snapshot) {
        current = snapshot;
    }

    /** @return die aktuellen Client-Daten oder {@code null}, wenn kein Client in dieser JVM läuft. */
    public static ClientSnapshot current() {
        return current;
    }
}
