package de.ticksleuth.environment;

import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Txt;

/**
 * Wo man Vanilla-Einstellungen ändert – je nach Lage verschieden (Einzelspieler: Menü des Clients,
 * Dedicated Server: server.properties, Spieler auf einem Server: eigenes Menü). Menünamen wie in Minecraft 1.21.1 in der
 * jeweiligen Sprache (geprüft gegen en_us.json: "Options...", "Video Settings...", "Render Distance", "Simulation Distance",
 * "Entity Distance", "Graphics", "Max Framerate", "Particles", "VSync"; de_de.json: "Optionen …", "Grafikeinstellungen …",
 * "Sichtweite", "Simulationsweite", "Objektweite", "Grafikmodus", "Max. Bildrate", "Partikel"). Sodium ersetzt das Grafikmenü,
 * benutzt aber dieselben Bezeichnungen auf eigenen Seiten (Seitennamen nur englisch).
 * <p>
 * Alle Angaben sind {@link Txt} (erst bei der Anzeige übersetzt): Umgebungshinweise entstehen einmal beim Start und werden
 * später Spielern mit verschiedenen Sprachen gezeigt.
 */
public final class VanillaSettings {

    private VanillaSettings() {
    }

    /** true auf einem Dedicated Server (Einstellungen in server.properties). */
    public static boolean dedicated(StaticEnvironment env) {
        return env != null && !"Client".equals(env.physicalSide());
    }

    private static boolean sodium(StaticEnvironment env) {
        return env != null && env.mod("sodium") != null;
    }

    private static Txt menu(StaticEnvironment env, String optionKey, String sodiumPage) {
        return sodium(env) ? Txt.of("ticksleuth.mc.menu_with_sodium", Txt.of(optionKey), sodiumPage) : Txt.of("ticksleuth.mc.menu", Txt.of(optionKey));
    }

    /** Sichtweite des Spielers (Client-Menü). */
    public static Txt renderDistance(StaticEnvironment env) {
        return menu(env, "ticksleuth.mc.render_distance", "General");
    }

    /** Objektweite (Entity-Sichtweite, Client-Menü). */
    public static Txt entityDistance(StaticEnvironment env) {
        return menu(env, "ticksleuth.mc.entity_distance", "Quality");
    }

    /** FPS-Limit (Client-Menü). */
    public static Txt framerateLimit(StaticEnvironment env) {
        return menu(env, "ticksleuth.mc.framerate", "General");
    }

    /** Partikel (Client-Menü; Werte: Alle / Verringert / Minimal). */
    public static Txt particles(StaticEnvironment env) {
        return menu(env, "ticksleuth.mc.particles", "Quality");
    }

    /** VSync (Client-Menü). */
    public static Txt vsync(StaticEnvironment env) {
        return menu(env, "ticksleuth.mc.vsync", "General");
    }

    /** Shaderpakete (Iris/Oculus, Knopf im Grafikmenü; Iris: "Shader Packs..." bzw. "Shaderpakete …"). */
    public static Txt shaderPacks() {
        return Txt.of("ticksleuth.mc.shader_packs");
    }

    /** Grafikmodus (Client-Menü). */
    public static Txt graphicsMode(StaticEnvironment env) {
        return menu(env, "ticksleuth.mc.graphics", "Quality");
    }

    /** Simulationsweite: Einzelspieler im Menü, Dedicated Server in server.properties. */
    public static Txt simulationDistance(StaticEnvironment env) {
        return dedicated(env) ? Txt.of("ticksleuth.mc.sim_dedicated")
                : Txt.of("ticksleuth.mc.sim_singleplayer", menu(env, "ticksleuth.mc.simulation_distance", "General"));
    }

    /** Sichtweite, in der der Server Chunks lädt (und neue generiert). */
    public static Txt serverViewDistance(StaticEnvironment env) {
        return dedicated(env) ? Txt.of("ticksleuth.mc.view_dedicated") : Txt.of("ticksleuth.mc.view_singleplayer", renderDistance(env));
    }

    /** Zugewiesener RAM (-Xmx). */
    public static Txt heap(StaticEnvironment env) {
        return Txt.of(dedicated(env) ? "ticksleuth.mc.heap_dedicated" : "ticksleuth.mc.heap_client");
    }

    /** Wo man JVM-Parameter einstellt (wie {@link #heap}, ohne den Zusatz "-Xmx"). */
    public static Txt jvmArguments(StaticEnvironment env) {
        return Txt.of(dedicated(env) ? "ticksleuth.mc.jvm_dedicated" : "ticksleuth.mc.jvm_client");
    }

    /** Name eines Partikel-Werts ("all", "decreased", "minimal") wie im Spielmenü. */
    public static String particleValue(String value) {
        return switch (value == null ? "" : value) {
            case "decreased" -> L.tr("ticksleuth.mc.particles.decreased");
            case "minimal" -> L.tr("ticksleuth.mc.particles.minimal");
            default -> L.tr("ticksleuth.mc.particles.all");
        };
    }

    /** Name eines Grafikmodus ("fast", "fancy", "fabulous") wie im Spielmenü. */
    public static String graphicsValue(String value) {
        return switch (value == null ? "" : value) {
            case "fast" -> L.tr("ticksleuth.mc.graphics.fast");
            case "fabulous" -> L.tr("ticksleuth.mc.graphics.fabulous");
            default -> L.tr("ticksleuth.mc.graphics.fancy");
        };
    }
}
