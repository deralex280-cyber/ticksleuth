package de.ticksleuth.mob;

import java.util.List;
import java.util.Map;

/**
 * Ergebnis einer Mob-Diagnose (Phase 7c), auch als JSON in config/ticksleuth/mobs/.
 *
 * @param msPerTick   alle untersuchten Mobs zusammen, ms pro Server-Tick
 * @param parts       KI-Teile über alle Mobs, teuerste zuerst
 * @param mods        beteiligte Mods laut Sampler (Fokus auf die Mob-Klassen)
 * @param vanillaShare Anteil, der keiner Mod zuzuordnen ist (0..1, NaN = keine Sampler-Daten)
 */
public record MobReport(String time, String description, String dimension, int x, int y, int z, int seconds, int mobCount,
                        Map<String, Integer> types, double msPerTick, double avgMicrosPerMob, List<Part> parts,
                        List<ModShare> mods, double vanillaShare, String samplerNote, Poi poi, List<Finding> findings,
                        List<MobEntry> mobs) {

    /**
     * Ein KI-Teil.
     *
     * @param name   technischer Name (Klasse bzw. "AcquirePoi (home)")
     * @param label  verständliche Bezeichnung
     * @param share  Anteil an der gemessenen Mob-Zeit (0..1)
     * @param starts Starts bzw. erfolgreiche Prüfungen (bei Behaviors/Goals)
     */
    public record Part(String name, String label, String mod, double msPerTick, double share, long calls, long starts) {
    }

    /** Eine Mod, die im Code dieser Mobs läuft. */
    public record ModShare(String mod, double causedShare, double involvedShare, String topMethods, String configAdvice) {
    }

    /** Wichtige Orte im Umkreis von 48 Blöcken (nur bei Villagern). */
    public record Poi(int beds, int freeBeds, int jobSites, int freeJobSites, int bells, List<String> freeBedPositions,
                      List<String> freeJobPositions) {
    }

    /**
     * Ein Befund mit umsetzbarer Empfehlung.
     *
     * @param entityId Mob zum Hervorheben (−1 = Gruppe)
     */
    public record Finding(String severity, String title, String text, List<String> actions, int entityId, int x, int y, int z) {
    }

    /** Ein einzelner Mob. */
    public record MobEntry(int entityId, String uuid, String name, String type, int x, int y, int z, double microsPerTick,
                           double handlerMicros, List<Part> topParts, int pathCalls, int pathFails, String lastPathFail,
                           Map<String, String> state, List<String> findings) {
    }
}
