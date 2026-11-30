package de.ticksleuth.command;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.attribution.ModResolver;
import de.ticksleuth.core.TickSleuthWorker;
import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Lang;
import de.ticksleuth.report.HtmlReport;
import de.ticksleuth.report.ModAuthorReport;
import de.ticksleuth.report.ReportCompare;
import de.ticksleuth.report.ReportFiles;
import de.ticksleuth.report.ReportLang;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Phase 8: /ticksleuth export [report], /ticksleuth export mod &lt;modid&gt; [create], /ticksleuth compare [before after].
 * Lesen, Auswerten und Schreiben laufen im TickSleuth-Worker; die Chat-Antwort kommt danach auf dem Server-Thread.
 */
public final class ExportCommands {

    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").withZone(ZoneId.systemDefault());

    private static final SuggestionProvider<CommandSourceStack> REPORTS = (ctx, b) -> {
        List<String> s = new ArrayList<>(List.of("latest", "previous"));
        s.addAll(ReportFiles.names());
        return SharedSuggestionProvider.suggest(s, b);
    };
    private static final SuggestionProvider<CommandSourceStack> MODS = (ctx, b) -> SharedSuggestionProvider.suggest(
            ModResolver.allGroups().stream().map(k -> k.id()).filter(id -> !id.equals("?") && !id.equals("java") && !id.equals("lib")), b);

    /** Letzter Vergleich dieser Sitzung (für /ticksleuth share compare). */
    public record LastCompare(JsonObject json, String label) {
    }

    private static volatile LastCompare lastCompare;

    private ExportCommands() {
    }

    public static LastCompare lastCompare() {
        return lastCompare;
    }

    // =================================================================== export

    public static LiteralArgumentBuilder<CommandSourceStack> export() {
        return Commands.literal("export")
                .executes(ctx -> exportReport(ctx.getSource(), "latest"))
                .then(Commands.literal("mod")
                        .then(Commands.argument("modid", StringArgumentType.word()).suggests(MODS)
                                .executes(ctx -> modPreview(ctx.getSource(), StringArgumentType.getString(ctx, "modid")))
                                .then(Commands.literal("create")
                                        .executes(ctx -> modExport(ctx.getSource(), StringArgumentType.getString(ctx, "modid"))))))
                .then(Commands.argument("report", StringArgumentType.word()).suggests(REPORTS)
                        .executes(ctx -> exportReport(ctx.getSource(), StringArgumentType.getString(ctx, "report"))));
    }

    /** Antwort auf dem Server-Thread in der Sprache des Befehlsgebers (Worker und Server-Thread kennen sie sonst nicht). */
    private static void reply(MinecraftServer server, Lang lang, Runnable r) {
        server.execute(() -> {
            try (L.Scope ignored = L.use(lang)) {
                r.run();
            }
        });
    }

    private static int exportReport(CommandSourceStack src, String name) {
        List<Path> pool = ReportFiles.list("lag_");
        if (pool.isEmpty()) {
            pool = ReportFiles.list("normal_");
        }
        Path file = ReportFiles.resolve(name, name.startsWith("normal_") || name.startsWith("lag_") ? List.of() : pool);
        if (file == null) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.export.no_report", name)));
            return 0;
        }
        MinecraftServer server = src.getServer();
        Lang lang = L.lang();
        // Teil B: Löst ein Spieler den Export aus, entsteht er in seiner TickSleuth-Sprache (Konsole: Sprache des Berichts)
        Lang want = src.getPlayer() != null ? lang : null;
        String base = file.getFileName().toString().replace(".json", "");
        src.sendSuccess(() -> Component.literal(L.tr("ticksleuth.export.exporting", base)).withStyle(ChatFormatting.GRAY), false);
        TickSleuthWorker.submit("Export", () -> {
            try {
                Path dir = ReportFiles.exportDir();
                Files.createDirectories(dir);
                String text = Files.readString(file, StandardCharsets.UTF_8);
                Lang have = HtmlReport.languageOf(text);
                Lang kept = null;
                if (want != null && want != have) {
                    String re = de.ticksleuth.report.LagReportWriter.render(file.getFileName().toString(), want);
                    if (re != null) {
                        text = re;
                        have = want;
                    } else {
                        kept = have; // älterer Bericht: nicht mehr im Speicher – bleibt in seiner Sprache (ganze Seite einheitlich)
                    }
                }
                Path json = dir.resolve(base + ".json");
                Files.writeString(json, text, StandardCharsets.UTF_8);
                Path html = dir.resolve(base + ".html");
                HtmlReport.write("report.html", text, have, html);
                long kb = Files.size(html) / 1024;
                final Lang keptLang = kept;
                reply(server, lang, () -> {
                    src.sendSuccess(() -> Component.literal(L.tr("ticksleuth.export.done", kb))
                            .withStyle(ChatFormatting.GREEN)
                            .append(ReportFiles.link(src, html, L.tr("ticksleuth.export.open_html"))).append(Component.literal(" "))
                            .append(ReportFiles.link(src, json, "JSON")), false);
                    if (keptLang != null) {
                        src.sendSuccess(() -> Component.literal(L.tr("ticksleuth.export.kept_language", keptLang.nativeName()))
                                .withStyle(ChatFormatting.GRAY), false);
                    }
                });
            } catch (Exception e) {
                TickSleuth.LOGGER.warn("[TickSleuth] Export failed", e);
                reply(server, lang, () -> src.sendFailure(Component.literal(L.tr("ticksleuth.export.failed", e.toString()))));
            }
        });
        return 1;
    }

    // =================================================================== export mod

    private static int modPreview(CommandSourceStack src, String modId) {
        src.sendSuccess(() -> Component.literal(L.tr("ticksleuth.export.mod.title", ModResolver.byModId(modId).displayName()))
                .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD), false);
        src.sendSuccess(() -> Component.literal(L.tr("ticksleuth.export.mod.contains")).withStyle(ChatFormatting.WHITE), false);
        for (String c : ModAuthorReport.contents()) {
            src.sendSuccess(() -> Component.literal(" • " + c).withStyle(ChatFormatting.GRAY), false);
        }
        src.sendSuccess(() -> Component.literal(ModAuthorReport.excluded()).withStyle(ChatFormatting.GREEN), false);
        src.sendSuccess(() -> Component.literal(L.tr("ticksleuth.export.mod.source")).withStyle(ChatFormatting.GRAY)
                .append(Component.literal(L.tr("ticksleuth.export.mod.create")).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD).withStyle(s -> s
                        .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ticksleuth export mod " + modId + " create"))
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(L.tr("ticksleuth.export.mod.create_hover")))))), false);
        return 1;
    }

    private static int modExport(CommandSourceStack src, String modId) {
        MinecraftServer server = src.getServer();
        Lang lang = L.lang();
        TickSleuthWorker.submit("Mod report", () -> {
            try {
                JsonObject report = null;
                List<Path> files = new ArrayList<>(ReportFiles.list("lag_"));
                files.addAll(ReportFiles.list("normal_"));
                for (Path p : files.subList(0, Math.min(40, files.size()))) {
                    report = ModAuthorReport.build(modId, p, ReportFiles.read(p));
                    if (report != null) {
                        break;
                    }
                }
                if (report == null) {
                    reply(server, lang, () -> src.sendFailure(Component.literal(L.tr("ticksleuth.export.mod.none", modId))));
                    return;
                }
                Path dir = ReportFiles.exportDir();
                Files.createDirectories(dir);
                String base = "modreport_" + modId.replaceAll("[^a-z0-9_.-]", "_") + "_" + STAMP.format(java.time.Instant.now());
                Path json = dir.resolve(base + ".json");
                Path html = dir.resolve(base + ".html");
                String text = PRETTY.toJson(report);
                Files.writeString(json, text, StandardCharsets.UTF_8);
                HtmlReport.write("modreport.html", text, Lang.EN, html);  // Bericht für Mod-Autoren: immer Englisch
                reply(server, lang, () -> src.sendSuccess(() -> Component.literal(L.tr("ticksleuth.export.mod.done"))
                        .withStyle(ChatFormatting.GREEN).append(ReportFiles.link(src, html, "HTML")).append(Component.literal(" "))
                        .append(ReportFiles.link(src, json, "JSON"))
                        .append(Component.literal(L.tr("ticksleuth.export.mod.send")).withStyle(ChatFormatting.GRAY)), false));
            } catch (Exception e) {
                TickSleuth.LOGGER.warn("[TickSleuth] Mod report failed", e);
                reply(server, lang, () -> src.sendFailure(Component.literal(L.tr("ticksleuth.export.mod.failed", e.toString()))));
            }
        });
        return 1;
    }

    // =================================================================== compare

    public static LiteralArgumentBuilder<CommandSourceStack> compare() {
        return Commands.literal("compare")
                .executes(ctx -> compare(ctx.getSource(), null, null))
                .then(Commands.argument("before", StringArgumentType.word()).suggests(REPORTS)
                        .then(Commands.argument("after", StringArgumentType.word()).suggests(REPORTS)
                                .executes(ctx -> compare(ctx.getSource(), StringArgumentType.getString(ctx, "before"),
                                        StringArgumentType.getString(ctx, "after")))));
    }

    /**
     * "latest"/"previous" beziehen sich bevorzugt auf Normal-Stichproben (fairer Vergleich), sonst auf Lag-Berichte.
     * Ohne Angabe (a == null): Gibt es zwei manuelle Server-Analysen (/ticksleuth start) und ist die neueste davon jünger als
     * die neueste Normal-Stichprobe, werden diese beiden verglichen – das ist der übliche Vorher/Nachher-Ablauf.
     * (8c: vorher nahm "previous" den automatisch erkannten Lag beim Weltbeitritt statt der eigenen Vorher-Messung.)
     * Teil B: Die HTML-Seite (und /ticksleuth share compare) in der Berichtssprache, der Chat in der Sprache des Spielers.
     */
    private static int compare(CommandSourceStack src, String a, String b) {
        boolean auto = a == null;
        List<Path> normal = ReportFiles.list("normal_");
        List<Path> pool = normal.size() >= 2 ? normal : ReportFiles.list("lag_");
        Path fa0 = auto ? null : ReportFiles.resolve(a, pool);
        Path fb0 = auto ? null : ReportFiles.resolve(b, pool);
        if (!auto && (fa0 == null || fb0 == null)) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.export.cmp.not_found", fa0 == null ? a : b)));
            return 0;
        }
        if (!auto && fa0.equals(fb0)) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.export.cmp.same")));
            return 0;
        }
        MinecraftServer server = src.getServer();
        Lang lang = L.lang();
        TickSleuthWorker.submit("Comparison", () -> {
            try {
                Path fa = fa0;
                Path fb = fb0;
                String choiceKey = null;
                if (auto) {
                    AutoPair pair = autoPair(normal);
                    if (pair == null) {
                        reply(server, lang, () -> src.sendFailure(Component.literal(L.tr("ticksleuth.export.cmp.none"))));
                        return;
                    }
                    fa = pair.before();
                    fb = pair.after();
                    choiceKey = pair.whyKey();
                }
                final String chosen = choiceKey;
                if (chosen != null) {
                    reply(server, lang, () -> send(src, Component.literal(L.tr("ticksleuth.export.cmp.auto", L.tr(chosen)))
                            .withStyle(ChatFormatting.GRAY)));
                }
                JsonObject ra = ReportFiles.read(fa);
                JsonObject rb = ReportFiles.read(fb);
                // Teil B: Seite in der TickSleuth-Sprache des Spielers (Konsole: reports.language); Discord (/ticksleuth share compare)
                // immer in reports.language
                Lang pageLang = src.getPlayer() != null ? lang : ReportLang.resolve();
                Lang discordLang = ReportLang.resolve();
                final Path pa = fa;
                final Path pb = fb;
                JsonObject page = L.in(pageLang, () -> ReportCompare.compare(pa, ra, pb, rb));
                JsonObject chat = pageLang == lang ? page : L.in(lang, () -> ReportCompare.compare(pa, ra, pb, rb));
                JsonObject forDiscord = discordLang == pageLang ? page : L.in(discordLang, () -> ReportCompare.compare(pa, ra, pb, rb));
                Path dir = ReportFiles.exportDir();
                Files.createDirectories(dir);
                String na = fa.getFileName().toString().replace(".json", "");
                String nb = fb.getFileName().toString().replace(".json", "");
                Path html = dir.resolve("compare_" + na + "_vs_" + nb + ".html");
                HtmlReport.write("compare.html", PRETTY.toJson(page), pageLang, html);
                pruneExports(dir);
                lastCompare = new LastCompare(forDiscord, na + "_vs_" + nb);
                reply(server, lang, () -> sendCompare(src, chat, html));
            } catch (Exception e) {
                TickSleuth.LOGGER.warn("[TickSleuth] Comparison failed", e);
                reply(server, lang, () -> src.sendFailure(Component.literal(L.tr("ticksleuth.export.cmp.failed", e.toString()))));
            }
        });
        return 1;
    }

    /** @param whyKey Schlüssel der Begründung, welche Berichte ohne Angabe genommen wurden */
    private record AutoPair(Path before, Path after, String whyKey) {
    }

    /** Worker-Thread: Auswahl für /ticksleuth compare ohne Angabe (siehe {@link #compare}). */
    private static AutoPair autoPair(List<Path> normal) throws java.io.IOException {
        List<Path> lags = ReportFiles.list("lag_");
        List<Path> manual = new ArrayList<>();
        for (Path p : lags.subList(0, Math.min(25, lags.size()))) {
            if (p.getFileName().toString().contains("_client_")) {
                continue;
            }
            JsonObject ev = ReportFiles.read(p).getAsJsonObject("event");
            if (ev != null && ev.has("manual") && ev.get("manual").getAsBoolean()) {
                manual.add(p);
                if (manual.size() == 2) {
                    break;
                }
            }
        }
        boolean manualNewer = manual.size() == 2
                && (normal.isEmpty() || ReportFiles.stamp(manual.get(0)).compareTo(ReportFiles.stamp(normal.get(0))) > 0);
        if (manualNewer) {
            return new AutoPair(manual.get(1), manual.get(0), "ticksleuth.export.cmp.auto_manual");
        }
        if (normal.size() >= 2) {
            return new AutoPair(normal.get(1), normal.get(0), "ticksleuth.export.cmp.auto_normal");
        }
        if (lags.size() >= 2) {
            return new AutoPair(lags.get(1), lags.get(0), "ticksleuth.export.cmp.auto_reports");
        }
        return null;
    }

    private static void sendCompare(CommandSourceStack src, JsonObject c, Path html) {
        JsonObject a = c.getAsJsonObject("a");
        JsonObject b = c.getAsJsonObject("b");
        send(src, Component.literal(L.tr("ticksleuth.export.cmp.header")).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        send(src, Component.literal(L.tr("ticksleuth.export.cmp.before_after", a.get("kindName").getAsString(), time(a),
                b.get("kindName").getAsString(), time(b))).withStyle(ChatFormatting.GRAY));
        send(src, Component.literal(c.get("verdict").getAsString()).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD));
        if (a.has("baselineMspt") && "Server".equals(str(a, "side"))) {
            send(src, Component.literal(L.tr("ticksleuth.export.cmp.baseline", a.get("baselineMspt").getAsDouble(),
                    b.get("baselineMspt").getAsDouble(), a.get("maxTickMs").getAsDouble(), b.get("maxTickMs").getAsDouble()))
                    .withStyle(ChatFormatting.GRAY));
        }
        JsonArray warnings = c.getAsJsonArray("warnings");
        for (JsonElement w : warnings) {
            send(src, Component.literal(" ⚠ " + w.getAsString()).withStyle(ChatFormatting.GOLD));
        }
        send(src, Component.literal(L.tr("ticksleuth.export.cmp.mods")).withStyle(ChatFormatting.WHITE));
        int n = 0;
        for (JsonElement e : c.getAsJsonArray("mods")) {
            JsonObject m = e.getAsJsonObject();
            if (m.get("status").getAsString().equals("same")) {
                continue;
            }
            if (++n > 6) {
                break;
            }
            send(src, changeLine(m.get("name").getAsString(), m));
        }
        if (n == 0) {
            send(src, Component.literal(L.tr("ticksleuth.export.cmp.no_changes")).withStyle(ChatFormatting.GRAY));
        }
        n = 0;
        for (JsonElement e : c.getAsJsonArray("hotspots")) {
            JsonObject h = e.getAsJsonObject();
            if (n++ == 0) {
                send(src, Component.literal(L.tr("ticksleuth.export.cmp.hotspots")).withStyle(ChatFormatting.WHITE));
            }
            if (n > 5) {
                break;
            }
            send(src, changeLine(h.get("label").getAsString(), h).append(Component.literal(" ")).append(WorldCommands.coords(src,
                    h.get("dimension").getAsString(), h.get("x").getAsInt(), h.get("y").getAsInt(), h.get("z").getAsInt())));
        }
        int added = c.getAsJsonArray("modsAdded").size();
        int removed = c.getAsJsonArray("modsRemoved").size();
        int updated = c.getAsJsonArray("modsUpdated").size();
        if (added + removed + updated > 0) {
            send(src, Component.literal(L.tr("ticksleuth.export.cmp.modlist", added, removed, updated)).withStyle(ChatFormatting.GRAY));
        }
        send(src, Component.literal(L.tr("ticksleuth.export.cmp.page")).withStyle(ChatFormatting.GRAY)
                .append(ReportFiles.link(src, html, L.tr("ticksleuth.export.cmp.open"))));
    }

    private static MutableComponent changeLine(String label, JsonObject m) {
        String st = m.get("status").getAsString();
        ChatFormatting col = switch (st) {
            case "better", "gone" -> ChatFormatting.GREEN;
            case "worse", "new" -> ChatFormatting.RED;
            default -> ChatFormatting.GRAY;
        };
        return Component.literal(" " + ReportCompare.statusLabel(st) + " ").withStyle(col)
                .append(Component.literal(label).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(String.format(L.locale(), " %.2f → %.2f ms (%+.2f)", m.get("a").getAsDouble(),
                        m.get("b").getAsDouble(), m.get("delta").getAsDouble())).withStyle(ChatFormatting.GRAY));
    }

    private static String time(JsonObject s) {
        String t = str(s, "start");
        String phase = str(s, "dayPhaseLabel") != null ? str(s, "dayPhaseLabel") : str(s, "dayPhase");
        String game = str(s, "clock") != null ? L.tr("ticksleuth.export.cmp.game_time", str(s, "clock"), phase) : "";
        try {
            return t == null ? game : DateTimeFormatter.ofPattern(L.tr("ticksleuth.export.date_pattern"), L.locale())
                    .withZone(ZoneId.systemDefault()).format(java.time.Instant.parse(t)) + game;
        } catch (RuntimeException e) {
            return t + game;
        }
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : null;
    }

    /** Exporte: höchstens 100 Dateien aufheben (älteste zuerst löschen). */
    private static void pruneExports(Path dir) {
        try (Stream<Path> s = Files.list(dir)) {
            List<Path> files = s.sorted((x, y) -> {
                try {
                    return Files.getLastModifiedTime(y).compareTo(Files.getLastModifiedTime(x));
                } catch (Exception e) {
                    return 0;
                }
            }).toList();
            for (int i = 100; i < files.size(); i++) {
                Files.deleteIfExists(files.get(i));
            }
        } catch (Exception ignored) {
            // nicht kritisch
        }
    }

    private static void send(CommandSourceStack src, Component c) {
        src.sendSuccess(() -> c, false);
    }
}
