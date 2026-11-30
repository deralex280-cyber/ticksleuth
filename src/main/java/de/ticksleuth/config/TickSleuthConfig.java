package de.ticksleuth.config;

import de.ticksleuth.i18n.L;
import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Zentrale Konfiguration von TickSleuth (config/ticksleuth-common.toml).
 * <p>
 * Alle Werte haben sinnvolle Standardwerte, damit die Mod ohne Einstellungen sofort funktioniert.
 * Phase 10, Teil B: Die Kommentare in der TOML-Datei sind englisch (Text aus en_us.json, Schlüssel
 * "ticksleuth.configuration.&lt;name&gt;.tooltip"); der Einstellungsbildschirm zeigt denselben Schlüssel als Tooltip in der
 * Spielsprache.
 */
public final class TickSleuthConfig {

    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    // ---------------------------------------------------------------- monitor
    static {
        BUILDER.comment(L.en("ticksleuth.configuration.monitor.tooltip")).translation("ticksleuth.configuration.monitor").push("monitor");
    }

    /**
     * Teil B2: Modus des Server-Monitors (ersetzt den früheren Hauptschalter general.enabled): auto (Standard), manual (nur
     * /ticksleuth start, mob, selftest) oder off (komplett ruhig). Änderbar mit /ticksleuth monitor und im Fenster.
     */
    public static final ModConfigSpec.ConfigValue<String> MONITOR_MODE = BUILDER
            .comment(L.en("ticksleuth.configuration.monitorMode.tooltip"))
            .translation("ticksleuth.configuration.monitorMode")
            .define("mode", "auto", o -> o instanceof String str && (str.equals("auto") || str.equals("manual") || str.equals("off")));

    static {
        BUILDER.pop();
    }

    // --------------------------------------------------------------- commands
    static {
        BUILDER.comment(L.en("ticksleuth.configuration.commands.tooltip")).translation("ticksleuth.configuration.commands").push("commands");
    }

    /** Benötigte Berechtigungsstufe für /ticksleuth (0 = alle, 2 = OP, 4 = Server-Konsole). */
    public static final ModConfigSpec.IntValue COMMAND_PERMISSION_LEVEL = BUILDER
            .comment(L.en("ticksleuth.configuration.permissionLevel.tooltip"))
            .translation("ticksleuth.configuration.permissionLevel")
            .defineInRange("permissionLevel", 2, 0, 4);

    static {
        BUILDER.pop();
    }

    // ---------------------------------------------------------- notifications
    static {
        BUILDER.comment(L.en("ticksleuth.configuration.notifications.tooltip"))
                .translation("ticksleuth.configuration.notifications").push("notifications");
    }

    /** Chat-Meldungen an OPs bei erkannten Lags. */
    public static final ModConfigSpec.BooleanValue CHAT_NOTIFICATIONS = BUILDER
            .comment(L.en("ticksleuth.configuration.chatEnabled.tooltip"))
            .translation("ticksleuth.configuration.chatEnabled")
            .define("chatEnabled", true);

    /** Mindestabstand zwischen zwei Chat-Meldungen. */
    public static final ModConfigSpec.IntValue CHAT_COOLDOWN_SECONDS = BUILDER
            .comment(L.en("ticksleuth.configuration.cooldownSeconds.tooltip"))
            .translation("ticksleuth.configuration.cooldownSeconds")
            .defineInRange("cooldownSeconds", 300, 10, 86_400);

    static {
        BUILDER.pop();
    }

    // -------------------------------------------------------------- detection
    static {
        BUILDER.comment(L.en("ticksleuth.configuration.detection.tooltip")).translation("ticksleuth.configuration.detection").push("detection");
    }

    /** Ab dieser durchschnittlichen Tick-Zeit (über einige Sekunden) gilt der Server als überlastet. */
    public static final ModConfigSpec.DoubleValue MSPT_THRESHOLD = BUILDER
            .comment(L.en("ticksleuth.configuration.msptThreshold.tooltip"))
            .translation("ticksleuth.configuration.msptThreshold")
            .defineInRange("msptThreshold", 45.0, 5.0, 1000.0);

    /** Relativer Auslöser gegenüber der gelernten Basislinie. */
    public static final ModConfigSpec.DoubleValue RELATIVE_FACTOR = BUILDER
            .comment(L.en("ticksleuth.configuration.relativeFactor.tooltip"))
            .translation("ticksleuth.configuration.relativeFactor")
            .defineInRange("relativeFactor", 3.0, 0.0, 100.0);

    public static final ModConfigSpec.DoubleValue RELATIVE_MIN_MSPT = BUILDER
            .comment(L.en("ticksleuth.configuration.relativeMinMspt.tooltip"))
            .translation("ticksleuth.configuration.relativeMinMspt")
            .defineInRange("relativeMinMspt", 25.0, 1.0, 1000.0);

    public static final ModConfigSpec.DoubleValue TPS_THRESHOLD = BUILDER
            .comment(L.en("ticksleuth.configuration.tpsThreshold.tooltip"))
            .translation("ticksleuth.configuration.tpsThreshold")
            .defineInRange("tpsThreshold", 18.5, 1.0, 20.0);

    public static final ModConfigSpec.IntValue SPIKE_THRESHOLD_MS = BUILDER
            .comment(L.en("ticksleuth.configuration.spikeThresholdMs.tooltip"))
            .translation("ticksleuth.configuration.spikeThresholdMs")
            .defineInRange("spikeThresholdMs", 250, 50, 60_000);

    public static final ModConfigSpec.IntValue GC_PAUSE_THRESHOLD_MS = BUILDER
            .comment(L.en("ticksleuth.configuration.gcPauseThresholdMs.tooltip"))
            .translation("ticksleuth.configuration.gcPauseThresholdMs")
            .defineInRange("gcPauseThresholdMs", 200, 10, 60_000);

    public static final ModConfigSpec.IntValue HEAP_PRESSURE_PERCENT = BUILDER
            .comment(L.en("ticksleuth.configuration.heapPressurePercent.tooltip"))
            .translation("ticksleuth.configuration.heapPressurePercent")
            .defineInRange("heapPressurePercent", 90, 50, 100);

    public static final ModConfigSpec.IntValue FPS_DROP_PERCENT = BUILDER
            .comment(L.en("ticksleuth.configuration.fpsDropPercent.tooltip"))
            .translation("ticksleuth.configuration.fpsDropPercent")
            .defineInRange("fpsDropPercent", 50, 10, 95);

    public static final ModConfigSpec.IntValue FRAME_SPIKE_MS = BUILDER
            .comment(L.en("ticksleuth.configuration.frameSpikeMs.tooltip"))
            .translation("ticksleuth.configuration.frameSpikeMs")
            .defineInRange("frameSpikeMs", 250, 30, 60_000);

    public static final ModConfigSpec.IntValue WARMUP_SECONDS = BUILDER
            .comment(L.en("ticksleuth.configuration.warmupSeconds.tooltip"))
            .translation("ticksleuth.configuration.warmupSeconds")
            .defineInRange("warmupSeconds", 60, 0, 3600);

    static {
        BUILDER.pop();
    }

    // -------------------------------------------------------------- profiling
    static {
        BUILDER.comment(L.en("ticksleuth.configuration.profiling.tooltip")).translation("ticksleuth.configuration.profiling").push("profiling");
    }

    public static final ModConfigSpec.BooleanValue AUTO_PROFILING = BUILDER
            .comment(L.en("ticksleuth.configuration.autoProfiling.tooltip"))
            .translation("ticksleuth.configuration.autoProfiling")
            .define("autoProfiling", true);

    public static final ModConfigSpec.IntValue AUTO_PROFILE_SECONDS = BUILDER
            .comment(L.en("ticksleuth.configuration.autoProfileSeconds.tooltip"))
            .translation("ticksleuth.configuration.autoProfileSeconds")
            .defineInRange("autoProfileSeconds", 30, 5, 600);

    public static final ModConfigSpec.IntValue RETRIGGER_COOLDOWN_SECONDS = BUILDER
            .comment(L.en("ticksleuth.configuration.retriggerCooldownSeconds.tooltip"))
            .translation("ticksleuth.configuration.retriggerCooldownSeconds")
            .defineInRange("retriggerCooldownSeconds", 120, 0, 86_400);

    public static final ModConfigSpec.IntValue NORMAL_SAMPLE_INTERVAL_MINUTES = BUILDER
            .comment(L.en("ticksleuth.configuration.normalSampleIntervalMinutes.tooltip"))
            .translation("ticksleuth.configuration.normalSampleIntervalMinutes")
            .defineInRange("normalSampleIntervalMinutes", 10, 0, 1440);

    public static final ModConfigSpec.IntValue NORMAL_SAMPLE_SECONDS = BUILDER
            .comment(L.en("ticksleuth.configuration.normalSampleSeconds.tooltip"))
            .translation("ticksleuth.configuration.normalSampleSeconds")
            .defineInRange("normalSampleSeconds", 10, 3, 120);

    static {
        BUILDER.pop();
    }

    // ---------------------------------------------------------------- sampler
    static {
        BUILDER.comment(L.en("ticksleuth.configuration.sampler.tooltip"))
                .translation("ticksleuth.configuration.sampler").push("sampler");
    }

    public static final ModConfigSpec.BooleanValue SAMPLER_ENABLED = BUILDER
            .comment(L.en("ticksleuth.configuration.samplerEnabled.tooltip"))
            .translation("ticksleuth.configuration.samplerEnabled")
            .define("enabled", true);

    public static final ModConfigSpec.ConfigValue<String> SAMPLER_BACKEND = BUILDER
            .comment(L.en("ticksleuth.configuration.samplerBackend.tooltip"))
            .translation("ticksleuth.configuration.samplerBackend")
            .define("backend", "auto", o -> o instanceof String s && (s.equals("auto") || s.equals("jfr") || s.equals("mxbean")));

    public static final ModConfigSpec.IntValue SAMPLER_INTERVAL_MS = BUILDER
            .comment(L.en("ticksleuth.configuration.samplerIntervalMs.tooltip"))
            .translation("ticksleuth.configuration.samplerIntervalMs")
            .defineInRange("intervalMs", 10, 1, 100);

    public static final ModConfigSpec.BooleanValue SAMPLER_ADAPTIVE_JFR = BUILDER
            .comment(L.en("ticksleuth.configuration.samplerAdaptiveJfr.tooltip"))
            .translation("ticksleuth.configuration.samplerAdaptiveJfr")
            .define("adaptiveJfrInterval", false);

    public static final ModConfigSpec.IntValue SAMPLER_JFR_MIN_PERIOD_MS = BUILDER
            .comment(L.en("ticksleuth.configuration.samplerJfrMinPeriodMs.tooltip"))
            .translation("ticksleuth.configuration.samplerJfrMinPeriodMs")
            // Phase 10: neuer Name, damit der neue Standard (4 statt 2 ms) auch in bestehenden Configs ankommt
            .defineInRange("jfrMinimumPeriodMs", 4, 1, 100);

    public static final ModConfigSpec.IntValue SAMPLER_MAX_DEPTH = BUILDER
            .comment(L.en("ticksleuth.configuration.samplerMaxDepth.tooltip"))
            .translation("ticksleuth.configuration.samplerMaxDepth")
            .defineInRange("maxDepth", 128, 16, 1024);

    public static final ModConfigSpec.DoubleValue SAMPLER_TREE_MIN_PERCENT = BUILDER
            .comment(L.en("ticksleuth.configuration.samplerTreeMinPercent.tooltip"))
            .translation("ticksleuth.configuration.samplerTreeMinPercent")
            .defineInRange("treeMinPercent", 0.5, 0.0, 50.0);

    static {
        BUILDER.pop();
    }

    // ----------------------------------------------------------------- rating
    static {
        BUILDER.comment(L.en("ticksleuth.configuration.rating.tooltip")).translation("ticksleuth.configuration.rating").push("rating");
    }

    public static final ModConfigSpec.DoubleValue RATING_WARN_PERCENT = BUILDER
            .comment(L.en("ticksleuth.configuration.ratingWarnPercent.tooltip"))
            .translation("ticksleuth.configuration.ratingWarnPercent")
            .defineInRange("warnPercent", 5.0, 0.5, 100.0);

    public static final ModConfigSpec.DoubleValue RATING_CRITICAL_PERCENT = BUILDER
            .comment(L.en("ticksleuth.configuration.ratingCriticalPercent.tooltip"))
            .translation("ticksleuth.configuration.ratingCriticalPercent")
            .defineInRange("criticalPercent", 15.0, 1.0, 100.0);

    public static final ModConfigSpec.IntValue REPEAT_SUPPRESS_MINUTES = BUILDER
            .comment(L.en("ticksleuth.configuration.repeatSuppressMinutes.tooltip"))
            .translation("ticksleuth.configuration.repeatSuppressMinutes")
            .defineInRange("repeatSuppressMinutes", 30, 0, 1440);

    public static final ModConfigSpec.ConfigValue<java.util.List<? extends String>> EXCLUDED_MODS = BUILDER
            .comment(L.en("ticksleuth.configuration.excludedMods.tooltip"))
            .translation("ticksleuth.configuration.excludedMods")
            .defineListAllowEmpty("excludedMods", java.util.List.of(), () -> "", o -> o instanceof String);

    static {
        BUILDER.pop();
    }

    // ---------------------------------------------------------------- reports
    static {
        BUILDER.comment(L.en("ticksleuth.configuration.reports.tooltip")).translation("ticksleuth.configuration.reports").push("reports");
    }

    public static final ModConfigSpec.IntValue MAX_REPORTS = BUILDER
            .comment(L.en("ticksleuth.configuration.maxReports.tooltip"))
            .translation("ticksleuth.configuration.maxReports")
            .defineInRange("maxReports", 50, 1, 10_000);

    public static final ModConfigSpec.IntValue MAX_NORMAL_REPORTS = BUILDER
            .comment(L.en("ticksleuth.configuration.maxNormalReports.tooltip"))
            .translation("ticksleuth.configuration.maxNormalReports")
            .defineInRange("maxNormalReports", 30, 1, 1000);

    public static final ModConfigSpec.BooleanValue AUTO_HTML = BUILDER
            .comment(L.en("ticksleuth.configuration.autoHtml.tooltip"))
            .translation("ticksleuth.configuration.autoHtml")
            .define("autoHtml", false);

    public static final ModConfigSpec.ConfigValue<String> REPORT_LANGUAGE = BUILDER
            .comment(L.en("ticksleuth.configuration.reportLanguage.tooltip"))
            .translation("ticksleuth.configuration.reportLanguage")
            .define("language", "auto", o -> o instanceof String str && (str.equals("auto") || str.matches("[a-z]{2,3}_[a-z0-9]{2,4}")));

    static {
        BUILDER.pop();
    }

    // ---------------------------------------------------------------- discord
    static {
        BUILDER.comment(L.en("ticksleuth.configuration.discord.tooltip"))
                .translation("ticksleuth.configuration.discord").push("discord");
    }

    public static final ModConfigSpec.IntValue DISCORD_PERMISSION_LEVEL = BUILDER
            .comment(L.en("ticksleuth.configuration.discordPermissionLevel.tooltip"))
            .translation("ticksleuth.configuration.discordPermissionLevel")
            .defineInRange("permissionLevel", 2, 0, 4);

    public static final ModConfigSpec.BooleanValue DISCORD_ANONYMIZE = BUILDER
            .comment(L.en("ticksleuth.configuration.discordAnonymize.tooltip"))
            .translation("ticksleuth.configuration.discordAnonymize")
            .define("anonymize", true);

    public static final ModConfigSpec.BooleanValue DISCORD_REMOVE_COORDINATES = BUILDER
            .comment(L.en("ticksleuth.configuration.discordRemoveCoordinates.tooltip"))
            .translation("ticksleuth.configuration.discordRemoveCoordinates")
            .define("removeCoordinates", false);

    public static final ModConfigSpec.BooleanValue DISCORD_AUTO_SEND = BUILDER
            .comment(L.en("ticksleuth.configuration.discordAutoSend.tooltip"))
            .translation("ticksleuth.configuration.discordAutoSend")
            .define("autoSend", false);

    public static final ModConfigSpec.IntValue DISCORD_AUTO_COOLDOWN_MINUTES = BUILDER
            .comment(L.en("ticksleuth.configuration.discordAutoCooldownMinutes.tooltip"))
            .translation("ticksleuth.configuration.discordAutoCooldownMinutes")
            .defineInRange("autoCooldownMinutes", 30, 1, 1440);

    static {
        BUILDER.pop();
    }

    // ---------------------------------------------------------------- gui
    static {
        BUILDER.comment(L.en("ticksleuth.configuration.gui.tooltip"))
                .translation("ticksleuth.configuration.gui").push("gui");
    }

    public static final ModConfigSpec.BooleanValue GUI_SERVER_STATS_FOR_ALL = BUILDER
            .comment(L.en("ticksleuth.configuration.guiServerStatsForAll.tooltip"))
            .translation("ticksleuth.configuration.guiServerStatsForAll")
            .define("serverStatsForAll", false);

    static {
        BUILDER.pop();
    }

    /** Die fertige Spezifikation, wird in {@link de.ticksleuth.TickSleuth} registriert. */
    public static final ModConfigSpec SPEC = BUILDER.build();

    private TickSleuthConfig() {
    }

    /**
     * Liest die Berechtigungsstufe; fällt auf 2 zurück, falls die Config noch nicht geladen ist
     * (z. B. sehr früh beim Start), damit Befehle niemals wegen der Config abstürzen.
     */
    public static int commandPermissionLevel() {
        return SPEC.isLoaded() ? COMMAND_PERMISSION_LEVEL.get() : 2;
    }

    /**
     * Liest einen Config-Wert sicher: vor dem Laden der Config (oder bei Fehlern) wird der
     * Standardwert verwendet. Nicht im Hot Path aufrufen (Werte einmal pro Sekunde lesen).
     */
    public static <T> T get(ModConfigSpec.ConfigValue<T> value) {
        return SPEC.isLoaded() ? value.get() : value.getDefault();
    }

    /** Ausgeschlossene Mod-IDs (klein geschrieben, ohne Leerzeichen). Nicht im Hot Path aufrufen. */
    public static java.util.Set<String> excludedMods() {
        java.util.Set<String> out = new java.util.HashSet<>();
        for (Object o : get(EXCLUDED_MODS)) {
            String id = String.valueOf(o).trim().toLowerCase(java.util.Locale.ROOT);
            if (!id.isEmpty()) {
                out.add(id);
            }
        }
        return out;
    }
}
