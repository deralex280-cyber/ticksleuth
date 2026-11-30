package de.ticksleuth.analysis;

import de.ticksleuth.analysis.Assessment.Confidence;
import de.ticksleuth.analysis.Assessment.Light;
import de.ticksleuth.analysis.Assessment.Problem;
import de.ticksleuth.environment.SettingsChanges;
import de.ticksleuth.environment.SettingsChanges.Change;
import de.ticksleuth.environment.StaticEnvironment;
import de.ticksleuth.environment.VanillaSettings;
import de.ticksleuth.i18n.L;
import de.ticksleuth.monitor.LagEvent;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Phase 9b: Macht aus Einstellungsänderungen kurz vor bzw. während eines Lags ein Problem ("Sichtweite erhöht (12 → 42
 * Chunks)"). Grundlage ist der zeitliche Zusammenhang – deshalb Sicherheit "wahrscheinlich". Die Empfehlung nennt den
 * alten Wert und den genauen Ort der Einstellung ({@link VanillaSettings}).
 */
final class SettingsChangeProblems {

    /** So lange vor dem Erkennen des Lags zählt eine Änderung noch als mögliche Ursache. */
    private static final long LEAD_MILLIS = 60_000;
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withZone(ZoneId.systemDefault());

    private SettingsChangeProblems() {
    }

    /**
     * @param share Anteil der Verschlechterung an der Last (Server: Anstieg der MSPT über die Basislinie, Client: FPS-Verlust)
     * @return Schlüssel der gemeldeten Einstellungen (zum Aussortieren doppelter Umgebungshinweise)
     */
    static java.util.Set<String> add(LagEvent e, ProfileResult p, StaticEnvironment env, SettingsChanges.Side side, double share,
                                      List<Problem> out) {
        long start = e.start().toEpochMilli();
        long end = start + Math.max(1, e.durationSeconds()) * 1000L;
        List<Change> changes = SettingsChanges.between(side, start - LEAD_MILLIS, end);
        // pro Einstellung: erste Erhöhung und letzter Wert im Zeitraum
        Map<String, Change> first = new LinkedHashMap<>();
        Map<String, Change> last = new LinkedHashMap<>();
        // Die Simulationsweite des Clients wirkt nur im Einzelspieler (auf einem Server gilt dessen Einstellung)
        boolean integrated = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer() != null;
        for (Change c : changes) {
            if (side == SettingsChanges.Side.CLIENT && c.key().equals("simulationDistance") && !integrated) {
                continue;
            }
            if (c.heavier()) {
                first.putIfAbsent(c.key(), c);
            }
            last.put(c.key(), c);
        }
        java.util.Set<String> keys = new java.util.HashSet<>();
        // Phase 10: Mehrere gleichzeitig erhöhte Einstellungen (z. B. Sicht- und Simulationsweite im selben Menü) werden EIN
        // Problem – sonst stünde derselbe MSPT-Anstieg zweimal mit vollem Anteil in der Liste.
        List<Problem> parts = new java.util.ArrayList<>();
        List<Boolean> revertedParts = new java.util.ArrayList<>();
        for (Change c : first.values()) {
            keys.add(c.key());
            long delta = (start - c.epochMillis()) / 1000;
            String when = delta > 0 ? L.tr("ticksleuth.settings.when_before", delta) : L.tr("ticksleuth.settings.when_during");
            String setting = c.side() == SettingsChanges.Side.SERVER && c.key().equals("viewDistance")
                    ? L.tr("ticksleuth.settings.the_server_view") : L.tr("ticksleuth.settings.the_setting", c.label());
            StringBuilder what = new StringBuilder(L.tr("ticksleuth.settings.what", CLOCK.format(Instant.ofEpochMilli(c.epochMillis())),
                    setting, c.from(), c.to(), when));
            if (c.factor() >= 1.5) {
                what.append(L.tr(c.key().equals("simulationDistance") ? "ticksleuth.settings.area_simulated"
                        : c.side() == SettingsChanges.Side.SERVER ? "ticksleuth.settings.area_loaded" : "ticksleuth.settings.area_drawn", c.factor()));
            }
            Change l = last.get(c.key());
            if (l != null && l != c && !l.to().equals(c.to())) {
                what.append(L.tr("ticksleuth.settings.later", CLOCK.format(Instant.ofEpochMilli(l.epochMillis())), l.to()));
            }
            Light light = share >= 0.15 && (c.factor() == 0 || c.factor() >= 2) ? Light.CRITICAL : Light.WARN;
            // schon wieder auf den alten Wert gestellt → nicht erneut "zurückstellen" empfehlen
            boolean reverted = l != null && l.to().equals(c.from());
            List<String> actions = reverted
                    ? List.of(L.tr("ticksleuth.settings.already_back", c.from()), L.tr("ticksleuth.settings.step_by_step"))
                    : List.of(action(c, p, env), L.tr("ticksleuth.settings.check_one"));
            parts.add(new Problem("settings:" + c.side() + ":" + c.key(), L.tr("ticksleuth.settings.title", c.label(), c.from(), c.to()),
                    light, Confidence.LIKELY, what.toString(), L.tr("ticksleuth.settings.who"), null, 0, 0, 0, Math.min(0.99, Math.max(0, share)),
                    actions, null, "TickSleuth"));
            revertedParts.add(reverted);
        }
        if (parts.size() == 1) {
            out.add(parts.get(0));
        } else if (parts.size() > 1) {
            out.add(merge(parts, new java.util.ArrayList<>(first.values()), revertedParts, side));
        }
        return keys;
    }

    /** Fasst mehrere Einstellungs-Probleme zu einem zusammen (gleicher Anteil, strengste Ampel, alle Rücknahmen). */
    private static Problem merge(List<Problem> parts, List<Change> changes, List<Boolean> reverted, SettingsChanges.Side side) {
        StringBuilder key = new StringBuilder("settings:").append(side).append(':');
        List<String> items = new java.util.ArrayList<>();
        StringBuilder what = new StringBuilder();
        List<String> actions = new java.util.ArrayList<>();
        Light light = Light.WARN;
        for (int i = 0; i < parts.size(); i++) {
            Problem p = parts.get(i);
            Change c = changes.get(i);
            if (i > 0) {
                key.append('+');
                what.append(' ');
            }
            key.append(c.key());
            items.add(L.tr("ticksleuth.settings.item", c.label(), c.from(), c.to()));
            what.append(p.what());
            if (p.light() == Light.CRITICAL) {
                light = Light.CRITICAL;
            }
            // die erste Empfehlung jedes Teils ist die konkrete Rücknahme bzw. "so lassen"
            String first = p.actions().get(0);
            actions.add(reverted.get(i) ? L.tr("ticksleuth.settings.labelled", c.label(), first) : first);
        }
        String list = items.size() == 2 ? L.tr("ticksleuth.fmt.and2", items.get(0), items.get(1))
                : L.tr("ticksleuth.fmt.and_last", String.join(", ", items.subList(0, items.size() - 1)), items.get(items.size() - 1));
        actions.add(L.tr("ticksleuth.settings.check_each"));
        Problem p0 = parts.get(0);
        return new Problem(key.toString(), L.tr("ticksleuth.settings.title_many", list), light, Confidence.LIKELY, what.toString(),
                L.tr("ticksleuth.settings.who"), null, 0, 0, 0, p0.share(), actions, null, "TickSleuth");
    }

    /** Konkrete Rücknahme mit dem genauen Ort der Einstellung. */
    private static String action(Change c, ProfileResult p, StaticEnvironment env) {
        return switch (c.key()) {
            case "renderDistance" -> L.tr("ticksleuth.settings.back", c.from(), VanillaSettings.renderDistance(env))
                    // nur, wenn in diesem Spiel wirklich eine Einzelspielerwelt läuft (nicht bei Verbindung zu einem Server)
                    + (net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer() != null && !VanillaSettings.dedicated(env)
                    ? L.tr("ticksleuth.settings.back_render_sp") : "");
            case "viewDistance" -> L.tr("ticksleuth.settings.back", c.from(), VanillaSettings.serverViewDistance(env));
            case "simulationDistance" -> L.tr("ticksleuth.settings.back", c.from(), VanillaSettings.simulationDistance(env));
            case "graphicsMode" -> L.tr("ticksleuth.settings.back", c.from(), VanillaSettings.graphicsMode(env));
            case "particles" -> L.tr("ticksleuth.settings.back", c.from(), VanillaSettings.particles(env));
            case "entityDistance" -> L.tr("ticksleuth.settings.back", c.from(), VanillaSettings.entityDistance(env));
            case "shader" -> {
                String key = p != null && p.render() != null ? p.render().shaderToggleKey() : null;
                yield key != null ? L.tr("ticksleuth.settings.shader_off_key", VanillaSettings.shaderPacks(), key)
                        : L.tr("ticksleuth.settings.shader_off", VanillaSettings.shaderPacks());
            }
            default -> L.tr("ticksleuth.settings.back_plain", c.from());
        };
    }
}
