package de.ticksleuth.monitor;

import de.ticksleuth.analysis.Assessment;
import de.ticksleuth.analysis.ProfileResult;
import de.ticksleuth.i18n.Bi;
import de.ticksleuth.i18n.Txt;

import java.time.Instant;

/**
 * Ein abgeschlossenes Lag-Ereignis (= Ergebnis eines Profiling-Fensters).
 * Nicht benutzte Werte sind 0 (z. B. FPS-Werte bei Server-Lags).
 *
 * @param id                 fortlaufende Nummer seit Spielstart
 * @param start              Beginn des Fensters
 * @param durationSeconds    Länge des Fensters in Sekunden
 * @param type               erkannte Lag-Art
 * @param side               "Server" oder "Client"
 * @param manual             true = per /ticksleuth start ausgelöst
 * @param trigger            Auslöser (Text erst bei der Anzeige übersetzt)
 * @param lagSeconds         Sekunden im Fenster, in denen ein Schwellwert überschritten war
 * @param avgMspt            Ø MSPT im Fenster
 * @param peakMspt           höchster Sekunden-Durchschnitt der MSPT
 * @param maxTickMs          längster einzelner Tick
 * @param minTps             niedrigste TPS (pro Sekunde)
 * @param baselineMspt       gelernte Normal-MSPT (0 = noch nicht gelernt)
 * @param avgFps             Ø FPS im Fenster (Client)
 * @param minFps             niedrigste FPS pro Sekunde (Client)
 * @param baselineFps        gelernte Normal-FPS (Client, 0 = nicht gelernt)
 * @param maxFrameMs         längstes einzelnes Bild (Client)
 * @param gcCount            Anzahl GC-Pausen im Fenster
 * @param gcPauseMs          Summe der GC-Pausen im Fenster
 * @param maxGcPauseMs       längste GC-Pause im Fenster
 * @param heapAfterGcPercent höchste Heap-Belegung nach einer GC (0 = keine GC)
 * @param reportFile         Dateiname des gespeicherten Berichts
 * @param profile            Mod-Zuordnung des Fensters (null bei Client-Lags oder ohne Daten)
 * @param assessments        Bewertung in beiden Sprachen (Phase 10, Teil B) oder null; {@link #assessment()} liefert die der Thread-Sprache
 * @param loadingSeconds     1.0.1: Fenster begann in der Ladephase nach dem Weltbeitritt – Sekunden seit deren Beginn; -1 = nein.
 *                           Solche Analysen werden angezeigt, aber nicht bewertet ({@link LoadingPhase})
 */
public record LagEvent(
        long id,
        Instant start,
        int durationSeconds,
        LagType type,
        String side,
        boolean manual,
        Txt trigger,
        int lagSeconds,
        double avgMspt,
        double peakMspt,
        int maxTickMs,
        double minTps,
        double baselineMspt,
        double avgFps,
        double minFps,
        double baselineFps,
        int maxFrameMs,
        int gcCount,
        long gcPauseMs,
        long maxGcPauseMs,
        int heapAfterGcPercent,
        String reportFile,
        ProfileResult profile,
        Bi<Assessment> assessments,
        int loadingSeconds) {

    /** @return true, wenn das Fenster in der Ladephase nach dem Weltbeitritt begann (nicht bewertet) */
    public boolean loadingPhase() {
        return loadingSeconds >= 0;
    }

    /** @return eine Kopie mit verfeinerter Lag-Art (und dazu passendem Berichtsnamen) */
    public LagEvent withType(LagType newType, String newReportFile) {
        return new LagEvent(id, start, durationSeconds, newType, side, manual, trigger, lagSeconds, avgMspt, peakMspt,
                maxTickMs, minTps, baselineMspt, avgFps, minFps, baselineFps, maxFrameMs, gcCount, gcPauseMs,
                maxGcPauseMs, heapAfterGcPercent, newReportFile, profile, assessments, loadingSeconds);
    }

    /** @return eine Kopie mit Mod-Zuordnung */
    public LagEvent withProfile(ProfileResult profile) {
        return new LagEvent(id, start, durationSeconds, type, side, manual, trigger, lagSeconds, avgMspt, peakMspt,
                maxTickMs, minTps, baselineMspt, avgFps, minFps, baselineFps, maxFrameMs, gcCount, gcPauseMs,
                maxGcPauseMs, heapAfterGcPercent, reportFile, profile, assessments, loadingSeconds);
    }

    /** @return die Bewertung in der Sprache des aktuellen Threads oder null */
    public Assessment assessment() {
        return assessments == null ? null : assessments.get();
    }

    /** @return eine Kopie mit Bewertung in beiden Sprachen (Phase 7 / Phase 10) */
    public LagEvent withAssessment(Bi<Assessment> a) {
        return new LagEvent(id, start, durationSeconds, type, side, manual, trigger, lagSeconds, avgMspt, peakMspt,
                maxTickMs, minTps, baselineMspt, avgFps, minFps, baselineFps, maxFrameMs, gcCount, gcPauseMs,
                maxGcPauseMs, heapAfterGcPercent, reportFile, profile, a, loadingSeconds);
    }
}
