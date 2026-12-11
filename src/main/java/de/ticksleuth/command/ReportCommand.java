package de.ticksleuth.command;

import de.ticksleuth.i18n.L;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import de.ticksleuth.analysis.Assessment;
import de.ticksleuth.analysis.WorldAnalysis;
import de.ticksleuth.monitor.LagEvent;
import de.ticksleuth.monitor.LagHistory;
import de.ticksleuth.report.LagNotifier;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

import java.util.Locale;

/**
 * /ticksleuth report: Zusammenfassung der letzten bewerteten Analyse – Gesundheitswert, Lag-Arten,
 * Top 5 Probleme mit Empfehlung, Top 5 Mods (Ampel), Top 3 Hotspots, teuerste Dimensionen.
 */
public final class ReportCommand {


    private ReportCommand() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> report() {
        return Commands.literal("report").executes(ctx -> show(ctx.getSource()));
    }

    private static LagEvent latest(String side) {
        for (LagEvent e : LagHistory.latest(50)) {
            if (e.assessment() != null && side.equals(e.side())) {
                return e;
            }
        }
        return null;
    }

    private static int show(CommandSourceStack src) {
        LagEvent e = latest("Server");
        LagEvent client = latest("Client");
        if (e == null && client == null) {
            send(src, Component.literal("[TickSleuth] " + L.tr("ticksleuth.cmd.report.no_data")).withStyle(ChatFormatting.YELLOW));
            return 0;
        }
        if (e != null) {
            showEvent(src, e, true);
        }
        if (client != null) {
            showEvent(src, client, e == null);
        }
        return 1;
    }

    private static void showEvent(CommandSourceStack src, LagEvent e, boolean full) {
        Assessment a = e.assessment();
        ChatFormatting hc = a.health() < 0 ? ChatFormatting.GRAY
                : a.health() >= 75 ? ChatFormatting.GREEN : a.health() >= 50 ? ChatFormatting.GOLD : ChatFormatting.RED;
        send(src, Component.literal(L.tr("ticksleuth.cmd.report.title", MonitorCommands.sideLabel(e.side()), L.dateTime(e.start())))
                .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        String healthHover = L.tr("ticksleuth.cmd.report.deductions") + "\n" + String.join("\n", a.healthNotes()) + "\n\n"
                + L.tr("ticksleuth.cmd.report.thresholds", a.thresholds());
        send(src, Component.literal(L.tr("ticksleuth.cmd.report.health")).withStyle(ChatFormatting.GRAY)
                .append(Component.literal(a.health() < 0 ? L.tr("ticksleuth.cmd.report.not_rated") : a.health() + "/100").withStyle(hc, ChatFormatting.BOLD))
                .append(Component.literal("  " + String.join(" · ", a.healthNotes().stream().limit(3).toList())).withStyle(ChatFormatting.GRAY))
                .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        Component.literal(healthHover)))));
        send(src, Component.literal(LagNotifier.details(e)).withStyle(ChatFormatting.DARK_GRAY));
        StringBuilder types = new StringBuilder();
        for (Assessment.LagShare l : a.lagTypes()) {
            types.append(types.length() > 0 ? " · " : "").append(l.label());
        }
        send(src, Component.literal(L.tr("ticksleuth.cmd.report.lag_types", types)).withStyle(ChatFormatting.GOLD)
                .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(String.join("\n",
                        a.lagTypes().stream().map(l -> l.displayName() + ": " + l.reason()).toList()))))));

        // Probleme
        send(src, Component.literal(L.tr("ticksleuth.cmd.report.problems")).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD));
        if (a.problems().isEmpty()) {
            send(src, Component.literal(" " + L.tr("ticksleuth.cmd.report.no_problems")).withStyle(ChatFormatting.GREEN));
        }
        int n = 0;
        for (Assessment.Problem p : a.problems()) {
            if (++n > 5) {
                break;
            }
            send(src, problemLine(src, n, p));
            if (!p.actions().isEmpty()) {
                send(src, Component.literal("    ➜ " + p.actions().get(0)).withStyle(ChatFormatting.YELLOW));
            }
        }

        // Mods
        send(src, Component.literal(L.tr("ticksleuth.cmd.report.top_mods")).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD));
        n = 0;
        for (Assessment.ModRating r : a.ratings()) {
            if (++n > 5) {
                break;
            }
            String hover = r.summary() + "\n" + L.tr("ticksleuth.cmd.report.kind", r.kind().displayName(), r.kind().explanation())
                    + "\n" + L.tr("ticksleuth.chat.confidence", r.confidence().displayName(), r.confidence().explanation())
                    + (r.normalMsPerTick() < 0 ? "" : "\n" + L.tr("ticksleuth.cmd.report.normal", r.normalMsPerTick()))
                    + (r.instances() > 0 ? "\n" + L.tr("ticksleuth.cmd.report.instances", r.instances(), r.microsPerInstance()) : "")
                    + (r.maxSingleMs() > 0 ? "\n" + L.tr("ticksleuth.cmd.report.single", r.maxSingleMs(), LagNotifier.percent(r.spikeShare())) : "")
                    + "\n" + L.tr("ticksleuth.cmd.mods.hover.click");
            String cmd = "/ticksleuth mod " + r.modId();
            send(src, Component.literal(" " + n + ". ").withStyle(ChatFormatting.GRAY)
                    .append(light(r.light()))
                    .append(Component.literal(" " + r.modName()).withStyle(ChatFormatting.WHITE))
                    .append(Component.literal(L.tr("ticksleuth.cmd.report.mod_line", r.msPerTick(),
                            LagNotifier.percent(r.share()), r.kind().displayName(), r.confidence().displayName())).withStyle(ChatFormatting.GRAY))
                    .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover)))
                            .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, cmd))));
        }

        // Hotspots und Dimensionen (nur Server)
        WorldAnalysis w = e.profile() != null ? e.profile().world() : null;
        if (full && w != null) {
            if (!w.hotspots().isEmpty()) {
                send(src, Component.literal(L.tr("ticksleuth.cmd.report.top_hotspots")).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD));
                n = 0;
                for (WorldAnalysis.Hotspot h : w.hotspots()) {
                    if (++n > 3) {
                        break;
                    }
                    send(src, WorldCommands.hotspotLine(src, n, h));
                }
            }
            StringBuilder dims = new StringBuilder();
            n = 0;
            for (WorldAnalysis.DimensionCost d : w.dimensions()) {
                if (++n > 3) {
                    break;
                }
                dims.append(dims.length() > 0 ? " · " : "").append(d.id()).append(' ').append(L.num(d.msPerTick(), 2)).append(" ms");
            }
            send(src, Component.literal(L.tr("ticksleuth.cmd.report.dims", dims, w.emptyDimensionsMs())).withStyle(ChatFormatting.GRAY)
                    .withStyle(s -> s.withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ticksleuth dimensions"))));
        }
        String base = e.reportFile().replace(".json", "");
        String htmlHover = L.tr("ticksleuth.cmd.report.html.hover");
        send(src, Component.literal(L.tr("ticksleuth.chat.report_file", "config/ticksleuth/reports/" + e.reportFile()) + " ").withStyle(ChatFormatting.DARK_GRAY)
                .append(Component.literal(L.tr("ticksleuth.cmd.report.html")).withStyle(ChatFormatting.AQUA).withStyle(s -> s
                        .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ticksleuth export " + base))
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(htmlHover))))));
    }

    private static MutableComponent problemLine(CommandSourceStack src, int n, Assessment.Problem p) {
        StringBuilder hover = new StringBuilder(p.what());
        if (p.who() != null) {
            hover.append('\n').append(L.tr("ticksleuth.chat.who", p.who()));
        }
        hover.append('\n').append(L.tr("ticksleuth.chat.confidence", p.confidence().displayName(), p.confidence().explanation()));
        hover.append('\n').append(L.tr("ticksleuth.cmd.report.what_to_do"));
        for (String act : p.actions()) {
            hover.append("\n ➜ ").append(act);
        }
        if (p.removalWarning() != null) {
            hover.append("\n⚠ ").append(p.removalWarning());
        }
        if (!"TickSleuth".equals(p.source())) {
            hover.append('\n').append(L.tr("ticksleuth.cmd.report.source", p.source()));
        }
        MutableComponent line = Component.literal(" " + n + ". ").withStyle(ChatFormatting.GRAY)
                .append(light(p.light()))
                .append(Component.literal(" " + p.title()).withStyle(ChatFormatting.WHITE)
                        .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover.toString())))))
                .append(Component.literal(p.share() > 0 ? " (" + LagNotifier.percent(p.share()) + ")" : "").withStyle(ChatFormatting.GRAY));
        if (p.dimension() != null && (p.x() != 0 || p.z() != 0)) {
            line.append(Component.literal(" ")).append(WorldCommands.coords(src, p.dimension(), p.x(), p.y(), p.z()));
        }
        if (p.removalWarning() != null && p.removalWarning().startsWith(L.tr("ticksleuth.removal.caution"))) {
            line.append(Component.literal(" ⚠").withStyle(ChatFormatting.RED));
        }
        return line;
    }

    private static Component light(Assessment.Light l) {
        return switch (l) {
            case CRITICAL -> Component.literal("[" + l.displayName() + "]").withStyle(ChatFormatting.RED);
            case WARN -> Component.literal("[" + l.displayName() + "]").withStyle(ChatFormatting.GOLD);
            case OK -> Component.literal("[" + l.displayName() + "]").withStyle(ChatFormatting.GREEN);
        };
    }

    private static void send(CommandSourceStack src, Component message) {
        src.sendSuccess(() -> message, false);
    }
}
