package de.ticksleuth.command;

import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Labels;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import de.ticksleuth.analysis.ProfileResult;
import de.ticksleuth.analysis.WorldAnalysis;
import de.ticksleuth.environment.WorldScan;
import de.ticksleuth.environment.WorldScanner;
import de.ticksleuth.monitor.ServerLagDetector;
import de.ticksleuth.report.LagNotifier;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.DimensionArgument;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Befehle der räumlichen Auswertung (Phase 6): /ticksleuth dimensions [dimension], hotspots, worldgen,
 * chunks. Kosten stammen aus der letzten Analyse (Lag oder manuell); Ticket- und Chunk-Zahlen bei
 * /ticksleuth chunks sind live. Koordinaten sind anklickbar (Teleport nur für OPs, sonst Vorschlag).
 */
public final class WorldCommands {

    private static final int MAX_DIMENSIONS = 15;

    private WorldCommands() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> dimensions() {
        return Commands.literal("dimensions")
                .executes(ctx -> showDimensions(ctx.getSource()))
                .then(Commands.argument("dimension", DimensionArgument.dimension())
                        .executes(ctx -> showDimension(ctx.getSource(),
                                DimensionArgument.getDimension(ctx, "dimension").dimension().location().toString())));
    }

    public static LiteralArgumentBuilder<CommandSourceStack> hotspots() {
        return Commands.literal("hotspots").executes(ctx -> showHotspots(ctx.getSource()));
    }

    public static LiteralArgumentBuilder<CommandSourceStack> worldgen() {
        return Commands.literal("worldgen").executes(ctx -> showWorldgen(ctx.getSource()));
    }

    public static LiteralArgumentBuilder<CommandSourceStack> chunks() {
        return Commands.literal("chunks").executes(ctx -> showChunks(ctx.getSource()));
    }

    // -------------------------------------------------------------- Daten

    /** Letzte Analyse mit räumlicher Auswertung (Lag oder manuell), sonst null. */
    private static ProfileResult source() {
        ProfileResult p = ServerLagDetector.lastProfile();
        return p != null && p.world() != null ? p : null;
    }

    private static boolean noData(CommandSourceStack src, ProfileResult p) {
        if (p != null) {
            return false;
        }
        send(src, Component.literal("[TickSleuth] " + L.tr("ticksleuth.cmd.world.no_data")).withStyle(ChatFormatting.YELLOW));
        return true;
    }

    private static Component header(String title, ProfileResult p) {
        String age = p != null ? L.tr("ticksleuth.cmd.world.header_age", ModsCommands.kindName(p.kind()), f1(p.durationSeconds()), f1(p.avgTickMs())) : "";
        return Component.literal(L.tr("ticksleuth.cmd.world.header", title, age)).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD);
    }

    // --------------------------------------------------------- dimensions

    private static int showDimensions(CommandSourceStack src) {
        ProfileResult p = source();
        if (noData(src, p)) {
            return 0;
        }
        WorldAnalysis w = p.world();
        send(src, header(L.tr("ticksleuth.cmd.world.dimensions"), p));
        long empty = w.dimensions().stream().filter(d -> d.players() == 0).count();
        send(src, Component.literal(L.tr("ticksleuth.cmd.world.dims_summary",
                w.dimensions().size(), f2(w.dimensionsTotalMs()), LagNotifier.percent(w.dimensionsTotalMs() / Math.max(0.001, p.loadMsPerTick())),
                f2(w.emptyDimensionsMs()), empty)).withStyle(ChatFormatting.WHITE));
        double handlerSum = w.levelTickHandlers().values().stream().mapToDouble(Double::doubleValue).sum();
        if (handlerSum > 0.005) {
            send(src, Component.literal(L.tr("ticksleuth.cmd.world.handlers", f2(handlerSum), handlerText(w.levelTickHandlers(), 5)))
                    .withStyle(ChatFormatting.LIGHT_PURPLE));
        }
        int rank = 0;
        for (WorldAnalysis.DimensionCost d : w.dimensions()) {
            if (++rank > MAX_DIMENSIONS) {
                send(src, Component.literal(L.tr("ticksleuth.cmd.world.more_dims", w.dimensions().size() - MAX_DIMENSIONS)).withStyle(ChatFormatting.DARK_GRAY));
                break;
            }
            MutableComponent line = Component.literal(String.format(Locale.ROOT, "%2d. ", rank)).withStyle(ChatFormatting.GRAY)
                    .append(Component.literal(d.id()).withStyle(d.players() > 0 ? ChatFormatting.GREEN : ChatFormatting.GOLD))
                    .append(Component.literal("  " + f2(d.msPerTick()) + " ms").withStyle(ChatFormatting.WHITE))
                    .append(Component.literal(" · " + (d.players() > 0 ? L.tr("ticksleuth.cmd.world.players", d.players()) : L.tr("ticksleuth.cmd.world.no_players"))
                            + " · " + L.tr("ticksleuth.cmd.world.ticking_chunks", Math.max(0, d.tickingChunks()))
                            + (d.preHandlersMs() + d.postHandlersMs() >= 0.01 ? L.tr("ticksleuth.cmd.world.handler_ms", f2(d.preHandlersMs() + d.postHandlersMs())) : ""))
                            .withStyle(ChatFormatting.GRAY));
            String hover = d.verdict() + "\n" + L.tr("ticksleuth.cmd.world.dim_hover", f2(d.vanillaMs()), f2(d.preHandlersMs()), f2(d.postHandlersMs()))
                    + "\n" + L.tr("ticksleuth.cmd.mods.hover.click");
            String cmd = "/ticksleuth dimensions " + d.id();
            line.withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover)))
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, cmd)));
            send(src, line);
        }
        return 1;
    }

    private static int showDimension(CommandSourceStack src, String id) {
        ProfileResult p = source();
        if (noData(src, p)) {
            return 0;
        }
        WorldAnalysis.DimensionCost d = p.world().dimension(id);
        if (d == null) {
            send(src, Component.literal("[TickSleuth] " + L.tr("ticksleuth.cmd.world.no_dim_data", id)).withStyle(ChatFormatting.YELLOW));
            return 0;
        }
        send(src, header(id, p));
        send(src, Component.literal(d.verdict().get()).withStyle(d.players() > 0 ? ChatFormatting.GREEN : ChatFormatting.GOLD));
        send(src, Component.literal(L.tr("ticksleuth.cmd.world.dim_cost", f2(d.msPerTick()), LagNotifier.percent(d.share()), f2(d.vanillaMs()),
                f2(d.preHandlersMs()), f2(d.postHandlersMs()))).withStyle(ChatFormatting.WHITE));
        send(src, Component.literal(L.tr("ticksleuth.cmd.world.dim_stats", d.players() > 0 ? String.join(", ", d.playerNames())
                : L.tr("ticksleuth.cmd.system.none"), d.loadedChunks(), d.tickingChunks(), d.forcedChunks(), d.entities(),
                d.blockEntityTickers(), f2(d.hotspotMs()))).withStyle(ChatFormatting.GRAY));
        if (!d.sources().isEmpty()) {
            send(src, Component.literal(L.tr("ticksleuth.cmd.world.tickets")).withStyle(ChatFormatting.GOLD));
            for (WorldAnalysis.SourceSummary s : d.sources()) {
                String hover = L.tr("ticksleuth.cmd.world.ticket_hover", sourceKind(s.kind()), s.modName(), s.bestLevel())
                        + (s.examples().isEmpty() ? "" : "\n" + String.join("\n", s.examples()));
                send(src, Component.literal(" " + L.tr("ticksleuth.cmd.world.ticket_line", s.label(), s.tickets(), s.tickingChunks(), s.loadedChunks())
                                + (s.chunkCostMs() >= 0.005 ? L.tr("ticksleuth.cmd.world.ticket_cost", f2(s.chunkCostMs())) : ""))
                        .withStyle(ChatFormatting.WHITE)
                        .withStyle(st -> st.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover)))));
            }
        }
        for (WorldAnalysis.Rec r : d.recommendations()) {
            send(src, Component.literal("➜ " + r.text().get()).withStyle(ChatFormatting.YELLOW));
        }
        int shown = 0;
        for (WorldAnalysis.Hotspot h : p.world().hotspots()) {
            if (h.dimension().equals(id) && shown++ < 3) {
                send(src, hotspotLine(src, shown, h));
            }
        }
        return 1;
    }

    private static String handlerText(Map<String, Double> handlers, int limit) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (var e : handlers.entrySet()) {
            if (n++ >= limit) {
                break;
            }
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            String k = e.getKey().startsWith(Labels.MOD) ? Labels.modName(e.getKey().substring(Labels.MOD.length())) : Labels.bucket(e.getKey());
            sb.append(k).append(' ').append(f2(e.getValue())).append(" ms");
        }
        return sb.toString();
    }

    // ----------------------------------------------------------- hotspots

    private static int showHotspots(CommandSourceStack src) {
        ProfileResult p = source();
        if (noData(src, p)) {
            return 0;
        }
        WorldAnalysis w = p.world();
        send(src, header(L.tr("ticksleuth.cmd.world.hotspots"), p));
        if (w.hotspots().isEmpty()) {
            send(src, Component.literal(L.tr("ticksleuth.cmd.world.no_hotspots")).withStyle(ChatFormatting.GREEN));
        }
        int rank = 0;
        for (WorldAnalysis.Hotspot h : w.hotspots()) {
            if (++rank > 10) {
                break;
            }
            send(src, hotspotLine(src, rank, h));
        }
        if (w.entities().stream().anyMatch(e -> e.msPerTick() >= 0.2 || e.maxMs() >= 10 || e.blocks() >= 0)) {
            send(src, Component.literal(L.tr("ticksleuth.cmd.world.expensive_entities")).withStyle(ChatFormatting.GOLD));
            int n = 0;
            for (WorldScan.EntityInfo e : w.entities()) {
                // nur wirklich auffällige: ≥ 0,2 ms/Tick, Spitze ≥ 10 ms oder Create-Contraption
                if (e.msPerTick() < 0.2 && e.maxMs() < 10 && e.blocks() < 0) {
                    continue;
                }
                if (++n > 5) {
                    break;
                }
                MutableComponent line = Component.literal(" " + L.tr("ticksleuth.cmd.world.entity_line", e.name(), e.typeId()
                        + (e.blocks() >= 0 ? L.tr("ticksleuth.cmd.world.entity_blocks", e.blocks()) : ""), f2(e.msPerTick()), f1(e.maxMs())) + " ")
                        .withStyle(ChatFormatting.WHITE);
                line.append(coords(src, e.dimension(), (int) Math.floor(e.x()), (int) Math.floor(e.y()), (int) Math.floor(e.z())));
                send(src, line);
            }
        }
        return 1;
    }

    static MutableComponent hotspotLine(CommandSourceStack src, int rank, WorldAnalysis.Hotspot h) {
        MutableComponent line = Component.literal(String.format(Locale.ROOT, "%2d. ", rank)).withStyle(ChatFormatting.GRAY)
                .append(coords(src, h.dimension(), h.x(), h.y(), h.z()))
                .append(Component.literal(" " + shortDim(h.dimension()) + "  " + L.tr("ticksleuth.cmd.world.ms_share", f2(h.msPerTick()),
                        LagNotifier.percent(h.share()))).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(" – " + h.mainType() + " (" + h.mainMod() + ", " + instanceText(h) + ")")
                        .withStyle(ChatFormatting.GOLD));
        if (h.patternText() != null) {
            line.append(Component.literal(" · " + h.patternText()).withStyle(ChatFormatting.YELLOW));
        }
        StringBuilder hover = new StringBuilder();
        hover.append(L.tr("ticksleuth.cmd.world.hs_chunks", h.chunks(), h.minChunkX(), h.minChunkZ(), h.maxChunkX(), h.maxChunkZ()));
        if (h.verdictKind() != null) {
            hover.append('\n').append(L.tr("ticksleuth.cmd.world.hs_verdict", h.verdictLabel(), h.microsPerInstance()));
        }
        hover.append('\n').append(h.nearestPlayer() != null ? L.tr("ticksleuth.cmd.world.hs_nearest", h.nearestPlayer(), h.nearestDistance())
                : L.tr("ticksleuth.cmd.world.hs_nearest_none"));
        if (!h.holders().isEmpty()) {
            hover.append('\n').append(L.tr("ticksleuth.cmd.world.hs_holders", de.ticksleuth.i18n.Txt.join(", ", h.holders())));
        }
        hover.append('\n').append(L.tr("ticksleuth.cmd.world.hs_types")).append("\n  ").append(de.ticksleuth.i18n.Txt.join("\n  ", h.topTypes()));
        line.withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover.toString()))));
        return line;
    }

    private static String instanceText(WorldAnalysis.Hotspot h) {
        boolean perTick = h.mainCategory().equals("ENTITY") || h.mainCategory().equals("BLOCK_ENTITY");
        return L.tr(perTick ? "ticksleuth.world.unit_count" : "ticksleuth.world.unit_ticks_per_s", h.mainInstances());
    }

    /** Anklickbare Koordinaten: OPs teleportieren, alle anderen bekommen den Befehl vorgeschlagen. */
    public static MutableComponent coords(CommandSourceStack src, String dim, int x, int y, int z) {
        String text = "[" + x + " " + y + " " + z + "]";
        String tp = "/execute in " + dim + " run tp @s " + x + " " + (y + 1) + " " + z;
        boolean op = src.hasPermission(2);
        return Component.literal(text).withStyle(ChatFormatting.AQUA).withStyle(s -> s
                .withClickEvent(new ClickEvent(op ? ClickEvent.Action.RUN_COMMAND : ClickEvent.Action.SUGGEST_COMMAND, tp))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        Component.literal(op ? L.tr("ticksleuth.cmd.world.tp_hover", dim) : L.tr("ticksleuth.cmd.world.tp_suggest")))));
    }

    private static String shortDim(String dim) {
        return dim.startsWith("minecraft:") ? dim.substring(10) : dim;
    }

    // ----------------------------------------------------------- worldgen

    private static int showWorldgen(CommandSourceStack src) {
        ProfileResult p = source();
        if (noData(src, p)) {
            return 0;
        }
        WorldAnalysis.WorldgenResult g = p.world().worldgen();
        send(src, header(L.tr("ticksleuth.lagtype.worldgen"), p));
        if (g == null) {
            send(src, Component.literal(L.tr("ticksleuth.cmd.world.no_worldgen")).withStyle(ChatFormatting.YELLOW));
            return 0;
        }
        if (p.world().chunkWaitMs() >= 0.05) {
            send(src, Component.literal(L.tr("ticksleuth.cmd.world.chunk_wait", f2(p.world().chunkWaitMs())))
                    .withStyle(ChatFormatting.GOLD));
        }
        if (g.features().isEmpty() && g.structureStart().isEmpty() && g.structurePlace().isEmpty()) {
            send(src, Component.literal(worldgenNote(g)).withStyle(ChatFormatting.GRAY));
        }
        section(src, L.tr("ticksleuth.cmd.world.wg_features"), g.features(), 10, g.seconds());
        section(src, L.tr("ticksleuth.cmd.world.wg_plan"), g.structureStart(), 5, g.seconds());
        section(src, L.tr("ticksleuth.cmd.system.wg_place"), g.structurePlace(), 5, g.seconds());
        for (WorldAnalysis.WorldgenCost c : List.of(g.chunkSave(), g.chunkLoad())) {
            if (c.calls() > 0) {
                send(src, Component.literal(L.tr("ticksleuth.cmd.world.nbt_line", worldgenName(c.id()), c.calls(), f1(c.totalMs()), f1(c.serverMs()),
                        f2(c.avgMs()), f1(c.maxMs()))).withStyle(ChatFormatting.GRAY));
            }
        }
        if (!g.samplerWorldgen().isEmpty()) {
            send(src, Component.literal(L.tr("ticksleuth.cmd.world.wg_threads", L.pct(g.samplerWorldgenThreadsMs() / 1000 / g.seconds()),
                    bucketText(g.samplerWorldgen(), g.samplerWorldgenThreadsMs(), 6))).withStyle(ChatFormatting.LIGHT_PURPLE));
        }
        return 1;
    }

    private static String worldgenNote(WorldAnalysis.WorldgenResult g) {
        return L.tr(g.featuresActive() ? "ticksleuth.cmd.world.wg_none" : "ticksleuth.cmd.world.wg_mixin_unused");
    }

    /** Anzeigename der Chunk-NBT-Messungen ("chunk_save"/"chunk_load"), sonst die ID. */
    static String worldgenName(String id) {
        return L.has("ticksleuth.worldgen." + id) ? L.tr("ticksleuth.worldgen." + id) : id;
    }

    /** Art einer Ticket-Quelle (Enum-Name) in der aktuellen Sprache. */
    static String sourceKind(String kind) {
        try {
            return WorldScan.SourceKind.valueOf(kind).displayName();
        } catch (IllegalArgumentException e) {
            return kind;
        }
    }

    private static void section(CommandSourceStack src, String title, List<WorldAnalysis.WorldgenCost> list, int limit, double seconds) {
        if (list.isEmpty()) {
            return;
        }
        double sum = list.stream().mapToDouble(WorldAnalysis.WorldgenCost::totalMs).sum();
        send(src, Component.literal(L.tr("ticksleuth.cmd.world.section", title, f1(sum), f1(seconds))).withStyle(ChatFormatting.GOLD));
        int n = 0;
        for (WorldAnalysis.WorldgenCost c : list) {
            if (++n > limit) {
                break;
            }
            send(src, Component.literal(String.format(Locale.ROOT, " %2d. %s", n, c.id())).withStyle(ChatFormatting.WHITE)
                    .append(Component.literal(L.tr("ticksleuth.cmd.world.wg_line", c.modName(), f1(c.totalMs()), c.calls(), f2(c.avgMs()), f1(c.maxMs()))
                            + (c.serverMs() >= 0.1 ? L.tr("ticksleuth.cmd.world.wg_server", f1(c.serverMs())) : "")
                            + (c.foreignMs() >= 1 && c.foreignMod() != null ? L.tr("ticksleuth.cmd.world.wg_foreign", f1(c.foreignMs()), c.foreignMod()) : ""))
                            .withStyle(ChatFormatting.GRAY)));
        }
    }

    private static String bucketText(Map<String, Double> buckets, double total, int limit) {
        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (var e : buckets.entrySet()) {
            if (n++ >= limit) {
                break;
            }
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            String k = e.getKey().startsWith(Labels.MOD) ? Labels.modName(e.getKey().substring(Labels.MOD.length())) : Labels.bucket(e.getKey());
            sb.append(k).append(' ').append(LagNotifier.percent(total > 0 ? e.getValue() / total : 0));
        }
        return sb.toString();
    }

    // ------------------------------------------------------------- chunks

    private static int showChunks(CommandSourceStack src) {
        // Live-Stand der Tickets; Kosten aus der letzten Analyse (gleiche Quelle über den Namen)
        WorldScan live = WorldScanner.scan(src.getServer(), null);
        ProfileResult p = source();
        Map<String, Double> cost = new HashMap<>();
        if (p != null) {
            for (WorldAnalysis.SourceCost s : p.world().sources()) {
                cost.merge(s.key(), s.chunkCostMs(), Double::sum);
            }
        }
        send(src, header(L.tr("ticksleuth.cmd.world.chunks_live"), null));
        record Agg(String key, String label, String kind, String mod, int[] counts, StringBuilder dims, List<String> examples) {
        }
        Map<String, Agg> agg = new java.util.LinkedHashMap<>();
        for (WorldScan.Dimension d : live.dimensions()) {
            for (WorldScan.TicketSource s : d.sources()) {
                if (s.kind() == WorldScan.SourceKind.TEMPORARY) {
                    continue;
                }
                Agg a = agg.computeIfAbsent(s.key(), k -> new Agg(s.key(), s.label().get(), s.kind().displayName(), s.mod().displayName(),
                        new int[3], new StringBuilder(), new java.util.ArrayList<>()));
                a.counts()[0] += s.tickets();
                a.counts()[1] += s.tickingChunks().length;
                a.counts()[2] += s.loadedChunks();
                a.dims().append(a.dims().length() > 0 ? "\n" : "").append(d.id()).append(": ")
                        .append(L.tr("ticksleuth.cmd.world.ticking_chunks", s.tickingChunks().length));
                for (String e : s.examples()) {
                    if (a.examples().size() < 4) {
                        a.examples().add(d.id() + ": " + e);
                    }
                }
            }
        }
        List<Agg> sorted = new java.util.ArrayList<>(agg.values());
        sorted.sort((a, b) -> Integer.compare(b.counts()[1], a.counts()[1]));
        if (sorted.isEmpty()) {
            send(src, Component.literal(L.tr("ticksleuth.cmd.world.no_tickets")).withStyle(ChatFormatting.GREEN));
        }
        for (Agg a : sorted) {
            Double c = cost.get(a.key());
            String hover = L.tr("ticksleuth.cmd.world.kind_mod", a.kind(), a.mod()) + "\n" + a.dims()
                    + (a.examples().isEmpty() ? "" : "\n" + L.tr("ticksleuth.cmd.world.examples") + "\n" + String.join("\n", a.examples()));
            send(src, Component.literal(" " + a.label()).withStyle(ChatFormatting.GOLD)
                    .append(Component.literal(": " + L.tr("ticksleuth.cmd.world.chunks_line", a.counts()[0], a.counts()[1], a.counts()[2])
                            + (c != null && c >= 0.005 ? L.tr("ticksleuth.cmd.world.chunks_cost", f2(c)) : ""))
                            .withStyle(ChatFormatting.WHITE))
                    .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover)))));
        }
        send(src, Component.literal(L.tr("ticksleuth.cmd.world.chunks_note")).withStyle(ChatFormatting.DARK_GRAY));
        return 1;
    }

    // ------------------------------------------------------------- Helfer

    private static void send(CommandSourceStack src, Component message) {
        src.sendSuccess(() -> message, false);
    }

    private static String f1(double v) {
        return L.num(v, 1);
    }

    private static String f2(double v) {
        return L.num(v, 2);
    }
}
