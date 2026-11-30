package de.ticksleuth.api;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Öffentliche Schnittstelle von TickSleuth für andere Mods/Addons. Stabil gehalten; Interna (alles
 * außerhalb von {@code de.ticksleuth.api}) können sich ändern.
 */
public final class TickSleuthApi {

    private static final CopyOnWriteArrayList<RecommendationProvider> PROVIDERS = new CopyOnWriteArrayList<>();

    private TickSleuthApi() {
    }

    /** Registriert einen Empfehlungs-Lieferanten (thread-sicher, jederzeit möglich). */
    public static void registerRecommendationProvider(RecommendationProvider provider) {
        if (provider != null) {
            PROVIDERS.addIfAbsent(provider);
        }
    }

    /** @return alle registrierten Lieferanten (unveränderliche Kopie) */
    public static List<RecommendationProvider> recommendationProviders() {
        return List.copyOf(PROVIDERS);
    }
}
