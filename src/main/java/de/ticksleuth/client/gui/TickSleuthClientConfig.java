package de.ticksleuth.client.gui;

import net.neoforged.neoforge.common.ModConfigSpec;

/**
 * Phase 9: Client-Einstellungen (config/ticksleuth-client.toml) – TickSleuth-Sprache (Teil B) und HUD. Änderbar im TickSleuth-Fenster
 * (Tab Einstellungen), über die Mod-Liste (Konfiguration), per /ticksleuth language und per Tastenkürzel (HUD ein/aus).
 */
public final class TickSleuthClientConfig {

    /** Ecke des HUD. */
    public enum Corner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    static {
        BUILDER.comment(de.ticksleuth.i18n.L.en("ticksleuth.configuration.clientGeneral.tooltip"))
                .translation("ticksleuth.configuration.clientGeneral").push("general");
    }

    /**
     * Teil B: Sprache von TickSleuth auf diesem Client ("auto" = Spielsprache, sonst ein Sprachcode wie "en_us"). Wird mit dem
     * Server abgeglichen (/ticksleuth language, Fenster → Einstellungen); gilt auch im Hauptmenü (Config-Bildschirm, Tastennamen).
     */
    public static final ModConfigSpec.ConfigValue<String> LANGUAGE = BUILDER
            .comment(de.ticksleuth.i18n.L.en("ticksleuth.configuration.clientLanguage.tooltip"))
            .translation("ticksleuth.configuration.clientLanguage")
            .define("language", "auto", o -> o instanceof String str && (str.equals("auto") || str.matches("[a-z]{2,3}_[a-z0-9]{2,4}")));

    /** Teil B2: FPS-Überwachung und automatische Client-Analysen dieses Clients (/ticksleuth client monitor on|off). */
    public static final ModConfigSpec.BooleanValue FPS_MONITOR = BUILDER
            .comment(de.ticksleuth.i18n.L.en("ticksleuth.configuration.fpsMonitor.tooltip"))
            .translation("ticksleuth.configuration.fpsMonitor")
            .define("fpsMonitor", true);

    static {
        BUILDER.pop();
    }

    static {
        BUILDER.comment(de.ticksleuth.i18n.L.en("ticksleuth.configuration.hud.tooltip"))
                .translation("ticksleuth.configuration.hud").push("hud");
    }

    public static final ModConfigSpec.BooleanValue HUD_ENABLED = BUILDER
            .comment(de.ticksleuth.i18n.L.en("ticksleuth.configuration.hudEnabled.tooltip"))
            .translation("ticksleuth.configuration.hudEnabled")
            .define("enabled", false);

    public static final ModConfigSpec.EnumValue<Corner> HUD_CORNER = BUILDER
            .comment(de.ticksleuth.i18n.L.en("ticksleuth.configuration.hudCorner.tooltip"))
            .translation("ticksleuth.configuration.hudCorner")
            .defineEnum("corner", Corner.TOP_LEFT);

    public static final ModConfigSpec.DoubleValue HUD_SCALE = BUILDER
            .comment(de.ticksleuth.i18n.L.en("ticksleuth.configuration.hudScale.tooltip"))
            .translation("ticksleuth.configuration.hudScale")
            .defineInRange("scale", 1.0, 0.5, 3.0);

    public static final ModConfigSpec.BooleanValue HUD_SHOW_MSPT = BUILDER
            .comment(de.ticksleuth.i18n.L.en("ticksleuth.configuration.hudShowMspt.tooltip"))
            .translation("ticksleuth.configuration.hudShowMspt")
            .define("showMspt", true);

    public static final ModConfigSpec.BooleanValue HUD_SHOW_TPS = BUILDER
            .comment(de.ticksleuth.i18n.L.en("ticksleuth.configuration.hudShowTps.tooltip"))
            .translation("ticksleuth.configuration.hudShowTps")
            .define("showTps", true);

    public static final ModConfigSpec.BooleanValue HUD_SHOW_FPS = BUILDER
            .comment(de.ticksleuth.i18n.L.en("ticksleuth.configuration.hudShowFps.tooltip"))
            .translation("ticksleuth.configuration.hudShowFps")
            .define("showFps", true);

    static {
        BUILDER.pop();
    }

    public static final ModConfigSpec SPEC = BUILDER.build();

    private TickSleuthClientConfig() {
    }

    /** Sicher lesen (vor dem Laden: Standardwert). */
    public static <T> T get(ModConfigSpec.ConfigValue<T> v) {
        return SPEC.isLoaded() ? v.get() : v.getDefault();
    }

    /** Wert setzen und speichern. */
    public static <T> void set(ModConfigSpec.ConfigValue<T> v, T value) {
        if (SPEC.isLoaded()) {
            v.set(value);
            SPEC.save();
        }
    }
}
