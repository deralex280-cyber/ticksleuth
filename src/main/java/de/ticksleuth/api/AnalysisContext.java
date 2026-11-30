package de.ticksleuth.api;

import java.util.List;
import java.util.Map;

/**
 * Lesesicht auf eine Analyse für {@link RecommendationProvider}. Bewusst nur einfache Werte (Strings,
 * Zahlen), damit Addons nicht von TickSleuth-Interna abhängen.
 *
 * @param side            "Server" oder "Client"
 * @param lagTypes        beteiligte Lag-Arten (Name → Anteil 0..1)
 * @param modMsPerTick    Mod-ID → verursachte ms/Tick (bzw. ms/Bild)
 * @param modShare        Mod-ID → Anteil an der Last (0..1)
 * @param typeMsPerTick   Registry-ID (Entity/Block Entity/Block) → ms/Tick
 * @param typeInstances   Registry-ID → Ø Instanzen pro Tick
 * @param installedMods   alle installierten Mod-IDs
 * @param avgMspt         Ø MSPT im Fenster (Server) bzw. Ø Bildzeit (Client)
 */
public record AnalysisContext(String side, Map<String, Double> lagTypes, Map<String, Double> modMsPerTick,
                              Map<String, Double> modShare, Map<String, Double> typeMsPerTick,
                              Map<String, Double> typeInstances, List<String> installedMods, double avgMspt) {
}
