package de.ticksleuth.analysis;

import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Txt;
import de.ticksleuth.instrument.ProfileData;
import de.ticksleuth.sampler.SamplerResult;

import java.util.List;
import java.util.Map;

/**
 * Ausgewertetes Analysefenster (Instrumentierung + Stack-Sampler).
 *
 * @param kind                     Lag-Analyse, manuell, Normal-Stichprobe oder Client
 * @param durationSeconds          Länge des Fensters
 * @param ticks                    Server-Ticks (Client: Bilder) im Fenster
 * @param avgTickMs                Ø Tick-Dauer (Client: Ø Bildzeit)
 * @param measuredMsPerTick        [I] Summe aller instrumentierten Messungen pro Tick
 * @param mods                     Mods, sortiert nach [S] eigener Zeit (ohne Sampler: nach [I])
 * @param types                    [I] Typen, teuerste zuerst (höchstens 200)
 * @param dimensionMsPerTick       [I] Dimension → ms/Tick
 * @param normalAgeSeconds         Alter der Normal-Stichprobe, mit der verglichen wurde (-1 = keine)
 * @param mainCause                wahrscheinlichste Ursache oder null
 * @param mainCauseReason          Begründung (Text erst bei der Anzeige übersetzt)
 * @param mainCauseDetail          was genau (Typ, Methode oder Vanilla-Teilsystem) oder null
 * @param sampler                  Rohdaten des Samplers oder null
 * @param instrUnattributedShare   nicht zugeordnet nur mit Instrumentierung (0..1)
 * @param samplerUnattributedShare nicht zugeordnet mit Sampler (0..1, NaN = kein Sampler)
 * @param overhead                 Messaufwand
 * @param unit                     {@link #UNIT_TICK} oder {@link #UNIT_FRAME} (Anzeige: {@link #unitLabel()})
 * @param loadMsPerTick            Server-Thread-Zeit pro Tick: Tick-Zeit + (laut Sampler) Arbeit und
 *                                 Warten zwischen den Ticks; Bezugsgröße aller Anteile
 * @param world                    räumliche Auswertung (Phase 6: Dimensionen, Hotspots, Chunks,
 *                                 Weltgenerierung) oder null (Client-Analyse, Fehler)
 * @param render                   Phase 9: Aufschlüsselung der Bildzeit (nur Client-Analysen) oder null
 */
public record ProfileResult(ProfileData.Kind kind, double durationSeconds, int ticks, double avgTickMs,
                            double measuredMsPerTick, List<ModCost> mods, List<TypeCost> types,
                            Map<String, Double> dimensionMsPerTick, long normalAgeSeconds,
                            ModCost mainCause, Txt mainCauseReason, Txt mainCauseDetail,
                            SamplerResult sampler, double instrUnattributedShare, double samplerUnattributedShare,
                            Overhead overhead, String unit, double loadMsPerTick, WorldAnalysis world,
                            RenderAnalysis render) {

    /**
     * Messaufwand.
     *
     * @param instrMsPerTick       geschätzte Kosten der Instrumentierung (Messpunkte × kalibrierte Kosten)
     * @param samplerPauseMsPerTick geschätzte Unterbrechung des Server-Threads durch den Sampler
     * @param samplerCpuPercent    CPU der Sampler-Threads in % eines Kerns (läuft auf anderen Kernen)
     * @param estimatedPercent     (Instrumentierung + Unterbrechung) / MSPT in %
     * @param measuredPercent      gemessen: MSPT-Differenz in Normal-Stichproben (NaN = noch keine)
     * @param measuredSamples      Anzahl der Normal-Stichproben hinter measuredPercent (unter 3 = unsicher)
     */
    public record Overhead(double instrMsPerTick, double samplerPauseMsPerTick, double samplerCpuPercent,
                           double estimatedPercent, double measuredPercent, int measuredSamples, double measuredCiPercent,
                           boolean measuredReliable) {
    }

    public static final String UNIT_TICK = "tick";
    public static final String UNIT_FRAME = "frame";

    /**
     * 1.0.1: Kopie ohne Hauptursache – für Analysen in der Ladephase nach dem Weltbeitritt, deren Werte keiner Mod angelastet
     * werden dürfen.
     *
     * @param reason warum es keine Hauptursache gibt
     */
    public ProfileResult withoutMainCause(Txt reason) {
        return new ProfileResult(kind, durationSeconds, ticks, avgTickMs, measuredMsPerTick, mods, types, dimensionMsPerTick,
                normalAgeSeconds, null, reason, null, sampler, instrUnattributedShare, samplerUnattributedShare, overhead, unit,
                loadMsPerTick, world, render);
    }

    /** @return true bei Client-Analysen (Werte pro Bild statt pro Tick) */
    public boolean perFrame() {
        return UNIT_FRAME.equals(unit);
    }

    /** @return "Tick" bzw. "Bild" in der aktuellen Sprache (für "ms/Tick") */
    public String unitLabel() {
        return L.tr(perFrame() ? "ticksleuth.unit.frame" : "ticksleuth.unit.tick");
    }

    /** @return Anteil der Zeit, der keiner Mod/keinem Teilsystem zugeordnet werden konnte (0..1) */
    public double unattributedShare() {
        return Double.isNaN(samplerUnattributedShare) ? instrUnattributedShare : samplerUnattributedShare;
    }

    /** @return die Kosten einer Mod oder null */
    public ModCost mod(String modId) {
        for (ModCost m : mods) {
            if (m.mod().id().equals(modId)) {
                return m;
            }
        }
        return null;
    }

    /** @return der wichtigste Wartegrund des Server-Threads (oder null) */
    public SamplerResult.WaitCost topWait() {
        if (sampler == null || sampler.server() == null || sampler.server().waits().isEmpty()) {
            return null;
        }
        return sampler.server().waits().get(0);
    }

    /** @return Arbeit + Warten zwischen den Ticks pro Tick in ms (0 ohne Sampler) */
    public double betweenTicksMsPerTick() {
        return Math.max(0, loadMsPerTick - avgTickMs);
    }

    /** @return Wartezeit des Server-Threads pro Tick in ms (0 ohne Sampler) */
    public double serverWaitMsPerTick() {
        return sampler == null || sampler.server() == null || ticks == 0 ? 0 : sampler.server().waitMs() / ticks;
    }
}
