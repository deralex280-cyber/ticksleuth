package de.ticksleuth.environment;

import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Txt;

/**
 * Ein Ergebnis der automatischen Umgebungsprüfung. Die Prüfung läuft einmal beim Start; Texte werden erst bei der Anzeige in
 * die Sprache des Empfängers übersetzt.
 *
 * @param severity Schweregrad
 * @param id       sprachunabhängige Kennung (z. B. "memory.heap_low"; Schlüssel des Problems "env:&lt;id&gt;")
 * @param topic    Bereich, für die Zuordnung zu Lag-Arten (GC-Probleme, Client-FPS)
 * @param message  was auffällt
 * @param advice   konkrete Empfehlung
 */
public record EnvironmentWarning(Severity severity, String id, Topic topic, Txt message, Txt advice) {

    /** Kennungen, die die Bewertung gezielt ersetzt (Einstellungsänderung statt allgemeinem Hinweis). */
    public static final String ID_RENDER_DISTANCE = "distance.render";
    public static final String ID_VIEW_DISTANCE = "distance.view";
    public static final String ID_SIMULATION_DISTANCE = "distance.simulation";

    /** Schweregrad; die Reihenfolge entspricht der Sortierung (kritisch zuerst). */
    public enum Severity {
        CRITICAL("ticksleuth.severity.critical"),
        WARNING("ticksleuth.severity.warning"),
        INFO("ticksleuth.severity.info");

        private final String key;

        Severity(String key) {
            this.key = key;
        }

        /** @return Name in der aktuellen Sprache */
        public String label() {
            return L.tr(key);
        }
    }

    /** Bereich einer Warnung. */
    public enum Topic {
        /** RAM, Heap, GC-Wahl */
        MEMORY,
        /** sonstige JVM-Parameter */
        JVM,
        CPU,
        /** Performance-Mods */
        MODS,
        /** Server: Distanzen, Entities, Chunk-Loader */
        WORLD,
        /** Client: Grafikkarte, Grafikeinstellungen */
        RENDER
    }
}
