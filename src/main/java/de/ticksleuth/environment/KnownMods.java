package de.ticksleuth.environment;

import de.ticksleuth.i18n.Txt;

import java.util.List;

/**
 * Bekannte Performance-Mods für NeoForge 1.21.1, gruppiert nach Zweck.
 * <p>
 * Mods einer "exklusiven" Gruppe ersetzen dieselben Teile des Spiels – zwei davon gleichzeitig
 * sind mindestens überflüssig, oft inkompatibel. Die Liste ist bewusst klein und enthält nur
 * Mod-IDs, die eindeutig sind.
 */
public final class KnownMods {

    /** Auf welcher Seite die Gruppe wirkt. */
    public enum Side { CLIENT, SERVER, BOTH }

    /**
     * Eine Gruppe von Mods mit gleichem Zweck.
     *
     * @param key               Kennung; Zweck und Empfehlung stehen unter "ticksleuth.known.&lt;key&gt;" (+ ".rec")
     * @param side              wo die Mods wirken
     * @param exclusive         true = nur eine Mod der Gruppe verwenden
     * @param modIds            bekannte Mod-IDs
     * @param recommend         true = Empfehlung, falls keine Mod der Gruppe installiert ist
     * @param recommendFromMods Empfehlung erst ab dieser Anzahl installierter Mods
     */
    public record Group(String key, Side side, boolean exclusive, List<String> modIds, boolean recommend, int recommendFromMods) {

        /** @return Zweck (Text erst bei der Anzeige übersetzt) */
        public Txt purpose() {
            return Txt.of("ticksleuth.known." + key);
        }

        /** @return Empfehlung, falls keine Mod der Gruppe installiert ist, oder null */
        public Txt recommendation() {
            return recommend ? Txt.of("ticksleuth.known." + key + ".rec") : null;
        }
    }

    public static final List<Group> GROUPS = List.of(
            new Group("rendering", Side.CLIENT, true, List.of("sodium", "embeddium", "rubidium"), true, 0),
            new Group("logic", Side.BOTH, true, List.of("lithium", "radium", "canary"), true, 0),
            new Group("memory", Side.BOTH, false, List.of("ferritecore"), true, 50),
            new Group("startup", Side.BOTH, false, List.of("modernfix"), true, 100),
            new Group("worldgen", Side.BOTH, false, List.of("c2me", "noisium"), false, 0),
            new Group("entity_culling", Side.CLIENT, false, List.of("entityculling"), false, 0),
            new Group("render_pipeline", Side.CLIENT, false, List.of("immediatelyfast"), false, 0));

    private KnownMods() {
    }
}
