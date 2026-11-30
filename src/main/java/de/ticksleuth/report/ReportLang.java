package de.ticksleuth.report;

import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.i18n.Lang;

/**
 * Phase 10, Teil B: Sprache von Berichten (JSON/HTML) und Discord-Nachrichten.
 * <p>
 * Config reports.language: "en_us"/"de_de" fest, "auto" (Standard) = Englisch auf einem Dedicated Server, im Einzelspieler und
 * für Client-Analysen die Spielsprache des Clients (vom Client einmal pro Tick gemeldet, siehe client/ClientLang).
 */
public final class ReportLang {

    /** Spielsprache des Clients in dieser JVM oder null (Dedicated Server). */
    private static volatile Lang clientLang;

    private ReportLang() {
    }

    /** Vom Client (Render-Thread) einmal pro Tick gesetzt. */
    public static void setClientLang(Lang lang) {
        clientLang = lang;
    }

    /** @return Sprache für einen neuen Bericht bzw. eine Discord-Nachricht */
    public static Lang resolve() {
        String cfg;
        try {
            cfg = TickSleuthConfig.get(TickSleuthConfig.REPORT_LANGUAGE);
        } catch (RuntimeException e) {
            cfg = "auto"; // Config noch nicht geladen
        }
        if (cfg != null && !"auto".equalsIgnoreCase(cfg)) {
            return Lang.fromCode(cfg);
        }
        Lang c = clientLang;
        return c != null ? c : Lang.EN;
    }
}
