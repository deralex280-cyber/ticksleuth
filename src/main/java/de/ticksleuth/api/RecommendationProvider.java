package de.ticksleuth.api;

import java.util.List;

/**
 * Erweiterungspunkt für zusätzliche Empfehlungen (z. B. ein späteres Addon "TickSleuth Advisor" mit
 * konkreten Config-Tipps für bestimmte Mods).
 * <p>
 * Registrierung einmalig, z. B. im Konstruktor der eigenen Mod:
 * {@code TickSleuthApi.registerRecommendationProvider(new MyProvider());}
 * <p>
 * Wird im TickSleuth-Worker-Thread aufgerufen (nicht auf dem Server- oder Render-Thread) – nur die
 * übergebenen, unveränderlichen Daten lesen, keine Welt-Zugriffe. Ausnahmen werden abgefangen und
 * geloggt; ein fehlerhafter Lieferant beeinträchtigt die Analyse nicht. Keine Netzwerkzugriffe.
 */
public interface RecommendationProvider {

    /** @return Anzeigename des Lieferanten (erscheint als Quelle der Empfehlung) */
    String name();

    /**
     * @param context Ergebnisse der Analyse
     * @return zusätzliche Empfehlungen (leer, wenn nichts passt)
     */
    List<Recommendation> recommend(AnalysisContext context);
}
