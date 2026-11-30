package de.ticksleuth.analysis;

import de.ticksleuth.i18n.L;

import java.util.List;

/**
 * Bewertung eines Analysefensters (Phase 7): verständliche Aussage für Spieler.
 *
 * @param lagTypes    beteiligte Lag-Arten, größter Anteil zuerst (mehrere gleichzeitig möglich)
 * @param ratings     Ampel pro Mod (Grundlage "verursacht"), schlechteste zuerst
 * @param problems    konkrete Probleme mit Ort und Empfehlung, wichtigste zuerst
 * @param health      Modpack-Gesundheitswert 0–100
 * @param healthNotes Begründung (größte Abzüge zuerst)
 * @param thresholds  verwendete Ampel-Schwellen in Klartext (inkl. Hardware-Anpassung)
 */
public record Assessment(List<LagShare> lagTypes, List<ModRating> ratings, List<Problem> problems, int health,
                         List<String> healthNotes, String thresholds) {

    /** @return das wichtigste Problem oder null */
    public Problem topProblem() {
        return problems.isEmpty() ? null : problems.get(0);
    }

    /** Ampel. */
    public enum Light implements de.ticksleuth.i18n.Localized {
        OK("ticksleuth.light.ok"), WARN("ticksleuth.light.warn"), CRITICAL("ticksleuth.light.critical");

        private final String key;

        Light(String key) {
            this.key = key;
        }

        /** @return Name in der aktuellen Sprache */
        public String displayName() {
            return L.tr(key);
        }

        @Override
        public String localized() {
            return displayName();
        }
    }

    /** Wie sicher eine Aussage ist. */
    public enum Confidence implements de.ticksleuth.i18n.Localized {
        CERTAIN("ticksleuth.confidence.certain"),
        LIKELY("ticksleuth.confidence.likely"),
        SUSPECTED("ticksleuth.confidence.suspected");

        private final String key;

        Confidence(String key) {
            this.key = key;
        }

        public String displayName() {
            return L.tr(key);
        }

        @Override
        public String localized() {
            return displayName();
        }

        public String explanation() {
            return L.tr(key + ".desc");
        }
    }

    /** Art der Kosten einer Mod. */
    public enum Kind implements de.ticksleuth.i18n.Localized {
        INEFFICIENT("ticksleuth.kind.inefficient"),
        TOO_MANY("ticksleuth.kind.too_many"),
        SPIKES("ticksleuth.kind.spikes"),
        EXPECTED("ticksleuth.kind.expected"),
        GENERAL("ticksleuth.kind.general");

        private final String key;

        Kind(String key) {
            this.key = key;
        }

        public String displayName() {
            return L.tr(key);
        }

        @Override
        public String localized() {
            return displayName();
        }

        public String explanation() {
            return L.tr(key + ".desc");
        }
    }

    /**
     * Eine beteiligte Lag-Art.
     *
     * @param type   Name von {@link de.ticksleuth.monitor.LagType}
     * @param share  Anteil (0..1) an der Server-Thread-Zeit bzw. Bildzeit
     * @param reason Begründung in Klartext
     */
    public record LagShare(String type, String displayName, double share, String reason) {
        /** Anzeige "Server-Tick-Last 70 %" bzw. bei Spitzen "Lag-Spike (längster Tick 1255 ms)". */
        public String label() {
            return type.equals("SPIKE") ? displayName + " (" + reason + ")" : displayName + " " + L.pct(share);
        }
    }

    /**
     * Bewertung einer Mod.
     *
     * @param msPerTick        verursachte Zeit (ms/Tick bzw. ms/Bild)
     * @param share            Anteil an der Server-Thread-Zeit
     * @param normalMsPerTick  in der Normal-Stichprobe (−1 = keine)
     * @param instances        Ø Instanzen pro Tick (Entities/Block Entities der Mod, 0 = keine)
     * @param microsPerInstance Kosten pro Instanz und Tick (µs, 0 = unbekannt)
     * @param maxSingleMs      teuerster einzelner Tick einer Instanz (ms)
     * @param spikeShare       Anteil dieser Spitze am längsten Tick des Fensters (0..1)
     * @param summary          ein Satz in Klartext
     */
    public record ModRating(String modId, String modName, Light light, Kind kind, Confidence confidence, double msPerTick,
                            double share, double normalMsPerTick, double instances, double microsPerInstance,
                            double maxSingleMs, double spikeShare, String summary) {
    }

    /**
     * Ein konkretes Problem.
     *
     * @param key            Schlüssel zur Wiedererkennung (gleiche Ursache nicht erneut melden)
     * @param title          Kurztitel ("Villager-Ansammlung", "Gears n' Kinetics: Mixin bei jedem Blockzugriff")
     * @param what           WAS ist los (verständlich)
     * @param who            WER löst es aus (Mod, Mixin) oder null
     * @param dimension      WO: Dimension oder null
     * @param x              WO: Block-Koordinaten (nur wenn dimension != null)
     * @param share          Anteil an der Last (0..1)
     * @param actions        WAS TUN, mildeste Lösung zuerst
     * @param removalWarning Warnung, falls "Mod entfernen" empfohlen wird und die Mod Inhalte registriert, sonst null
     * @param source         "TickSleuth" oder Name eines Empfehlungs-Lieferanten
     */
    public record Problem(String key, String title, Light light, Confidence confidence, String what, String who,
                          String dimension, int x, int y, int z, double share, List<String> actions,
                          String removalWarning, String source) {
    }
}
