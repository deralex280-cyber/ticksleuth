package de.ticksleuth.api;

import java.util.List;

/**
 * Eine Empfehlung eines {@link RecommendationProvider}.
 *
 * @param modId   betroffene Mod (oder null für allgemeine Hinweise)
 * @param title   kurzer Titel
 * @param what    was ist los (Klartext, Deutsch)
 * @param actions was tun, mildeste Lösung zuerst
 * @param share   geschätzter Anteil an der Last (0..1) zur Sortierung, 0 wenn unbekannt
 */
public record Recommendation(String modId, String title, String what, List<String> actions, double share) {
}
