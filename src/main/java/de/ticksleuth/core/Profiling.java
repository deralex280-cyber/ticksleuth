package de.ticksleuth.core;

/**
 * Globaler Schalter für die detaillierte Messung.
 * <p>
 * Instrumentierung (ab Phase 4) und Stack-Sampler (ab Phase 5) prüfen nur dieses eine
 * volatile Feld und kosten außerhalb eines Profiling-Fensters praktisch nichts.
 */
public final class Profiling {

    /** true, solange ein (automatisches oder manuelles) Profiling-Fenster läuft. */
    public static volatile boolean active;

    private Profiling() {
    }
}
