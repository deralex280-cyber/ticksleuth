package de.ticksleuth.analysis;

import de.ticksleuth.attribution.ModKey;
import de.ticksleuth.sampler.SamplerResult;

import java.util.List;

/**
 * Kosten einer Mod in einem Analysefenster, aus zwei Quellen. Alle Zeiten in ms pro Tick
 * (bei Client-Analysen pro Bild).
 * <p>
 * <b>[I] Instrumentierung</b> (Phase 4): exakt gemessene Ticks von Entities, Block Entities und
 * Block-/Flüssigkeits-Ticks der Typen dieser Mod.
 * <br><b>[S] Stack-Sampler</b> (Phase 5): Hochrechnung aus Stack-Samples des Server-Threads;
 * NaN, wenn kein Sampler lief.
 *
 * @param mod               die Mod
 * @param msPerTick         [I] ms/Tick
 * @param share             [I] Anteil an der Tick-Zeit (0..1)
 * @param categoryMsPerTick [I] ms/Tick je Kategorie (Index = Category.ordinal)
 * @param typeCount         [I] Anzahl gemessener Typen
 * @param topType           [I] teuerster Typ oder null
 * @param samplerSelfMs     [S] eigene Zeit
 * @param samplerTotalMs    [S] Gesamtzeit inkl. aufgerufener Methoden
 * @param samplerCulpritMs  [S] verursacht (inkl. aufgerufenem Vanilla-/Bibliotheks-Code, ohne andere Mods)
 * @param samplerViaMixinMs [S] davon in fremdem Code, der durch ein Mixin dieser Mod läuft
 * @param samplerWrappedMs  [S] Code, den eine durchreichende Mixin-Hülle der Mod umschließt (nicht verursacht)
 * @param topMethods        [S] teuerste Methoden (ms/Tick)
 * @param bestMs            beste Schätzung der verursachten Zeit: max([I], [S] verursacht)
 * @param bestShare         bestMs als Anteil an der Tick-Zeit
 * @param normalBestMs      bestMs in der letzten Normal-Stichprobe (NaN = keine)
 */
public record ModCost(ModKey mod, double msPerTick, double share, double[] categoryMsPerTick, int typeCount,
                      TypeCost topType, double samplerSelfMs, double samplerTotalMs, double samplerCulpritMs,
                      double samplerViaMixinMs, double samplerWrappedMs, List<SamplerResult.MethodCost> topMethods,
                      double bestMs, double bestShare, double normalBestMs) {

    /** @return true, wenn Sampler-Werte vorliegen */
    public boolean hasSampler() {
        return !Double.isNaN(samplerSelfMs);
    }

    /** @return Zunahme der verursachten Zeit gegenüber der Normalphase (NaN, wenn unbekannt) */
    public double deltaMsPerTick() {
        return Double.isNaN(normalBestMs) ? Double.NaN : bestMs - normalBestMs;
    }
}
