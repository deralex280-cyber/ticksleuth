package de.ticksleuth.sampler;

import de.ticksleuth.attribution.ModKey;

import java.util.List;
import java.util.Map;

/**
 * Ergebnis einer Sampler-Sitzung. Alle Zeiten in Millisekunden (Anzahl Samples × Intervall),
 * bezogen auf die gesamte Sitzung – die Umrechnung auf "pro Tick" macht die Auswertung.
 *
 * @param backend          Beschreibung des Backends ("JFR …" oder "ThreadMXBean (Fallback …)"), Text erst bei der Anzeige übersetzt
 * @param intervalMs       Sampling-Intervall
 * @param durationSeconds  Dauer der Sitzung
 * @param groups           Thread-Gruppen (Server-Thread zuerst)
 * @param probeCalls       Aufrufe der Warte-Sonde (ThreadMXBean)
 * @param probeNanos       Summe der Dauer dieser Aufrufe (Obergrenze der Unterbrechung des Server-Threads)
 * @param samplerCpuMs     CPU-Zeit der Sampler-Threads (JFR-Threads + TickSleuth-Sampler) während der Sitzung
 */
public record SamplerResult(de.ticksleuth.i18n.Txt backend, int intervalMs, double durationSeconds, List<GroupResult> groups,
                            long probeCalls, long probeNanos, double samplerCpuMs) {

    /** @return die Gruppe des Server-Threads oder null */
    public GroupResult server() {
        return group(ThreadGroups.SERVER);
    }

    public GroupResult group(String name) {
        for (GroupResult g : groups) {
            if (g.name().equals(name)) {
                return g;
            }
        }
        return null;
    }

    /**
     * Eine Thread-Gruppe.
     *
     * @param name          Gruppenname
     * @param threads       Anzahl verschiedener Threads
     * @param samples       ausgewertete Samples (Arbeit + Warten, ohne Leerlauf)
     * @param busyMs        Arbeit
     * @param waitMs        blockierendes Warten (nicht Leerlauf)
     * @param idleMs        normales Warten (zwischen Ticks / FPS-Limit) – keine Last
     * @param inTickMs      (nur Server) Arbeit + Warten innerhalb von tickServer
     * @param betweenTicksMs (nur Server) Arbeit + Warten außerhalb von tickServer
     * @param mods          Kosten pro Mod
     * @param buckets       Verursacher-Töpfe: "Mod: …", "Vanilla: …", "Warten: …", "nicht zugeordnet"
     * @param unattributedInTickMs (nur Server) nicht zuordenbarer Anteil innerhalb von Ticks
     * @param waits         Wartegründe
     * @param tree          gekürzter Aufrufbaum (Top-down)
     * @param resolutionMs  Gewicht eines einzelnen Arbeits-Samples nach Hochrechnung (ms über das Fenster):
     *                      Werte in dieser Größenordnung sind Zufall
     * @param levelTickHandlers (nur Server) Arbeit unter LevelTickEvent-Handlern nach Verursacher-Topf
     *                      ("Mod: …", "Vanilla: …"), summiert über alle Dimensionen
     */
    public record GroupResult(String name, int threads, long samples, double busyMs, double waitMs, double idleMs,
                              double inTickMs, double betweenTicksMs, List<ModSample> mods, Map<String, Double> buckets,
                              double unattributedInTickMs, List<WaitCost> waits, TreeNode tree, double resolutionMs,
                              Map<String, Double> levelTickHandlers) {

        public ModSample mod(String modId) {
            for (ModSample m : mods) {
                if (m.mod().id().equals(modId)) {
                    return m;
                }
            }
            return null;
        }
    }

    /**
     * Kosten einer Mod laut Sampler.
     *
     * @param selfMs     eigene Zeit: oberster (nicht-JDK) Frame gehört der Mod
     * @param totalMs    Gesamtzeit: Mod kommt irgendwo im Stack vor (inkl. aufgerufener Methoden)
     * @param culpritMs  verursacht: Mod ist die oberste "echte" Mod im Stack – Vanilla-/Bibliotheks-Code,
     *                   den sie aufruft, zählt zu ihr (Summe über alle Mods ≈ 100 %)
     * @param viaMixinMs davon in Vanilla-/Fremd-Code, der durch ein Mixin dieser Mod läuft
     * @param wrappedMs  Code, den eine durchreichende Mixin-Hülle der Mod (wrapOperation/redirect …)
     *                   umschließt – zählt NICHT als verursacht, die Mod hängt sich nur dazwischen
     * @param topMethods teuerste Methoden der Mod: der Verursacher-Frame je Sample, nur eigene Zeit (seit 1.0.1; vorher der
     *                   innerste Frame der Mod inklusive aufgerufener Mods – Hüllen und Event-Verteiler wirkten dadurch teuer)
     */
    public record ModSample(ModKey mod, double selfMs, double totalMs, double culpritMs, double viaMixinMs,
                            double wrappedMs, List<MethodCost> topMethods) {
    }

    /** @param mixinFrom bei Mixin-Code die liefernde Mod (Anzeige "in Vanilla-Code, durch Mixin von …"), sonst null */
    public record MethodCost(String method, double ms, String mixinFrom) {
    }

    /**
     * Ein Grund, warum ein Thread blockiert gewartet hat.
     *
     * @param label     lesbarer Grund ("Chunk laden/generieren")
     * @param waiter    der Frame, der wartet (Klasse#Methode)
     * @param initiator Mod, die das Warten ausgelöst hat (oberste echte Mod im Stack, sonst Vanilla)
     * @param ms        Wartezeit gesamt
     * @param inTickMs  davon innerhalb von Ticks
     */
    public record WaitCost(String label, String waiter, ModKey initiator, double ms, double inTickMs) {
    }

    /** Knoten des Aufrufbaums. */
    public record TreeNode(String frame, String mod, String mixinFrom, double totalMs, double selfMs, List<TreeNode> children) {
    }
}
