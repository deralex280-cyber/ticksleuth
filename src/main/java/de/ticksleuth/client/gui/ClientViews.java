package de.ticksleuth.client.gui;

import com.google.gson.JsonObject;
import de.ticksleuth.analysis.Assessment;
import de.ticksleuth.analysis.ModConfigFinder;
import de.ticksleuth.analysis.ModCost;
import de.ticksleuth.analysis.ProfileResult;
import de.ticksleuth.analysis.RenderAnalysis;
import de.ticksleuth.analysis.TypeCost;
import de.ticksleuth.client.ClientFrameMonitor;
import de.ticksleuth.environment.ClientSnapshot;
import de.ticksleuth.gui.View;
import de.ticksleuth.i18n.L;
import de.ticksleuth.monitor.ClientPerformance;
import de.ticksleuth.monitor.LagEvent;
import de.ticksleuth.monitor.LagHistory;
import de.ticksleuth.report.LagNotifier;
import net.minecraft.client.Minecraft;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Phase 9: Seiten aus den eigenen Client-Daten (FPS, Render-Kosten, HUD-Einstellungen). Gebaut im Client, ohne Server –
 * die sieht jeder Spieler (es sind seine eigenen Daten). Teil B: Texte in der Spielsprache (Render-Thread, {@link L}).
 */
final class ClientViews {

    private ClientViews() {
    }

    /** @return Client-Seite zu diesem Tab oder null (Tab hat keine Client-Daten) */
    static JsonObject build(String tab, String arg) {
        return switch (tab) {
            case "overview" -> overview();
            case "problems" -> problems();
            case "mods" -> arg != null && arg.startsWith("client:") ? modDetail(arg.substring(7)) : mods(arg);
            case "history" -> history();
            case "system" -> system();
            case "settings" -> settings();
            default -> null;
        };
    }

    static LagEvent latestClient() {
        for (LagEvent e : LagHistory.latest(50)) {
            if (e.assessment() != null && "Client".equals(e.side())) {
                return e;
            }
        }
        return null;
    }

    private static String f1(double v) {
        return L.num(v, 1);
    }

    private static String f2(double v) {
        return L.num(v, 2);
    }

    private static String time(Instant t) {
        return L.dateTime(t);
    }

    private static String[] row(String k, String v, int c) {
        return new String[]{k, v, String.valueOf(c)};
    }

    private static int fpsColor(double fps) {
        double base = ClientPerformance.baselineLearned ? ClientPerformance.baselineFps : 0;
        return base > 0 ? (fps >= base * 0.8 ? View.GREEN : fps >= base * 0.5 ? View.YELLOW : View.RED)
                : (fps >= 60 ? View.GREEN : fps >= 30 ? View.YELLOW : View.RED);
    }

    // ------------------------------------------------------------------ Übersicht

    private static JsonObject overview() {
        View v = new View("overview", L.tr("ticksleuth.gui.tab.overview"));
        v.h(L.tr("ticksleuth.cv.your_client"));
        Minecraft mc = Minecraft.getInstance();
        int fps = mc.getFps();
        List<String[]> rows = new ArrayList<>();
        rows.add(row("FPS", String.valueOf(fps), fpsColor(fps)));
        rows.add(row(L.tr("ticksleuth.cv.normal_fps"), ClientPerformance.baselineLearned ? L.num(ClientPerformance.baselineFps, 0)
                : L.tr("ticksleuth.gui.learning"), View.GRAY));
        if (ClientPerformance.available) {
            rows.add(row(L.tr("ticksleuth.cv.frame_time"), L.tr("ticksleuth.cv.frame_time_value", f1(ClientPerformance.avgFrameMs),
                    ClientPerformance.maxFrameMs), View.GRAY));
        }
        long remaining = ClientFrameMonitor.remainingSeconds();
        boolean monitorOn = de.ticksleuth.client.ClientMonitorControl.enabled();
        rows.add(row(L.tr("ticksleuth.gui.status"), remaining >= 0 ? L.tr("ticksleuth.cv.analysis_running", remaining)
                : monitorOn ? L.tr("ticksleuth.cv.fps_monitor_cost", de.ticksleuth.client.ClientMonitorControl.cost())
                : L.tr("ticksleuth.cv.fps_monitor_off"), remaining >= 0 ? View.AQUA : monitorOn ? View.GREEN : View.GRAY));
        v.kv(rows);
        if (remaining < 0) {
            v.buttons(View.tooltip(View.act(L.tr("ticksleuth.cv.start_analysis", 30), "clientAnalysis", "30"),
                    L.tr("ticksleuth.cv.start_analysis_tip")));
        }
        LagEvent e = latestClient();
        if (e != null) {
            Assessment a = e.assessment();
            v.h(L.tr("ticksleuth.cv.latest_analysis", time(e.start())), View.WHITE);
            v.p((a.health() < 0 ? L.tr("ticksleuth.gui.health_not_rated") : L.tr("ticksleuth.gui.health", a.health())) + " · " + LagNotifier.details(e),
                    a.health() < 0 ? View.GRAY : a.health() >= 75 ? View.GREEN : a.health() >= 50 ? View.GOLD : View.RED);
            RenderAnalysis ra = e.profile() != null ? e.profile().render() : null;
            if (ra != null) {
                v.p(L.tr("ticksleuth.cv.most_expensive_per_frame", String.join(" · ", ra.parts().stream()
                        .filter(p -> !p.key().equals("rest") && !p.key().equals("idle")).limit(3)
                        .map(p -> p.name() + " " + f1(p.msPerFrame()) + " ms").toList())), View.WHITE);
            }
            int n = 0;
            for (Assessment.Problem p : a.problems()) {
                if (++n > 3) {
                    break;
                }
                v.problem(p, n, false, p.share() >= 0.005 ? LagNotifier.percent(p.share()) : null);
            }
        }
        return v.build();
    }

    // ------------------------------------------------------------------ Probleme

    private static JsonObject problems() {
        View v = new View("problems", L.tr("ticksleuth.gui.tab.problems_long"));
        LagEvent e = latestClient();
        if (e == null) {
            return v.h(L.tr("ticksleuth.cv.your_client")).note(L.tr("ticksleuth.cv.no_analysis_hint")).build();
        }
        v.h(L.tr("ticksleuth.cv.analysis_of", time(e.start())));
        int n = 0;
        for (Assessment.Problem p : e.assessment().problems()) {
            v.problem(p, ++n, false, p.share() >= 0.005 ? LagNotifier.percent(p.share()) : null);
        }
        if (n == 0) {
            v.p("✔ " + L.tr("ticksleuth.cv.no_render_problems"), View.GREEN);
        }
        return v.build();
    }

    // ------------------------------------------------------------------ Mods (Render-Kosten)

    private static JsonObject mods(String arg) {
        View v = new View("mods", L.tr("ticksleuth.gui.tab.mods"));
        if (arg != null && !arg.isEmpty()) {
            return null; // Server-Detailseite offen
        }
        LagEvent e = latestClient();
        if (e == null || e.profile() == null) {
            return v.h(L.tr("ticksleuth.cv.mods_title")).note(L.tr("ticksleuth.cv.no_analysis")).build();
        }
        ProfileResult p = e.profile();
        v.h(L.tr("ticksleuth.cv.mods_title_of", time(e.start())));
        RenderAnalysis ra = p.render();
        if (ra != null) {
            v.p(L.tr("ticksleuth.cv.frame_time_of", f1(ra.frameMs())), View.WHITE);
            for (RenderAnalysis.Part part : ra.parts()) {
                v.bullet(part.name() + ": " + f2(part.msPerFrame()) + " ms (" + LagNotifier.percent(part.share()) + ")"
                        + (part.detail() != null ? " – " + part.detail() : ""), part.key().equals("idle") || part.key().equals("rest") ? View.GRAY
                        : part.share() >= 0.25 ? View.RED : part.share() >= 0.10 ? View.GOLD : View.WHITE);
            }
            if (ra.chunkBuildCores() > 0.05) {
                v.bullet(L.tr("ticksleuth.cv.chunk_build", f1(ra.chunkBuildCores()), ra.chunkBuildThreads()),
                        ra.chunkBuildCores() >= 2 ? View.GOLD : View.GRAY);
            }
            if (!ra.particles().isEmpty()) {
                v.note(L.tr("ticksleuth.cv.particles", String.join(", ", ra.particles().stream().limit(4)
                        .map(pm -> pm.modName() + " " + L.num(pm.count(), 0)).toList())));
            }
        }
        View.Table t = new View.Table("cmods").search(true).sort(2, true)
                .col(L.tr("ticksleuth.gui.col.light"), 2, 5, false).col("Mod", 5, 9, false).col(L.tr("ticksleuth.cv.col_ms_frame"), 2, 8, true)
                .col(L.tr("ticksleuth.gui.col.share"), 2, 7, true).col(L.tr("ticksleuth.gui.col.kind"), 3, 3, false)
                .col(L.tr("ticksleuth.gui.col.confidence"), 3, 1, false);
        for (Assessment.ModRating r : e.assessment().ratings()) {
            boolean base = r.modId().equals("minecraft"); // Vanilla zeichnet fast alles selbst – Grundlast, kein Befund
            t.row(List.of(base ? L.tr("ticksleuth.cv.base_load") : r.light().displayName(), r.modName(), f2(r.msPerTick()),
                            LagNotifier.percent(r.share()), base ? L.tr("ticksleuth.cv.vanilla_rendering") : r.kind().displayName(),
                            r.confidence().displayName()),
                    List.of(String.valueOf(2 - r.light().ordinal()), r.modName(), String.valueOf(r.msPerTick()), String.valueOf(r.share()),
                            r.kind().displayName(), r.confidence().displayName()),
                    base ? View.GRAY : View.lightColor(r.light()), new String[]{"mods", "client:" + r.modId()}, r.summary());
        }
        v.add(t.build());
        return v.build();
    }

    private static JsonObject modDetail(String modId) {
        View v = new View("mods", L.tr("ticksleuth.cv.mod_details"));
        v.buttons(View.act(L.tr("ticksleuth.gui.btn.back"), "back", null));
        LagEvent e = latestClient();
        ProfileResult p = e != null ? e.profile() : null;
        ModCost m = p != null ? p.mod(modId) : null;
        if (m == null) {
            return v.note(L.tr("ticksleuth.cv.no_data_for", modId)).build();
        }
        v.h(L.tr("ticksleuth.cv.mod_title", m.mod().displayName()));
        String perFrame = L.tr("ticksleuth.cv.ms_per_frame");
        List<String[]> rows = new ArrayList<>();
        rows.add(row(L.tr("ticksleuth.gui.md.caused"), f2(m.bestMs()) + " " + perFrame + " (" + LagNotifier.percent(m.bestShare()) + ")", View.WHITE));
        rows.add(row(L.tr("ticksleuth.cv.instr"), f2(m.msPerTick()) + " " + perFrame, View.GRAY));
        if (m.hasSampler()) {
            rows.add(row(L.tr("ticksleuth.gui.md.own"), f2(m.samplerSelfMs()) + " " + perFrame, View.GRAY));
            if (m.samplerViaMixinMs() >= 0.01) {
                rows.add(row(L.tr("ticksleuth.gui.md.mixin"), L.tr("ticksleuth.cv.mixin_value", f2(m.samplerViaMixinMs())), View.GOLD));
            }
        }
        v.kv(rows);
        List<TypeCost> types = p.types().stream().filter(t -> t.mod().id().equals(modId)).limit(8).toList();
        if (!types.isEmpty()) {
            v.h(L.tr("ticksleuth.cv.top_renderers"), View.WHITE);
            for (TypeCost t : types) {
                v.bullet(L.tr("ticksleuth.cv.type_line", t.id(), t.category().displayName(), t.msPerTick(), t.instancesPerTick())
                        + (t.microsPerCall() > 0 ? L.tr("ticksleuth.cv.type_each", t.microsPerCall()) : ""), View.WHITE);
            }
        }
        if (!m.topMethods().isEmpty()) {
            v.h(L.tr("ticksleuth.cv.top_methods"), View.WHITE);
            for (var mc : m.topMethods()) {
                v.bullet(mc.method() + ": " + f2(mc.ms()) + " " + perFrame + (mc.mixinFrom() != null ? L.tr("ticksleuth.gui.md.mixin_of", mc.mixinFrom()) : ""),
                        mc.mixinFrom() != null ? View.GOLD : View.WHITE);
            }
        }
        v.h(L.tr("ticksleuth.gui.md.config"), View.WHITE);
        ModConfigFinder.Result cfg = ModConfigFinder.find(modId, ModConfigFinder.Purpose.RENDER);
        v.p(ModConfigFinder.advice(m.mod().displayName(), cfg, L.tr("ticksleuth.cv.config_what"), L.tr("ticksleuth.cv.config_try")),
                cfg.found() ? View.YELLOW : View.GRAY);
        return v.build();
    }

    // ------------------------------------------------------------------ Verlauf

    private static JsonObject history() {
        View v = new View("history", L.tr("ticksleuth.gui.tab.history"));
        int[][] h = ClientFrameMonitor.history(600);
        if (h[0].length == 0) {
            return v.note(L.tr("ticksleuth.cv.no_history")).build();
        }
        List<Object[]> marks = new ArrayList<>();
        long nowSec = Instant.now().getEpochSecond();
        for (LagEvent e : LagHistory.latest(50)) {
            if (!"Client".equals(e.side())) {
                continue;
            }
            int start = (int) (h[0].length - (nowSec - e.start().getEpochSecond()));
            if (start + e.durationSeconds() >= 0) {
                marks.add(new Object[]{Math.max(0, start), Math.max(1, e.durationSeconds()), e.manual() ? View.AQUA : View.GOLD,
                        L.tr(e.manual() ? "ticksleuth.cv.mark_analysis" : "ticksleuth.cv.mark_drop", time(e.start()))});
            }
        }
        for (int i = 0; i < h[1].length; i++) {
            if (h[1][i] >= 250) {
                marks.add(new Object[]{i, 1, View.RED, L.tr("ticksleuth.cv.mark_stutter", h[1][i])});
            }
        }
        double base = ClientPerformance.baselineLearned ? ClientPerformance.baselineFps : 60;
        v.p(L.tr("ticksleuth.cv.history_title", Math.max(1, h[0].length / 60), Minecraft.getInstance().getFps(), L.num(base, 0)), View.WHITE);
        v.add(View.graph("FPS", h[0], "FPS", base, true, base * 0.8, base * 0.5, marks));
        v.note(L.tr("ticksleuth.cv.history_note"));
        return v.build();
    }

    // ------------------------------------------------------------------ System

    private static JsonObject system() {
        View v = new View("system", L.tr("ticksleuth.gui.tab.system"));
        ClientSnapshot c = ClientSnapshot.current();
        v.h(L.tr("ticksleuth.cv.your_client"));
        if (c == null) {
            return v.note(L.tr("ticksleuth.cv.detecting")).build();
        }
        List<String[]> rows = new ArrayList<>();
        rows.add(row(L.tr("ticksleuth.cv.gpu"), c.gpuRenderer() + " (" + c.gpuVendor() + ")", View.WHITE));
        rows.add(row(L.tr("ticksleuth.cv.driver"), c.glVersion(), View.GRAY));
        rows.add(row(L.tr("ticksleuth.cv.window"), c.windowWidth() + "×" + c.windowHeight() + (c.fullscreen() ? " " + L.tr("ticksleuth.cv.fullscreen") : "")
                + (c.monitorWidth() > 0 ? " · " + L.tr("ticksleuth.cv.monitor", c.monitorWidth() + "×" + c.monitorHeight(), c.monitorRefreshRate()) : ""),
                View.WHITE));
        rows.add(row(L.tr("ticksleuth.cv.graphics"), L.tr("ticksleuth.cv.graphics_value", c.renderDistance(),
                c.framerateLimit() >= ClientSnapshot.UNLIMITED_FRAMERATE ? L.tr("ticksleuth.cv.unlimited") : String.valueOf(c.framerateLimit()),
                L.tr(c.vsync() ? "ticksleuth.on" : "ticksleuth.off"), c.graphicsMode(), c.particles(),
                L.pct(c.entityDistance())), View.WHITE));
        v.kv(rows);
        v.h(L.tr("ticksleuth.cv.measurements"), View.WHITE);
        v.kv(List.of(state(L.tr("ticksleuth.cv.be_renderer"), "RenderBlockEntityMixin"), state(L.tr("ticksleuth.cv.entity_renderer"), "RenderEntityMixin"),
                state(L.tr("ticksleuth.cv.particles_name"), "RenderParticleMixin")));
        v.note(L.tr("ticksleuth.cv.render_note"));
        return v.build();
    }

    private static String[] state(String name, String mixin) {
        String prop = System.getProperty("ticksleuth.mixin." + mixin);
        return prop == null ? row(name, L.tr("ticksleuth.cv.mixin_not_applied"), View.RED)
                : row(name, de.ticksleuth.i18n.Labels.mixinState(prop), prop.equals("active") ? View.GREEN : View.YELLOW);
    }

    // ------------------------------------------------------------------ Einstellungen (Client)

    private static JsonObject settings() {
        View v = new View("settings", L.tr("ticksleuth.gui.tab.settings"));
        // Teil B: eigene TickSleuth-Sprache (unabhängig von der Spielsprache) – alle Sprachdateien automatisch
        v.h(L.tr("ticksleuth.cv.lang_title"));
        List<String> langCodes = new ArrayList<>();
        List<String> langNames = new ArrayList<>();
        langCodes.add(de.ticksleuth.client.ClientLang.AUTO);
        langNames.add(L.tr("ticksleuth.cv.lang_auto", de.ticksleuth.i18n.Lang.fromCode(de.ticksleuth.client.ClientLang.gameCode()).nativeName()));
        for (de.ticksleuth.i18n.Lang l : de.ticksleuth.i18n.Lang.available()) {
            langCodes.add(l.code());
            langNames.add(l.nativeName());
        }
        String pref = de.ticksleuth.client.ClientLang.preference();
        de.ticksleuth.i18n.Lang prefLang = de.ticksleuth.i18n.Lang.byCode(pref);
        v.add(View.setting("client", "language", L.tr("ticksleuth.cv.lang_label"), "enum", prefLang != null ? prefLang.code() : "auto",
                0, 0, 0, langCodes, langNames, L.tr("ticksleuth.cv.lang_help")));
        // Teil B2: FPS-Überwachung dieses Clients an/aus (wie /ticksleuth client monitor)
        v.h(L.tr("ticksleuth.cv.monitor_title"));
        v.add(View.setting("client", "fpsMonitor", L.tr("ticksleuth.configuration.fpsMonitor"), "bool",
                String.valueOf(de.ticksleuth.client.ClientMonitorControl.enabled()), 0, 0, 0, null, null,
                L.tr("ticksleuth.cv.monitor_help", de.ticksleuth.client.ClientMonitorControl.cost())));
        v.h(L.tr("ticksleuth.cv.hud_title"));
        v.add(View.setting("client", "hud.enabled", L.tr("ticksleuth.configuration.hudEnabled"), "bool",
                String.valueOf(TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_ENABLED)),
                0, 0, 0, null, null, L.tr("ticksleuth.cv.hud_key", TickSleuthKeys.HUD.getTranslatedKeyMessage().getString())));
        List<String> corners = new ArrayList<>();
        List<String> cornerNames = new ArrayList<>();
        for (TickSleuthClientConfig.Corner c : TickSleuthClientConfig.Corner.values()) {
            corners.add(c.name());
            cornerNames.add(L.tr("ticksleuth.cv.corner." + c.name().toLowerCase(Locale.ROOT)));
        }
        v.add(View.setting("client", "hud.corner", L.tr("ticksleuth.configuration.hudCorner"), "enum",
                TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_CORNER).name(), 0, 0, 0, corners, cornerNames, null));
        v.add(View.setting("client", "hud.scale", L.tr("ticksleuth.configuration.hudScale"), "double",
                String.format(Locale.ROOT, "%.2f", TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_SCALE)), 0.5, 3.0, 0.25, null, null, null));
        v.add(View.setting("client", "hud.showMspt", L.tr("ticksleuth.configuration.hudShowMspt"), "bool",
                String.valueOf(TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_SHOW_MSPT)), 0, 0, 0, null, null, L.tr("ticksleuth.cv.server_allows")));
        v.add(View.setting("client", "hud.showTps", L.tr("ticksleuth.configuration.hudShowTps"), "bool",
                String.valueOf(TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_SHOW_TPS)), 0, 0, 0, null, null, L.tr("ticksleuth.cv.server_allows")));
        v.add(View.setting("client", "hud.showFps", L.tr("ticksleuth.configuration.hudShowFps"), "bool",
                String.valueOf(TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_SHOW_FPS)), 0, 0, 0, null, null, null));
        v.note(L.tr("ticksleuth.cv.keys", TickSleuthKeys.OPEN.getTranslatedKeyMessage().getString(),
                TickSleuthKeys.HUD.getTranslatedKeyMessage().getString()));
        return v.build();
    }

    /** Client-Einstellung setzen (Werte kommen aus der eigenen Seite, trotzdem prüfen). */
    static void applyClientSetting(String key, String value) {
        try {
            switch (key) {
                case "language" -> de.ticksleuth.client.ClientLang.choose(value);
                case "fpsMonitor" -> de.ticksleuth.client.ClientMonitorControl.setEnabled(Boolean.parseBoolean(value));
                case "hud.enabled" -> TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_ENABLED, Boolean.parseBoolean(value));
                case "hud.corner" -> TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_CORNER, TickSleuthClientConfig.Corner.valueOf(value));
                case "hud.scale" -> TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_SCALE, Math.max(0.5, Math.min(3.0, Double.parseDouble(value))));
                case "hud.showMspt" -> TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_SHOW_MSPT, Boolean.parseBoolean(value));
                case "hud.showTps" -> TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_SHOW_TPS, Boolean.parseBoolean(value));
                case "hud.showFps" -> TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_SHOW_FPS, Boolean.parseBoolean(value));
                default -> {
                }
            }
        } catch (RuntimeException ignored) {
            // ungültiger Wert – nichts ändern
        }
    }
}
