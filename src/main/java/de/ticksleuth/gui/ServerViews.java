package de.ticksleuth.gui;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.ticksleuth.analysis.Assessment;
import de.ticksleuth.analysis.ModConfigFinder;
import de.ticksleuth.analysis.ModCost;
import de.ticksleuth.analysis.ProfileResult;
import de.ticksleuth.analysis.TypeCost;
import de.ticksleuth.analysis.WorldAnalysis;
import de.ticksleuth.command.ExportCommands;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.environment.ClientSnapshot;
import de.ticksleuth.environment.EnvironmentChecks;
import de.ticksleuth.environment.EnvironmentService;
import de.ticksleuth.environment.EnvironmentWarning;
import de.ticksleuth.environment.RuntimeSnapshot;
import de.ticksleuth.environment.StaticEnvironment;
import de.ticksleuth.environment.WorldDetector;
import de.ticksleuth.environment.WorldSnapshot;
import de.ticksleuth.i18n.L;
import de.ticksleuth.instrument.Instrumentation;
import de.ticksleuth.instrument.WorldgenStats;
import de.ticksleuth.mob.MobAnalyzer;
import de.ticksleuth.mob.MobReport;
import de.ticksleuth.monitor.LagEvent;
import de.ticksleuth.monitor.LagHistory;
import de.ticksleuth.monitor.ServerLagDetector;
import de.ticksleuth.monitor.ServerTickMonitor;
import de.ticksleuth.report.LagNotifier;
import de.ticksleuth.report.ReportFiles;
import de.ticksleuth.share.DiscordSecrets;
import net.minecraft.server.level.ServerPlayer;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Phase 9: Seiten, die der Server für das TickSleuth-Fenster baut (Server-Thread). Jede Seite enthält nur, was der Spieler
 * laut {@link GuiServer.Access} sehen darf – Nicht-Admins bekommen keine Server-Daten, keine Koordinaten und nichts von
 * Discord (nicht einmal, ob ein Webhook eingerichtet ist).
 */
public final class ServerViews {


    private ServerViews() {
    }

    static JsonObject build(String tab, String arg, ServerPlayer player, GuiServer.Access a) {
        return switch (tab) {
            case "live" -> live(a);
            case "overview" -> overview(a);
            case "history" -> history(a);
            case "settings" -> settings(a);
            case "problems" -> a.admin() ? problems(a) : denied(tab, L.tr("ticksleuth.gui.tab.problems_long"), a);
            case "mods" -> a.admin() ? (arg.isEmpty() ? mods() : modDetail(arg)) : denied(tab, L.tr("ticksleuth.gui.tab.mods"), a);
            case "hotspots" -> a.admin() ? hotspots(a) : denied(tab, L.tr("ticksleuth.gui.tab.hotspots"), a);
            case "mobs" -> a.admin() ? mobs() : denied(tab, L.tr("ticksleuth.gui.tab.mobs"), a);
            case "dims" -> a.admin() ? dims() : denied(tab, L.tr("ticksleuth.gui.tab.dims"), a);
            case "worldgen" -> a.admin() ? worldgen() : denied(tab, L.tr("ticksleuth.gui.tab.worldgen"), a);
            case "compare" -> a.admin() ? compare() : denied(tab, L.tr("ticksleuth.gui.tab.compare"), a);
            case "system" -> a.admin() ? system(player) : denied(tab, L.tr("ticksleuth.gui.tab.system"), a);
            default -> new View(tab, "?").p(L.tr("ticksleuth.gui.unknown_page"), View.RED).build();
        };
    }

    private static JsonObject denied(String tab, String title, GuiServer.Access a) {
        return new View(tab, title).flag("admin", false)
                .note(L.tr("ticksleuth.gui.denied", a.adminLevel()))
                .build();
    }

    // ------------------------------------------------------------------ Hilfen

    static LagEvent latest(String side) {
        for (LagEvent e : LagHistory.latest(50)) {
            if (e.assessment() != null && side.equals(e.side())) {
                return e;
            }
        }
        return null;
    }

    static String f1(double v) {
        return L.num(v, 1);
    }

    static String f2(double v) {
        return L.num(v, 2);
    }

    static String pct(double share) {
        return LagNotifier.percent(share);
    }

    static int msptColor(double mspt) {
        return mspt <= 40 ? View.GREEN : mspt <= 50 ? View.YELLOW : View.RED;
    }

    static int tpsColor(double tps) {
        return tps >= 19.5 ? View.GREEN : tps >= 15 ? View.YELLOW : View.RED;
    }

    static int healthColor(int h) {
        return h >= 75 ? View.GREEN : h >= 50 ? View.GOLD : View.RED;
    }

    private static String[] row(String k, String v, int color) {
        return new String[]{k, v, String.valueOf(color)};
    }

    private static String eventTitle(LagEvent e) {
        String kind = L.tr(e.profile() != null ? switch (e.profile().kind()) {
            case MANUAL -> "ticksleuth.kind_of.manual";
            case NORMAL_SAMPLE -> "ticksleuth.kind_of.normal";
            case CLIENT -> "ticksleuth.gui.kind.client";
            default -> e.manual() ? "ticksleuth.kind_of.manual" : "ticksleuth.kind_of.lag";
        } : "ticksleuth.gui.kind.analysis");
        return L.tr("ticksleuth.gui.event_title", kind, L.dateTime(e.start()));
    }

    // ------------------------------------------------------------------ Live (HUD und Kopf)

    private static JsonObject live(GuiServer.Access a) {
        JsonObject o = new JsonObject();
        o.addProperty("tab", "live");
        o.addProperty("allowed", a.live());
        o.addProperty("admin", a.admin());
        if (a.live() && ServerTickMonitor.running()) {
            o.addProperty("mspt", ServerTickMonitor.msptOverSeconds(3));
            o.addProperty("tps", ServerTickMonitor.tps(3));
            o.addProperty("maxTick", ServerTickMonitor.maxTickMs(3));
            o.addProperty("analysis", ServerLagDetector.isActive() && !ServerLagDetector.isNormalSampleRunning()
                    ? ServerLagDetector.remainingSeconds() : -1);
        }
        return o;
    }

    // ------------------------------------------------------------------ Übersicht

    private static JsonObject overview(GuiServer.Access a) {
        View v = new View("overview", L.tr("ticksleuth.gui.tab.overview")).flag("admin", a.admin()).refresh(1);
        v.h("Server");
        if (a.live() && ServerTickMonitor.running()) {
            double mspt = ServerTickMonitor.msptOverSeconds(5);
            double tps = ServerTickMonitor.tps(5);
            List<String[]> rows = new ArrayList<>();
            rows.add(row("MSPT (5 s)", f1(mspt) + " ms", msptColor(mspt)));
            rows.add(row("TPS (5 s)", f1(tps), tpsColor(tps)));
            rows.add(row(L.tr("ticksleuth.cmd.status.longest"), L.num(ServerTickMonitor.maxTickMs(60), 0) + " ms", View.GRAY));
            if (a.admin()) {
                rows.add(row(L.tr("ticksleuth.gui.normal_mspt"), ServerLagDetector.BASELINE.isLearned() ? f1(ServerLagDetector.BASELINE.mean()) + " ms"
                        : L.tr("ticksleuth.gui.learning"), View.GRAY));
                boolean running = ServerLagDetector.isActive() && !ServerLagDetector.isNormalSampleRunning();
                rows.add(row(L.tr("ticksleuth.gui.status"), running ? L.tr("ticksleuth.gui.status.running", ServerLagDetector.remainingSeconds(),
                        ServerLagDetector.currentTrigger()) : L.tr("ticksleuth.gui.status.monitor"), running ? View.AQUA : View.GREEN));
            }
            v.kv(rows);
        } else if (!a.live()) {
            v.note(L.tr("ticksleuth.gui.stats_admin_only"));
        } else if (a.admin()) {
            // Teil B2: Monitor in manual/off – keine Live-Werte
            v.p(de.ticksleuth.command.MonitorModeCommand.modeLine(), View.WHITE);
            v.note(de.ticksleuth.command.MonitorModeCommand.runningLine());
        }
        if (!a.admin()) {
            return v.build();
        }
        boolean running = ServerLagDetector.isActive() && !ServerLagDetector.isNormalSampleRunning();
        v.buttons(running ? View.cmd(L.tr("ticksleuth.gui.btn.stop"), "ticksleuth stop") : View.cmd(L.tr("ticksleuth.gui.btn.start", 30), "ticksleuth start 30"),
                running ? null : View.cmd(L.tr("ticksleuth.gui.btn.start", 60), "ticksleuth start 60"));
        LagEvent e = latest("Server");
        if (e == null) {
            v.note(L.tr("ticksleuth.gui.no_server_analysis"));
            return v.build();
        }
        Assessment as = e.assessment();
        v.h(L.tr("ticksleuth.gui.latest", eventTitle(e)));
        v.p(as.health() < 0 ? L.tr("ticksleuth.gui.health_not_rated") : L.tr("ticksleuth.gui.health", as.health()),
                as.health() < 0 ? View.GRAY : healthColor(as.health()));
        v.note(String.join(" · ", as.healthNotes().stream().limit(3).toList()));
        v.p(LagNotifier.details(e), View.GRAY);
        v.p(L.tr("ticksleuth.cmd.report.lag_types", String.join(" · ", as.lagTypes().stream().map(Assessment.LagShare::label).toList())), View.GOLD);
        int n = 0;
        for (Assessment.Problem p : as.problems()) {
            if (++n > 3) {
                break;
            }
            v.problem(p, n, true, p.share() >= 0.005 ? pct(p.share()) : null);
        }
        if (as.problems().isEmpty()) {
            v.p(L.tr("ticksleuth.cmd.report.no_problems"), View.GREEN);
        }
        String base = e.reportFile().replace(".json", "");
        v.buttons(View.open(L.tr("ticksleuth.gui.btn.all_problems"), "problems", null), View.tooltip(View.cmd(L.tr("ticksleuth.gui.btn.html"),
                "ticksleuth export " + base), L.tr("ticksleuth.gui.btn.html.tip")));
        return v.build();
    }

    // ------------------------------------------------------------------ Probleme

    private static JsonObject problems(GuiServer.Access a) {
        View v = new View("problems", L.tr("ticksleuth.gui.tab.problems_long")).flag("admin", true).refresh(5);
        LagEvent e = latest("Server");
        if (e == null) {
            return v.note(L.tr("ticksleuth.gui.no_server_analysis_short")).build();
        }
        v.h(L.tr("ticksleuth.gui.server_dash", eventTitle(e)));
        int n = 0;
        for (Assessment.Problem p : e.assessment().problems()) {
            v.problem(p, ++n, a.admin(), p.share() >= 0.005 ? pct(p.share()) : null);
        }
        if (n == 0) {
            v.p(L.tr("ticksleuth.cmd.report.no_problems"), View.GREEN);
        }
        return v.build();
    }

    // ------------------------------------------------------------------ Mods

    private static JsonObject mods() {
        View v = new View("mods", L.tr("ticksleuth.gui.tab.mods")).flag("admin", true).refresh(5);
        LagEvent e = latest("Server");
        if (e == null || e.profile() == null) {
            return v.note(L.tr("ticksleuth.gui.no_mod_costs")).build();
        }
        v.h(L.tr("ticksleuth.gui.server_dash", eventTitle(e)));
        v.note(L.tr("ticksleuth.gui.mods.note"));
        View.Table t = new View.Table("mods").search(true).sort(2, true)
                .col(L.tr("ticksleuth.gui.col.light"), 2, 5, false).col("Mod", 5, 9, false).col("ms/" + L.tr("ticksleuth.unit.tick"), 2, 8, true)
                .col(L.tr("ticksleuth.gui.col.share"), 2, 7, true).col(L.tr("ticksleuth.gui.col.kind"), 3, 4, false)
                .col(L.tr("ticksleuth.gui.col.instances"), 2, 2, true).col(L.tr("ticksleuth.gui.col.confidence"), 3, 1, false);
        for (Assessment.ModRating r : e.assessment().ratings()) {
            t.row(List.of(r.light().displayName(), r.modName(), f2(r.msPerTick()), pct(r.share()), r.kind().displayName(),
                            r.instances() > 0 ? L.num(r.instances(), 0) : "–", r.confidence().displayName()),
                    List.of(String.valueOf(2 - r.light().ordinal()), r.modName(), String.valueOf(r.msPerTick()), String.valueOf(r.share()),
                            r.kind().displayName(), String.valueOf(r.instances()), r.confidence().displayName()),
                    View.lightColor(r.light()), new String[]{"mods", r.modId()}, r.summary());
        }
        v.add(t.build());
        return v.build();
    }

    private static JsonObject modDetail(String modId) {
        View v = new View("mods", L.tr("ticksleuth.gui.mod_details")).flag("admin", true).refresh(0);
        v.buttons(View.act(L.tr("ticksleuth.gui.btn.back"), "back", null));
        LagEvent e = latest("Server");
        ProfileResult p = e != null ? e.profile() : null;
        ModCost m = p != null ? p.mod(modId) : null;
        if (m == null) {
            return v.note(L.tr("ticksleuth.cmd.mod.unknown", modId)).build();
        }
        Assessment.ModRating r = null;
        for (Assessment.ModRating x : e.assessment().ratings()) {
            if (x.modId().equals(modId)) {
                r = x;
            }
        }
        v.h(m.mod().displayName() + " (" + modId + ")");
        List<String[]> rows = new ArrayList<>();
        if (r != null) {
            v.p(r.summary(), View.lightColor(r.light()));
            rows.add(row(L.tr("ticksleuth.gui.col.light"), r.light().displayName(), View.lightColor(r.light())));
            rows.add(row(L.tr("ticksleuth.gui.col.kind"), r.kind().displayName() + " – " + r.kind().explanation(), View.WHITE));
            rows.add(row(L.tr("ticksleuth.gui.col.confidence"), r.confidence().displayName() + " – " + r.confidence().explanation(), View.GRAY));
        }
        rows.add(row(L.tr("ticksleuth.gui.md.caused"), L.tr("ticksleuth.gui.md.caused_value", f2(m.bestMs()), pct(m.bestShare())), View.WHITE));
        rows.add(row(L.tr("ticksleuth.gui.md.instr"), L.tr("ticksleuth.gui.md.instr_value", f2(m.msPerTick()), m.typeCount()), View.GRAY));
        if (m.hasSampler()) {
            rows.add(row(L.tr("ticksleuth.gui.md.own"), L.tr("ticksleuth.gui.md.ms", f2(m.samplerSelfMs())), View.GRAY));
            rows.add(row(L.tr("ticksleuth.gui.md.total"), L.tr("ticksleuth.gui.md.total_value", f2(m.samplerTotalMs())), View.GRAY));
            if (m.samplerViaMixinMs() >= 0.01) {
                rows.add(row(L.tr("ticksleuth.gui.md.mixin"), L.tr("ticksleuth.gui.md.mixin_value", f2(m.samplerViaMixinMs())), View.GOLD));
            }
            if (m.samplerWrappedMs() >= 0.01) {
                rows.add(row(L.tr("ticksleuth.gui.md.wrapped"), L.tr("ticksleuth.gui.md.wrapped_value", f2(m.samplerWrappedMs())), View.GRAY));
            }
        }
        if (!Double.isNaN(m.normalBestMs())) {
            rows.add(row(L.tr("ticksleuth.gui.md.normal"), L.tr("ticksleuth.gui.md.ms", f2(m.normalBestMs())), View.GRAY));
        }
        v.kv(rows);
        List<TypeCost> types = p.types().stream().filter(t -> t.mod().id().equals(modId)).limit(8).toList();
        if (!types.isEmpty()) {
            v.h(L.tr("ticksleuth.cmd.world.hs_types"), View.WHITE);
            for (TypeCost t : types) {
                v.bullet(L.tr("ticksleuth.gui.md.type", t.id(), t.category().displayName(), t.msPerTick(), t.instancesPerTick(), t.microsPerCall()), View.WHITE);
            }
        }
        if (!m.topMethods().isEmpty()) {
            v.h(L.tr("ticksleuth.cmd.mod.top_methods"), View.WHITE);
            for (var mc : m.topMethods()) {
                v.bullet(mc.method() + ": " + L.tr("ticksleuth.gui.md.ms", f2(mc.ms())) + (mc.mixinFrom() != null ? L.tr("ticksleuth.gui.md.mixin_of", mc.mixinFrom()) : ""),
                        mc.mixinFrom() != null ? View.GOLD : View.WHITE);
            }
        }
        List<String> mixinTargets = new ArrayList<>();
        for (TypeCost t : p.types()) {
            if (t.mixinMods().stream().anyMatch(k -> k.id().equals(modId))) {
                mixinTargets.add(t.id());
            }
        }
        if (!mixinTargets.isEmpty()) {
            v.h("Mixins", View.WHITE);
            v.p(L.tr("ticksleuth.gui.md.mixin_targets", String.join(", ", mixinTargets.stream().limit(8).toList())), View.GOLD);
        }
        v.h(L.tr("ticksleuth.gui.md.config"), View.WHITE);
        ModConfigFinder.Result cfg = ModConfigFinder.find(modId, ModConfigFinder.Purpose.TICK);
        v.p(ModConfigFinder.advice(m.mod().displayName(), cfg, L.tr("ticksleuth.gui.md.config_what"), L.tr("ticksleuth.gui.md.config_try")),
                cfg.found() ? View.YELLOW : View.GRAY);
        v.buttons(View.tooltip(View.cmd(L.tr("ticksleuth.gui.btn.author_report"), "ticksleuth export mod " + modId + " create"),
                L.tr("ticksleuth.gui.btn.author_report.tip")), View.cmd(L.tr("ticksleuth.gui.btn.in_chat"), "ticksleuth mod " + modId));
        return v.build();
    }

    // ------------------------------------------------------------------ Hotspots

    private static JsonObject hotspots(GuiServer.Access a) {
        View v = new View("hotspots", L.tr("ticksleuth.gui.tab.hotspots")).flag("admin", true).refresh(5);
        LagEvent e = latest("Server");
        WorldAnalysis w = e != null && e.profile() != null ? e.profile().world() : null;
        if (w == null) {
            return v.note(L.tr("ticksleuth.gui.no_location_data")).build();
        }
        v.h(L.tr("ticksleuth.gui.server_dash", eventTitle(e)));
        if (w.hotspots().isEmpty()) {
            return v.p(L.tr("ticksleuth.gui.no_hotspots"), View.GREEN).build();
        }
        int n = 0;
        for (WorldAnalysis.Hotspot h : w.hotspots()) {
            n++;
            String title = (h.patternText() != null ? h.patternText() : h.mainType()) + " – " + L.tr("ticksleuth.cmd.world.ms_share",
                    f2(h.msPerTick()), pct(h.share()));
            v.p(n + ". " + title, h.share() >= 0.15 ? View.RED : h.share() >= 0.05 ? View.GOLD : View.WHITE);
            List<String[]> rows = new ArrayList<>();
            rows.add(row(L.tr("ticksleuth.gui.hs.where"), (h.dimension().equals("minecraft:overworld") ? L.tr("ticksleuth.gui.hs.where_value", h.x(), h.y(), h.z(), h.chunks())
                    : L.tr("ticksleuth.gui.hs.where_dim", h.x(), h.y(), h.z(), h.dimension(), h.chunks())), View.WHITE));
            rows.add(row(L.tr("ticksleuth.gui.hs.top_type"), h.mainType() + " (" + h.mainMod() + ")" + (h.mainInstances() > 0
                    ? L.tr("ticksleuth.gui.hs.top_type_count", h.mainInstances(), h.microsPerInstance()) : ""), View.WHITE));
            if (h.verdictKind() != null) {
                rows.add(row(L.tr("ticksleuth.gui.hs.verdict"), h.verdictLabel(), View.GOLD));
            }
            if (h.nearestPlayer() != null) {
                rows.add(row(L.tr("ticksleuth.gui.hs.nearest"), L.tr("ticksleuth.gui.hs.nearest_value", h.nearestPlayer(), h.nearestDistance()), View.GRAY));
            }
            if (!h.holders().isEmpty()) {
                rows.add(row(L.tr("ticksleuth.gui.hs.holders"), de.ticksleuth.i18n.Txt.join(", ", h.holders()).get(), View.GRAY));
            }
            if (!h.topTypes().isEmpty()) {
                rows.add(row(L.tr("ticksleuth.gui.hs.types"), de.ticksleuth.i18n.Txt.join(", ", h.topTypes().stream().limit(4).toList()).get(), View.GRAY));
            }
            v.kv(rows);
            v.buttons(View.teleport(h.dimension(), h.x(), h.y(), h.z()), View.highlight(h.dimension(), h.x(), h.y(), h.z()));
        }
        return v.build();
    }

    // ------------------------------------------------------------------ Mobs

    private static JsonObject mobs() {
        View v = new View("mobs", L.tr("ticksleuth.gui.tab.mobs")).flag("admin", true).refresh(3);
        v.buttons(View.tooltip(View.cmd(L.tr("ticksleuth.gui.mob.btn.look"), "ticksleuth mob"), L.tr("ticksleuth.gui.mob.btn.look.tip")),
                View.tooltip(View.cmd(L.tr("ticksleuth.gui.mob.btn.radius"), "ticksleuth mob at ~ ~ ~ 16"), L.tr("ticksleuth.gui.mob.btn.radius.tip")));
        MobReport r = MobAnalyzer.last();
        if (r == null) {
            return v.note(L.tr("ticksleuth.gui.mob.none")).build();
        }
        v.h(L.tr("ticksleuth.gui.mob.latest", r.time()));
        v.p(r.description(), View.WHITE);
        v.kv(List.of(row(L.tr("ticksleuth.gui.tab.mobs"), r.mobCount() + " (" + String.join(", ", r.types().entrySet().stream().limit(4)
                        .map(en -> en.getValue() + "× " + en.getKey()).toList()) + ")", View.WHITE),
                row(L.tr("ticksleuth.gui.mob.cost"), L.tr("ticksleuth.gui.mob.cost_value", r.msPerTick(), r.avgMicrosPerMob()), View.WHITE),
                row(L.tr("ticksleuth.gui.mob.place"), r.x() + " " + r.y() + " " + r.z() + (r.dimension().equals("minecraft:overworld") ? ""
                        : " " + L.tr("ticksleuth.gui.in_dim", r.dimension())), View.GRAY)));
        if (!r.findings().isEmpty()) {
            v.h(L.tr("ticksleuth.gui.mob.findings"), View.WHITE);
            for (MobReport.Finding f : r.findings()) {
                int color = "CRITICAL".equals(f.severity()) ? View.RED : View.GOLD;
                v.p(f.title(), color);
                v.p(f.text(), View.WHITE);
                for (String act : f.actions()) {
                    v.bullet(act, View.YELLOW);
                }
                if (f.entityId() >= 0) {
                    v.buttons(View.cmd(L.tr("ticksleuth.gui.btn.highlight"), "ticksleuth mob highlight " + f.entityId()),
                            View.teleport(r.dimension(), f.x(), f.y(), f.z()));
                } else if (f.x() != 0 || f.z() != 0) {
                    v.buttons(View.highlight(r.dimension(), f.x(), f.y(), f.z()), View.teleport(r.dimension(), f.x(), f.y(), f.z()));
                }
            }
        }
        if (!r.parts().isEmpty()) {
            v.h(L.tr("ticksleuth.gui.mob.parts"), View.WHITE);
            r.parts().stream().limit(6).forEach(pt -> v.bullet(L.tr("ticksleuth.gui.mob.part", pt.label(), pct(pt.share()), pt.msPerTick()), View.WHITE));
        }
        if (!r.mods().isEmpty()) {
            v.h(L.tr("ticksleuth.gui.mob.mods"), View.WHITE);
            r.mods().stream().limit(5).forEach(ms -> v.bullet(L.tr("ticksleuth.gui.mob.mod", ms.mod(), pct(ms.causedShare()))
                    + (ms.configAdvice() != null ? " – " + ms.configAdvice() : ""), View.WHITE));
        }
        if (r.poi() != null) {
            MobReport.Poi poi = r.poi();
            v.note(L.tr("ticksleuth.gui.mob.poi", poi.beds(), poi.freeBeds(), poi.jobSites(), poi.freeJobSites(), poi.bells()));
        }
        return v.build();
    }

    // ------------------------------------------------------------------ Dimensionen

    private static JsonObject dims() {
        View v = new View("dims", L.tr("ticksleuth.gui.tab.dims")).flag("admin", true).refresh(5);
        LagEvent e = latest("Server");
        WorldAnalysis w = e != null && e.profile() != null ? e.profile().world() : null;
        if (w == null) {
            return v.note(L.tr("ticksleuth.gui.no_dim_data")).build();
        }
        v.h(L.tr("ticksleuth.gui.server_dash", eventTitle(e)));
        v.note(L.tr("ticksleuth.gui.dims.total", w.dimensionsTotalMs(), w.emptyDimensionsMs()));
        View.Table t = new View.Table("dims").search(true).sort(1, true)
                .col("Dimension", 5, 9, false).col("ms/" + L.tr("ticksleuth.unit.tick"), 2, 8, true).col(L.tr("ticksleuth.gui.col.players"), 2, 5, true)
                .col(L.tr("ticksleuth.gui.col.ticking"), 2, 6, true).col(L.tr("ticksleuth.gui.col.forced"), 2, 4, true)
                .col(L.tr("ticksleuth.gui.col.verdict"), 4, 3, false);
        for (WorldAnalysis.DimensionCost d : w.dimensions()) {
            StringBuilder tip = new StringBuilder();
            tip.append(L.tr("ticksleuth.gui.dims.tip", d.vanillaMs(), d.preHandlersMs(), d.postHandlersMs(), d.loadedChunks(), d.entities(),
                    d.blockEntityTickers()));
            for (WorldAnalysis.Rec rec : d.recommendations()) {
                tip.append("\n➜ ").append(rec.text().get());
            }
            String verdict = d.verdict().get();
            t.row(List.of(d.id(), f2(d.msPerTick()), String.valueOf(d.players()), String.valueOf(d.tickingChunks()),
                            String.valueOf(d.forcedChunks()), verdict),
                    List.of(d.id(), String.valueOf(d.msPerTick()), String.valueOf(d.players()), String.valueOf(d.tickingChunks()),
                            String.valueOf(d.forcedChunks()), verdict),
                    d.msPerTick() >= 1 ? View.GOLD : View.WHITE, null, tip.toString());
        }
        v.add(t.build());
        // Empfehlungen der teuersten Dimensionen
        int n = 0;
        for (WorldAnalysis.DimensionCost d : w.dimensions()) {
            if (d.recommendations().isEmpty() || ++n > 3) {
                continue;
            }
            v.p(d.id() + ": " + d.verdict().get(), View.WHITE);
            d.recommendations().forEach(rec -> v.bullet(rec.text().get(), View.YELLOW));
        }
        v.h(L.tr("ticksleuth.gui.dims.sources"));
        if (w.sources().isEmpty()) {
            v.p(L.tr("ticksleuth.gui.dims.no_sources"), View.GREEN);
        }
        for (WorldAnalysis.SourceCost s : w.sources()) {
            v.p(s.label().get() + (s.modName() != null ? " (" + s.modName() + ")" : "")
                            + L.tr("ticksleuth.gui.dims.source_line", s.tickets(), s.tickingChunks(), s.chunkCostMs()),
                    s.chunkCostMs() >= 0.5 ? View.GOLD : View.WHITE);
            if (!s.dimensions().isEmpty()) {
                v.note("   " + L.tr("ticksleuth.gui.in_dim", String.join(", ", s.dimensions().stream().limit(4).toList()))
                        + (s.examples().isEmpty() ? "" : L.tr("ticksleuth.dim.rec.example", String.join(", ", s.examples().stream().limit(2).toList()))));
            }
        }
        v.note(L.tr("ticksleuth.gui.dims.live"));
        return v.build();
    }

    // ------------------------------------------------------------------ Weltgenerierung

    private static JsonObject worldgen() {
        View v = new View("worldgen", L.tr("ticksleuth.gui.tab.worldgen")).flag("admin", true).refresh(5);
        LagEvent e = latest("Server");
        WorldAnalysis w = e != null && e.profile() != null ? e.profile().world() : null;
        WorldAnalysis.WorldgenResult g = w != null ? w.worldgen() : null;
        if (g == null) {
            return v.note(L.tr("ticksleuth.gui.wg.none")).build();
        }
        v.h(L.tr("ticksleuth.gui.server_dash", eventTitle(e)));
        v.note(L.tr("ticksleuth.gui.wg.note", g.seconds()));
        if (w.suggestedType() != null) {
            v.p(w.suggestedReason().get(), View.GOLD);
        }
        worldgenTable(v, L.tr("ticksleuth.gui.wg.features"), "wgf", g.features());
        worldgenTable(v, L.tr("ticksleuth.cmd.system.wg_place"), "wgp", g.structurePlace());
        worldgenTable(v, L.tr("ticksleuth.gui.wg.plan"), "wgs", g.structureStart());
        List<String[]> io = new ArrayList<>();
        if (g.chunkSave() != null && g.chunkSave().calls() > 0) {
            io.add(row(L.tr("ticksleuth.worldgen.chunk_save"), L.tr("ticksleuth.gui.wg.nbt", g.chunkSave().calls(),
                    g.chunkSave().totalMs(), g.chunkSave().serverMs()), View.WHITE));
        }
        if (g.chunkLoad() != null && g.chunkLoad().calls() > 0) {
            io.add(row(L.tr("ticksleuth.worldgen.chunk_load"), L.tr("ticksleuth.gui.wg.nbt", g.chunkLoad().calls(),
                    g.chunkLoad().totalMs(), g.chunkLoad().serverMs()), View.WHITE));
        }
        if (!io.isEmpty()) {
            v.h(L.tr("ticksleuth.gui.wg.chunk_data"), View.WHITE);
            v.kv(io);
        }
        if (!g.samplerWorldgen().isEmpty()) {
            v.h(L.tr("ticksleuth.gui.wg.mods"), View.WHITE);
            g.samplerWorldgen().entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(8)
                    .forEach(en -> v.bullet(de.ticksleuth.i18n.Labels.bucket(en.getKey()) + ": " + L.num(en.getValue(), 0) + " ms", View.WHITE));
        }
        return v.build();
    }

    private static void worldgenTable(View v, String title, String id, List<WorldAnalysis.WorldgenCost> list) {
        if (list == null || list.isEmpty()) {
            return;
        }
        v.h(title, View.WHITE);
        View.Table t = new View.Table(id).sort(2, true).col("ID", 6, 9, false).col("Mod", 3, 5, false).col(L.tr("ticksleuth.gui.col.ms_total"), 2, 8, true)
                .col(L.tr("ticksleuth.group.server"), 2, 6, true).col(L.tr("ticksleuth.gui.col.calls"), 2, 3, true).col(L.tr("ticksleuth.gui.col.avg_ms"), 2, 4, true);
        for (WorldAnalysis.WorldgenCost c : list.stream().limit(25).toList()) {
            t.row(List.of(c.id(), c.modName(), L.num(c.totalMs(), 0), L.num(c.serverMs(), 0), String.valueOf(c.calls()), f2(c.avgMs())),
                    List.of(c.id(), c.modName(), String.valueOf(c.totalMs()), String.valueOf(c.serverMs()), String.valueOf(c.calls()),
                            String.valueOf(c.avgMs())), c.serverMs() >= 100 ? View.GOLD : View.WHITE, null,
                    L.tr("ticksleuth.gui.wg.longest", c.maxMs()) + (c.foreignMs() >= 1 && c.foreignMod() != null
                            ? " · " + L.tr("ticksleuth.gui.wg.foreign", c.foreignMs(), c.foreignMod()) : ""));
        }
        v.add(t.build());
    }

    // ------------------------------------------------------------------ Verlauf

    private static JsonObject history(GuiServer.Access a) {
        View v = new View("history", L.tr("ticksleuth.gui.tab.history")).flag("admin", a.admin()).refresh(2);
        if (!a.live() || !ServerTickMonitor.running()) {
            if (!a.live()) {
                v.note(L.tr("ticksleuth.gui.history.admin_only"));
            }
            return v.build();
        }
        int seconds = Math.min(600, ServerTickMonitor.recordedSeconds());
        ServerTickMonitor.ServerTimeline tl = ServerTickMonitor.timeline(seconds);
        int[] avg = new int[tl.avgMsptMicros().length];
        int spike = TickSleuthConfig.get(TickSleuthConfig.SPIKE_THRESHOLD_MS);
        List<Object[]> marks = new ArrayList<>();
        for (int i = 0; i < avg.length; i++) {
            avg[i] = Math.round(tl.avgMsptMicros()[i] / 1000f);
            if (tl.maxTickMicros()[i] / 1000 >= spike) {
                marks.add(new Object[]{i, 1, View.RED, L.tr("ticksleuth.gui.history.spike", tl.maxTickMicros()[i] / 1000)});
            }
        }
        if (a.admin()) {
            long nowSec = Instant.now().getEpochSecond();
            for (LagEvent e : LagHistory.latest(50)) {
                if (!"Server".equals(e.side())) {
                    continue;
                }
                int start = (int) (avg.length - (nowSec - e.start().getEpochSecond()));
                if (start + e.durationSeconds() < 0) {
                    continue;
                }
                marks.add(new Object[]{Math.max(0, start), Math.max(1, e.durationSeconds()), e.manual() ? View.AQUA : View.GOLD,
                        L.tr(e.manual() ? "ticksleuth.gui.history.manual" : "ticksleuth.gui.history.lag", L.dateTimeShort(e.start()), e.type().displayName())});
            }
        }
        double mspt = ServerTickMonitor.msptOverSeconds(5);
        v.p(L.tr("ticksleuth.gui.history.title", Math.max(1, seconds / 60), mspt, ServerTickMonitor.tps(5)), View.WHITE);
        v.add(View.graph("MSPT", avg, "ms", 50, false, 40, 50, marks));
        v.note(L.tr("ticksleuth.gui.history.note"));
        return v.build();
    }

    // ------------------------------------------------------------------ Vergleich

    private static JsonObject compare() {
        View v = new View("compare", L.tr("ticksleuth.gui.tab.compare")).flag("admin", true).refresh(3);
        v.note(L.tr("ticksleuth.gui.compare.note"));
        v.add(compareSelection());
        View.Table t = new View.Table("reports").search(true).col(L.tr("ticksleuth.gui.col.report"), 6, 9, false).col(L.tr("ticksleuth.gui.col.kind"), 3, 5, false);
        List<Path> files = new ArrayList<>(ReportFiles.list("lag_", "normal_"));
        for (Path p : files.stream().limit(40).toList()) {
            String name = p.getFileName().toString().replace(".json", "");
            String kind = L.tr(name.startsWith("normal_") ? "ticksleuth.kind_of.normal" : name.contains("_client_") ? "ticksleuth.side.client" : "ticksleuth.side.server");
            t.row(List.of(reportLabel(name), kind), List.of(name, kind), name.startsWith("normal_") ? View.GREEN : View.WHITE, null,
                    "config/ticksleuth/reports/" + name + ".json");
            t.rowButtons(View.act(L.tr("ticksleuth.gui.compare.before"), "compareA", name), View.act(L.tr("ticksleuth.gui.compare.after"), "compareB", name));
        }
        v.add(t.build());
        var last = ExportCommands.lastCompare();
        if (last != null) {
            JsonObject c = last.json();
            v.h(L.tr("ticksleuth.gui.compare.latest"));
            JsonObject a = c.getAsJsonObject("a");
            JsonObject b = c.getAsJsonObject("b");
            v.note(L.tr("ticksleuth.gui.compare.ab", str(a, "kindName") + " " + str(a, "start") + (a.has("clock") ? L.tr("ticksleuth.gui.compare.clock", str(a, "clock")) : ""),
                    str(b, "kindName") + " " + str(b, "start") + (b.has("clock") ? L.tr("ticksleuth.gui.compare.clock", str(b, "clock")) : "")));
            v.p(str(c, "verdict"), View.WHITE);
            for (JsonElement w : c.getAsJsonArray("warnings")) {
                v.p("⚠ " + w.getAsString(), View.GOLD);
            }
            int n = 0;
            for (JsonElement el : c.getAsJsonArray("mods")) {
                JsonObject m = el.getAsJsonObject();
                if ("same".equals(str(m, "status")) || ++n > 8) {
                    continue;
                }
                v.bullet(de.ticksleuth.report.ReportCompare.statusLabel(str(m, "status")) + " " + str(m, "name") + " " + f2(m.get("a").getAsDouble())
                        + " → " + f2(m.get("b").getAsDouble()) + " ms", "better".equals(str(m, "status")) || "gone".equals(str(m, "status")) ? View.GREEN : View.RED);
            }
            n = 0;
            for (JsonElement el : c.getAsJsonArray("hotspots")) {
                JsonObject h = el.getAsJsonObject();
                if (++n > 5) {
                    break;
                }
                v.bullet("Hotspot " + str(h, "label") + " " + f2(h.get("a").getAsDouble()) + " → " + f2(h.get("b").getAsDouble()) + " ms ("
                        + de.ticksleuth.report.ReportCompare.statusLabel(str(h, "status")) + ")", "better".equals(str(h, "status")) ? View.GREEN : View.WHITE);
            }
        }
        return v.build();
    }

    /** "lag_2026-11-26_17-02-38_server_server_tick" → "26.11. 17:02:38 Lag (server tick)". */
    static String reportLabel(String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^(lag|normal)_(\\d{4})-(\\d{2})-(\\d{2})_(\\d{2})-(\\d{2})-(\\d{2})_?(.*)$").matcher(name);
        if (!m.matches()) {
            return name;
        }
        String rest = m.group(8).replaceFirst("^(server|client)_?", "").replace('_', ' ');
        return m.group(4) + "." + m.group(3) + ". " + m.group(5) + ":" + m.group(6) + ":" + m.group(7) + (m.group(1).equals("normal")
                ? " " + L.tr("ticksleuth.gui.report.normal") : " Lag" + (rest.isEmpty() ? "" : " (" + rest + ")"));
    }

    /** Platzhalter-Block: der Client trägt die gewählten Berichte ein und baut daraus /ticksleuth compare. */
    private static JsonObject compareSelection() {
        JsonObject o = new JsonObject();
        o.addProperty("t", "cmpsel");
        return o;
    }

    private static String str(JsonObject o, String k) {
        return o != null && o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }

    // ------------------------------------------------------------------ System

    private static JsonObject system(ServerPlayer player) {
        View v = new View("system", L.tr("ticksleuth.gui.tab.system")).flag("admin", true).refresh(5);
        StaticEnvironment env = EnvironmentService.staticEnvironment();
        if (env == null) {
            de.ticksleuth.monitor.MonitorControl.startupWork(); // Modus off: Erkennung erst bei Bedarf
        }
        if (env == null) {
            return v.note(L.tr("ticksleuth.cmd.system.detecting")).build();
        }
        RuntimeSnapshot rt = EnvironmentService.runtime();
        WorldSnapshot world = WorldDetector.capture(player.server);
        List<EnvironmentWarning> warnings = EnvironmentChecks.run(env, rt, world, ClientSnapshot.current());
        v.h("Server");
        List<String[]> rows = new ArrayList<>();
        rows.add(row(L.tr("ticksleuth.cmd.system.versions"), "Minecraft " + env.minecraftVersion() + " · NeoForge " + env.neoForgeVersion() + " · TickSleuth " + env.ticksleuthVersion(), View.WHITE));
        rows.add(row("Java", env.javaVersion() + " (" + env.javaVendor() + ") · GC " + env.gcDisplayName(), View.WHITE));
        rows.add(row(L.tr("ticksleuth.gui.sys.jvm_args"), String.join(" ", env.relevantJvmArguments()), View.GRAY));
        rows.add(row(L.tr("ticksleuth.cmd.system.os"), env.osName(), View.WHITE));
        rows.add(row("CPU", env.cpuModel() + " (" + env.cpuThreadsText() + ")", View.WHITE));
        rows.add(row(L.tr("ticksleuth.cmd.system.cpu_load"), L.tr("ticksleuth.cmd.system.cpu_load_value", L.pct(rt.processCpuLoad()), L.pct(rt.systemCpuLoad())), View.WHITE));
        if (rt.totalRamBytes() > 0) {
            rows.add(row(L.tr("ticksleuth.cmd.system.ram"), L.tr("ticksleuth.cmd.system.ram_value", EnvironmentChecks.gb(rt.totalRamBytes() - rt.availableRamBytes()),
                    EnvironmentChecks.gb(rt.totalRamBytes()), EnvironmentChecks.gb(rt.availableRamBytes())), View.WHITE));
        }
        rows.add(row(L.tr("ticksleuth.cmd.system.heap"), L.tr("ticksleuth.cmd.system.heap_value", EnvironmentChecks.gb(rt.heapUsedBytes()),
                EnvironmentChecks.gb(rt.heapMaxBytes()), EnvironmentChecks.recommendedHeapGb(env.mods().size())), View.WHITE));
        List<String> perf = EnvironmentChecks.installedPerformanceMods(env);
        rows.add(row(L.tr("ticksleuth.cmd.system.mods"), L.tr("ticksleuth.cmd.system.mods_value", env.mods().size(),
                perf.isEmpty() ? L.tr("ticksleuth.cmd.system.none") : String.join(", ", perf)), View.WHITE));
        rows.add(row(L.tr("ticksleuth.gui.sys.world"), L.tr("ticksleuth.cmd.system.server_value", L.tr(world.dedicated() ? "ticksleuth.cmd.system.dedicated"
                : world.published() ? "ticksleuth.cmd.system.lan" : "ticksleuth.cmd.system.singleplayer"), world.playerCount(), world.maxPlayers(),
                world.viewDistance(), world.simulationDistance()), View.WHITE));
        v.kv(rows);
        v.h(L.tr("ticksleuth.gui.sys.checks"), warnings.isEmpty() ? View.GREEN : View.GOLD);
        if (warnings.isEmpty()) {
            v.p(L.tr("ticksleuth.cmd.system.no_warnings"), View.GREEN);
        }
        for (EnvironmentWarning w : warnings) {
            v.p("[" + w.severity().label() + "] " + w.message().get(), switch (w.severity()) {
                case CRITICAL -> View.RED;
                case WARNING -> View.YELLOW;
                case INFO -> View.GRAY;
            });
            if (w.advice() != null) {
                v.bullet(w.advice().get(), View.GRAY);
            }
        }
        v.h(L.tr("ticksleuth.gui.sys.measurements"));
        List<String[]> m = new ArrayList<>();
        m.add(measurement(L.tr("ticksleuth.category.entity"), null, Instrumentation.entityHookSeen));
        m.add(measurement(L.tr("ticksleuth.category.block_entity"), "BlockEntityTickMixin", Instrumentation.blockEntityHookSeen));
        m.add(measurement(L.tr("ticksleuth.category.random_tick"), "BlockStateTickMixin", Instrumentation.randomTickHookSeen));
        m.add(measurement(L.tr("ticksleuth.category.scheduled_tick"), "BlockStateTickMixin", Instrumentation.scheduledTickHookSeen));
        m.add(measurement(L.tr("ticksleuth.category.fluid_tick"), "FluidStateTickMixin", Instrumentation.fluidTickHookSeen));
        m.add(measurement(L.tr("ticksleuth.cmd.system.wg_features"), "PlacedFeatureMixin", WorldgenStats.featureHookSeen));
        m.add(measurement(L.tr("ticksleuth.cmd.system.wg_place"), "StructureStartMixin", WorldgenStats.structurePlaceHookSeen));
        m.add(measurement(L.tr("ticksleuth.cmd.system.wg_plan"), "StructureGenerateMixin", WorldgenStats.structureStartHookSeen));
        m.add(measurement(L.tr("ticksleuth.gui.sys.chunk_io"), "ChunkSerializerMixin", WorldgenStats.chunkSaveHookSeen || WorldgenStats.chunkLoadHookSeen));
        m.add(measurement(L.tr("ticksleuth.gui.sys.mob_diag"), "MobBrainMixin", true));
        v.kv(m);
        v.note(L.tr("ticksleuth.gui.sys.note"));
        return v.build();
    }

    static String[] measurement(String name, String mixin, boolean seen) {
        if (mixin != null) {
            String prop = System.getProperty("ticksleuth.mixin." + mixin);
            if (prop == null) {
                return row(name, L.tr("ticksleuth.cmd.system.mixin_missing"), View.RED);
            }
            if (!prop.equals("active")) {
                return row(name, prop.startsWith("conflict:") ? L.tr("ticksleuth.cmd.system.mixin_conflict", prop.substring(9)) : prop, View.YELLOW);
            }
        }
        return row(name, L.tr(seen ? "ticksleuth.cmd.system.active" : "ticksleuth.cmd.system.active_unseen"), seen ? View.GREEN : View.GRAY);
    }

    // ------------------------------------------------------------------ Einstellungen

    private static JsonObject settings(GuiServer.Access a) {
        View v = new View("settings", L.tr("ticksleuth.gui.tab.settings")).flag("admin", a.admin()).refresh(0);
        if (a.discord()) {
            v.flag("discord", true); // Nicht-Admins erfahren nicht einmal, dass es Discord gibt
        }
        if (!a.admin()) {
            return v.note(L.tr("ticksleuth.gui.settings.admin_only")).build();
        }
        // Teil B2: Modus des Server-Monitors (wie /ticksleuth monitor)
        v.h(L.tr("ticksleuth.gui.monitor_title"));
        List<String> modeIds = new ArrayList<>();
        List<String> modeNames = new ArrayList<>();
        for (de.ticksleuth.monitor.MonitorMode m : de.ticksleuth.monitor.MonitorMode.values()) {
            modeIds.add(m.id);
            modeNames.add(m.displayName());
        }
        v.add(View.setting("server", "monitor.mode", L.tr("ticksleuth.configuration.monitorMode"), "enum",
                de.ticksleuth.monitor.MonitorControl.configured().id, 0, 0, 0, modeIds, modeNames, L.tr("ticksleuth.gui.monitor_help")));
        v.p(de.ticksleuth.command.MonitorModeCommand.modeLine() + " – " + de.ticksleuth.command.MonitorModeCommand.runningLine(), View.GRAY);
        if (de.ticksleuth.monitor.MonitorControl.configured() == de.ticksleuth.monitor.MonitorMode.AUTO) {
            v.buttons(View.cmd(L.tr("ticksleuth.gui.monitor_pause"), "ticksleuth monitor pause 30"));
        }
        String group = null;
        for (GuiSettings.Entry e : GuiSettings.entries().values()) {
            if (e.discord()) {
                continue;
            }
            if (!e.group().equals(group)) {
                group = e.group();
                v.h("Server: " + e.groupLabel());
            }
            v.add(View.setting("server", e.key(), e.label(), e.type(), GuiSettings.current(e), e.min(), e.max(), e.step(), null, null, e.help()));
        }
        // Discord nur für Discord-Berechtigte – andere erfahren nicht einmal, ob ein Webhook eingerichtet ist
        if (a.discord()) {
            v.h("Discord");
            String url = DiscordSecrets.url();
            v.p("Webhook: " + (url == null ? L.tr("ticksleuth.gui.discord.not_set") : L.tr("ticksleuth.gui.discord.set", DiscordSecrets.mask(url))),
                    url == null ? View.GRAY : View.GREEN);
            JsonObject secret = new JsonObject();
            secret.addProperty("t", "secret");
            secret.addProperty("set", url != null);
            v.add(secret);
            v.buttons(url != null ? View.cmd(L.tr("ticksleuth.gui.discord.test"), "ticksleuth share test") : null,
                    url != null ? View.cmd(L.tr("ticksleuth.gui.discord.copy"), "ticksleuth share copy") : null,
                    url != null ? View.cmd(L.tr("ticksleuth.gui.discord.remove"), "ticksleuth share off") : null,
                    View.cmd(L.tr("ticksleuth.gui.discord.help"), "ticksleuth share help"));
            for (GuiSettings.Entry e : GuiSettings.entries().values()) {
                if (e.discord()) {
                    v.add(View.setting("server", e.key(), e.label(), e.type(), GuiSettings.current(e), e.min(), e.max(), e.step(), null, null,
                            e.help()));
                }
            }
        }
        return v.build();
    }

    /** Für Tests und Debugging: Seite als Text (nur Admin-Ansicht). */
    static JsonArray blocks(JsonObject page) {
        return page.getAsJsonArray("blocks");
    }
}
