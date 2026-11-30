package de.ticksleuth.gui;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.i18n.L;
import net.neoforged.neoforge.common.ModConfigSpec;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Phase 9: Server-Einstellungen, die das TickSleuth-Fenster ändern darf (feste Liste – alles andere wird abgelehnt).
 * Werte werden geprüft und begrenzt, dann in ticksleuth-common.toml gespeichert; NeoForge lädt die Datei danach selbst neu.
 */
public final class GuiSettings {

    /**
     * Eine erlaubte Einstellung. {@code discord} = nur für Discord-Berechtigte. Name, Hilfe und Gruppe stehen in den Sprachdateien
     * unter "ticksleuth.gui.set.&lt;key&gt;" (+ ".help") und "ticksleuth.gui.setgroup.&lt;group&gt;".
     */
    public record Entry(String key, ModConfigSpec.ConfigValue<?> value, String type, double min, double max, double step,
                        boolean hasHelp, String group, boolean discord) {

        /** @return Name in der aktuellen Sprache */
        public String label() {
            return L.tr("ticksleuth.gui.set." + key);
        }

        /** @return Hilfetext in der aktuellen Sprache oder null */
        public String help() {
            return hasHelp ? L.tr("ticksleuth.gui.set." + key + ".help") : null;
        }

        /** @return Gruppenname in der aktuellen Sprache */
        public String groupLabel() {
            return L.tr("ticksleuth.gui.setgroup." + group);
        }
    }

    private static final Map<String, Entry> ENTRIES = new LinkedHashMap<>();

    static {
        add("detection.msptThreshold", TickSleuthConfig.MSPT_THRESHOLD, "double", 5, 1000, 5, true, "detection", false);
        add("detection.relativeFactor", TickSleuthConfig.RELATIVE_FACTOR, "double", 0, 100, 0.5, true, "detection", false);
        add("detection.tpsThreshold", TickSleuthConfig.TPS_THRESHOLD, "double", 1, 20, 0.5, false, "detection", false);
        add("detection.spikeThresholdMs", TickSleuthConfig.SPIKE_THRESHOLD_MS, "int", 50, 60_000, 50, true, "detection", false);
        add("detection.fpsDropPercent", TickSleuthConfig.FPS_DROP_PERCENT, "int", 10, 95, 5, true, "detection", false);
        add("detection.frameSpikeMs", TickSleuthConfig.FRAME_SPIKE_MS, "int", 30, 60_000, 10, false, "detection", false);
        add("profiling.autoProfiling", TickSleuthConfig.AUTO_PROFILING, "bool", 0, 0, 0, true, "profiling", false);
        add("profiling.autoProfileSeconds", TickSleuthConfig.AUTO_PROFILE_SECONDS, "int", 5, 600, 5, false, "profiling", false);
        add("profiling.retriggerCooldownSeconds", TickSleuthConfig.RETRIGGER_COOLDOWN_SECONDS, "int", 0, 86_400, 30, true, "profiling", false);
        add("profiling.normalSampleIntervalMinutes", TickSleuthConfig.NORMAL_SAMPLE_INTERVAL_MINUTES, "int", 0, 1440, 5, true, "profiling", false);
        add("notifications.chatEnabled", TickSleuthConfig.CHAT_NOTIFICATIONS, "bool", 0, 0, 0, false, "chat", false);
        add("notifications.cooldownSeconds", TickSleuthConfig.CHAT_COOLDOWN_SECONDS, "int", 10, 86_400, 30, false, "chat", false);
        add("rating.warnPercent", TickSleuthConfig.RATING_WARN_PERCENT, "double", 0.5, 100, 0.5, false, "rating", false);
        add("rating.criticalPercent", TickSleuthConfig.RATING_CRITICAL_PERCENT, "double", 1, 100, 1, false, "rating", false);
        add("reports.autoHtml", TickSleuthConfig.AUTO_HTML, "bool", 0, 0, 0, false, "reports", false);
        add("gui.serverStatsForAll", TickSleuthConfig.GUI_SERVER_STATS_FOR_ALL, "bool", 0, 0, 0, true, "window", false);
        add("discord.autoSend", TickSleuthConfig.DISCORD_AUTO_SEND, "bool", 0, 0, 0, true, "discord", true);
        add("discord.anonymize", TickSleuthConfig.DISCORD_ANONYMIZE, "bool", 0, 0, 0, true, "discord", true);
        add("discord.removeCoordinates", TickSleuthConfig.DISCORD_REMOVE_COORDINATES, "bool", 0, 0, 0, false, "discord", true);
        add("discord.autoCooldownMinutes", TickSleuthConfig.DISCORD_AUTO_COOLDOWN_MINUTES, "int", 1, 1440, 5, false, "discord", true);
    }

    private GuiSettings() {
    }

    private static void add(String key, ModConfigSpec.ConfigValue<?> value, String type, double min, double max, double step,
                            boolean hasHelp, String group, boolean discord) {
        ENTRIES.put(key, new Entry(key, value, type, min, max, step, hasHelp, group, discord));
    }

    public static Map<String, Entry> entries() {
        return ENTRIES;
    }

    /** Aktueller Wert als Text. */
    public static String current(Entry e) {
        Object v = TickSleuthConfig.get(e.value());
        if (v instanceof Double d) {
            return d == Math.rint(d) ? String.valueOf(d.longValue()) : String.format(Locale.ROOT, "%.1f", d);
        }
        return String.valueOf(v);
    }

    /**
     * Setzt einen Wert (Server-Thread, Berechtigung bereits geprüft).
     *
     * @return Fehlertext oder null
     */
    @SuppressWarnings("unchecked")
    public static String apply(Entry e, String raw) {
        try {
            Object parsed = switch (e.type()) {
                case "bool" -> {
                    if (!raw.equals("true") && !raw.equals("false")) {
                        throw new IllegalArgumentException();
                    }
                    yield Boolean.parseBoolean(raw);
                }
                case "int" -> (int) Math.max(e.min(), Math.min(e.max(), Math.round(Double.parseDouble(raw))));
                case "double" -> Math.max(e.min(), Math.min(e.max(), Double.parseDouble(raw)));
                default -> throw new IllegalArgumentException();
            };
            ((ModConfigSpec.ConfigValue<Object>) e.value()).set(parsed);
            TickSleuthConfig.SPEC.save();
            e.value().clearCache(); // nächstes get() liest den gespeicherten Wert
            return null;
        } catch (RuntimeException ex) {
            TickSleuth.LOGGER.debug("[TickSleuth] Setting {} not set: {}", e.key(), ex.toString());
            return L.tr("ticksleuth.gui.setting.invalid", e.label());
        }
    }

    /** Gruppen in Anzeige-Reihenfolge. */
    public static List<String> groups() {
        return ENTRIES.values().stream().map(Entry::group).distinct().toList();
    }
}
