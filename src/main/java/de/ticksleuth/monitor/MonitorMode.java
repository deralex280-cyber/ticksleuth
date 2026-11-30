package de.ticksleuth.monitor;

import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Localized;

import java.util.Locale;

/**
 * Teil B2: Modus des Server-Monitors (Config monitor.mode, /ticksleuth monitor).
 * <ul>
 *   <li>{@link #AUTO} – Dauer-Monitor, automatische Analysen, Normal-Stichproben (Standard)</li>
 *   <li>{@link #MANUAL} – kein Dauer-Monitor; gemessen wird nur mit /ticksleuth start, mob, selftest</li>
 *   <li>{@link #OFF} – komplett ruhig: keine Listener, keine Messung; nur die Befehle bleiben (zum Wiedereinschalten)</li>
 * </ul>
 */
public enum MonitorMode implements Localized {
    AUTO("auto"),
    MANUAL("manual"),
    OFF("off");

    public final String id;

    MonitorMode(String id) {
        this.id = id;
    }

    /** @return Modus zu einer Kennung; unbekannt → AUTO */
    public static MonitorMode fromId(String id) {
        if (id != null) {
            String s = id.trim().toLowerCase(Locale.ROOT);
            for (MonitorMode m : values()) {
                if (m.id.equals(s)) {
                    return m;
                }
            }
        }
        return AUTO;
    }

    /** @return Modus zu einer Kennung oder null */
    public static MonitorMode parse(String id) {
        if (id != null) {
            String s = id.trim().toLowerCase(Locale.ROOT);
            for (MonitorMode m : values()) {
                if (m.id.equals(s)) {
                    return m;
                }
            }
        }
        return null;
    }

    public String displayName() {
        return L.tr("ticksleuth.monitor.mode." + id);
    }

    @Override
    public String localized() {
        return displayName();
    }
}
