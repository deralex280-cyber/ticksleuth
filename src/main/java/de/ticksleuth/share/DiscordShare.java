package de.ticksleuth.share;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.core.TickSleuthWorker;
import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Lang;
import de.ticksleuth.i18n.Txt;
import de.ticksleuth.monitor.LagEvent;
import de.ticksleuth.report.HtmlReport;
import de.ticksleuth.report.LagReportWriter;
import de.ticksleuth.report.ReportCompare;
import de.ticksleuth.report.ReportFiles;
import de.ticksleuth.report.ReportLang;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Teilt Berichte über einen Discord-Webhook (Phase 8b): Embed mit Gesundheitswert, Lag-Arten, Top-3-Problemen mit
 * Empfehlung und Top-5-Mods, dazu die HTML-Ansicht als Anhang. Alles im Hintergrund; vor dem Versand wird der Bericht
 * anonymisiert (Config discord.anonymize, Standard an). Beim ersten Versand ist eine Zustimmung nötig.
 * Teil B: Embed und Anhang in der Sprache des Berichts (Config reports.language), Ergebnisse als {@link Txt} für den Chat.
 */
public final class DiscordShare {

    private static final int RED = 0xEF4444;
    private static final int ORANGE = 0xF59E0B;
    private static final int GREEN = 0x22C55E;

    // automatischer Versand (nur TickSleuth-Worker)
    private static long lastAutoMillis;
    private static String lastAutoKey;

    private DiscordShare() {
    }

    /** Was beim Teilen gesendet wird (für die einmalige Bestätigung, in der Sprache des Spielers). */
    public static List<String> dataDescription() {
        boolean anon = TickSleuthConfig.get(TickSleuthConfig.DISCORD_ANONYMIZE);
        boolean coords = TickSleuthConfig.get(TickSleuthConfig.DISCORD_REMOVE_COORDINATES);
        List<String> l = new ArrayList<>();
        l.add(L.tr("ticksleuth.discord.data.message"));
        l.add(L.tr("ticksleuth.discord.data.attachment"));
        l.add(L.tr(anon ? "ticksleuth.discord.data.anon" : "ticksleuth.discord.data.not_anon"));
        l.add(L.tr(coords ? "ticksleuth.discord.data.coords_removed" : "ticksleuth.discord.data.coords_kept"));
        l.add(L.tr("ticksleuth.discord.data.recipients"));
        return l;
    }

    // =================================================================== Test

    public static CompletableFuture<DiscordClient.Result> sendTest(String url) {
        try (L.Scope ignored = L.use(ReportLang.resolve())) {
            JsonObject embed = new JsonObject();
            embed.addProperty("title", L.tr("ticksleuth.discord.test.title"));
            embed.addProperty("description", L.tr("ticksleuth.discord.test.text"));
            embed.addProperty("color", GREEN);
            footer(embed, "TickSleuth " + TickSleuth.version());
            return DiscordClient.send(url, message(embed), List.of());
        }
    }

    // =================================================================== Bericht

    /**
     * Sendet den neuesten Lag-Bericht (Worker). Ergebnis an {@code done} (beliebiger Thread).
     */
    public static void sendLatest(Consumer<DiscordClient.Result> done) {
        TickSleuthWorker.submit("Discord: report", () -> {
            List<Path> reports = ReportFiles.list("lag_");
            if (reports.isEmpty()) {
                done.accept(new DiscordClient.Result(false, Txt.of("ticksleuth.discord.no_analysis"), 0));
                return;
            }
            sendReport(reports.get(0), null).thenAccept(done);
        });
    }

    /** @param headlineKey Schlüssel einer Zeile über dem Embed oder null */
    private static CompletableFuture<DiscordClient.Result> sendReport(Path file, String headlineKey) {
        String url = DiscordSecrets.url();
        if (url == null) {
            return CompletableFuture.completedFuture(new DiscordClient.Result(false, Txt.of("ticksleuth.discord.not_set_up"), 0));
        }
        try {
            JsonObject raw = ReportFiles.read(file);
            Lang lang = languageOf(raw);
            try (L.Scope ignored = L.use(lang)) {
                JsonObject report = prepared(raw);
                JsonObject embed = reportEmbed(report);
                String base = file.getFileName().toString().replace(".json", "");
                List<DiscordClient.Attachment> files = new ArrayList<>();
                String note = attachHtml("report.html", report, base, files, true, lang);
                if (note != null) {
                    addField(embed, L.tr("ticksleuth.discord.note"), note, false);
                }
                JsonObject msg = message(embed);
                if (headlineKey != null) {
                    msg.addProperty("content", L.tr(headlineKey));
                }
                return DiscordClient.send(url, msg, files);
            }
        } catch (Exception e) {
            TickSleuth.LOGGER.warn("[TickSleuth] Discord report not created: {}", e.toString());
            return CompletableFuture.completedFuture(new DiscordClient.Result(false,
                    Txt.of("ticksleuth.discord.report_failed", e.getClass().getSimpleName()), 0));
        }
    }

    /** Sprache eines Berichts bzw. Vergleichs; ohne Feld (vor Teil B) deutsch. */
    private static Lang languageOf(JsonObject json) {
        String code = str(json, "language");
        return code == null ? Lang.DE : Lang.fromCode(code);
    }

    /** Anonymisiert (falls eingestellt) – auf einer Kopie. */
    private static JsonObject prepared(JsonObject report) {
        if (!TickSleuthConfig.get(TickSleuthConfig.DISCORD_ANONYMIZE)) {
            return report;
        }
        return Anonymizer.anonymize(report, TickSleuthConfig.get(TickSleuthConfig.DISCORD_REMOVE_COORDINATES)).getAsJsonObject();
    }

    /**
     * Hängt die HTML-Ansicht an; ist sie über dem Discord-Limit, wird eine verkleinerte Fassung ohne Aufrufbaum
     * gesendet. @return Hinweis für die Nachricht oder null
     */
    private static String attachHtml(String template, JsonObject data, String base, List<DiscordClient.Attachment> files,
                                     boolean canSlim, Lang lang) throws Exception {
        byte[] html = HtmlReport.render(template, data.toString(), lang).getBytes(StandardCharsets.UTF_8);
        if (html.length <= DiscordClient.MAX_ATTACHMENT_BYTES) {
            files.add(new DiscordClient.Attachment("ticksleuth_" + base + ".html", "text/html; charset=utf-8", html));
            return null;
        }
        if (canSlim) {
            JsonObject slim = data.deepCopy();
            JsonObject prof = slim.has("profile") ? slim.getAsJsonObject("profile") : null;
            JsonObject sampler = prof != null && prof.has("sampler") ? prof.getAsJsonObject("sampler") : null;
            if (sampler != null && sampler.has("threadGroups")) {
                for (JsonElement g : sampler.getAsJsonArray("threadGroups")) {
                    g.getAsJsonObject().remove("callTree");
                }
            }
            if (slim.has("environment")) {
                slim.getAsJsonObject("environment").remove("mods");
            }
            slim.remove("gcPauses");
            html = HtmlReport.render(template, slim.toString(), lang).getBytes(StandardCharsets.UTF_8);
            if (html.length <= DiscordClient.MAX_ATTACHMENT_BYTES) {
                files.add(new DiscordClient.Attachment("ticksleuth_" + base + "_small.html", "text/html; charset=utf-8", html));
                return L.tr("ticksleuth.discord.slim");
            }
        }
        return L.tr("ticksleuth.discord.no_attachment");
    }

    private static JsonObject reportEmbed(JsonObject r) {
        JsonObject ev = obj(r, "event");
        JsonObject as = obj(r, "assessment");
        boolean client = "Client".equals(str(ev, "side"));
        boolean normal = "NORMAL_SAMPLE".equals(str(ev, "kind"));
        int health = as != null && as.has("health") ? as.get("health").getAsInt() : -1;
        String side = L.tr(client ? "ticksleuth.discord.side_client" : "ticksleuth.discord.side_server");
        JsonObject e = new JsonObject();
        String title = normal ? L.tr("ticksleuth.discord.title_normal", side) : L.tr("ticksleuth.discord.title_lag", str(ev, "typeName"), side);
        e.addProperty("title", cut(title + (health >= 0 ? L.tr("ticksleuth.discord.title_health", health) : ""), 256));
        e.addProperty("color", health < 0 ? ORANGE : health >= 75 ? GREEN : health >= 50 ? ORANGE : RED);
        if (str(ev, "start") != null) {
            e.addProperty("timestamp", str(ev, "start"));
        }
        StringBuilder d = new StringBuilder();
        if (client) {
            d.append(L.tr("ticksleuth.discord.fps_line", num(ev, "avgFps"), num(ev, "baselineFps"), (int) num(ev, "maxFrameMs")));
        } else {
            d.append(L.tr("ticksleuth.discord.mspt_line", num(ev, "avgMspt"), num(ev, "baselineMspt"), num(ev, "minTps"),
                    (int) num(ev, "maxTickMs")));
        }
        if (num(ev, "gcPauseMs") > 0) {
            d.append(" · GC ").append((int) num(ev, "gcPauseMs")).append(" ms");
        }
        if (as != null) {
            List<String> types = new ArrayList<>();
            for (JsonElement l : arr(as, "lagTypes")) {
                JsonObject o = l.getAsJsonObject();
                types.add("SPIKE".equals(str(o, "type")) ? str(o, "displayName") + " (" + str(o, "reason") + ")"
                        : str(o, "displayName") + " " + L.pct(num(o, "share")));
            }
            if (!types.isEmpty()) {
                d.append('\n').append(L.tr("ticksleuth.discord.lag_types")).append(' ').append(String.join(" · ", types));
            }
            List<String> notes = new ArrayList<>();
            for (JsonElement n : arr(as, "healthNotes")) {
                if (notes.size() < 3) {
                    notes.add(n.getAsString());
                }
            }
            if (!notes.isEmpty() && health >= 0) {
                d.append('\n').append(L.tr("ticksleuth.discord.deductions")).append(' ').append(String.join(" · ", notes));
            }
        }
        e.addProperty("description", cut(d.toString(), 1200));
        // Top-3-Probleme
        int n = 0;
        String caution = L.tr("ticksleuth.removal.caution");
        for (JsonElement pe : arr(as, "problems")) {
            if (++n > 3) {
                break;
            }
            JsonObject p = pe.getAsJsonObject();
            StringBuilder v = new StringBuilder(cut(str(p, "what"), 300));
            JsonArray actions = arr(p, "actions");
            if (!actions.isEmpty()) {
                v.append("\n➜ ").append(L.shorten(actions.get(0).getAsString(), 350));
            }
            String rw = str(p, "removalWarning");
            if (rw != null && rw.startsWith(caution)) {
                v.append("\n⚠ ").append(cut(rw, 200));
            }
            addField(e, light(str(p, "light")) + " " + cut(str(p, "title"), 200)
                    + (num(p, "share") > 0 ? " (" + L.pct(num(p, "share")) + ")" : ""), v.toString(), false);
        }
        if (n == 0 && as != null) {
            addField(e, L.tr("ticksleuth.discord.no_problems"), L.tr("ticksleuth.discord.no_problems_text"), false);
        }
        // Top-5-Mods
        StringBuilder mods = new StringBuilder();
        int m = 0;
        String unit = L.tr(client ? "ticksleuth.discord.unit_frame" : "ticksleuth.discord.unit_tick");
        for (JsonElement re : arr(as, "ratings")) {
            JsonObject rt = re.getAsJsonObject();
            if (++m > 5) {
                break;
            }
            mods.append(light(str(rt, "light"))).append(' ').append(str(rt, "modName"))
                    .append(" – ").append(L.num(num(rt, "msPerTick"), 2)).append(' ').append(unit)
                    .append(" (").append(L.pct(num(rt, "share"))).append(')')
                    .append(" · ").append(kind(str(rt, "kind"))).append('\n');
        }
        if (mods.length() > 0) {
            addField(e, L.tr("ticksleuth.discord.top_mods"), mods.toString().trim(), false);
        }
        footer(e, "TickSleuth " + TickSleuth.version() + (TickSleuthConfig.get(TickSleuthConfig.DISCORD_ANONYMIZE)
                ? L.tr("ticksleuth.discord.footer_anon") : "") + L.tr("ticksleuth.discord.footer_report"));
        return e;
    }

    // =================================================================== Vergleich

    /** Sendet einen Vergleich (JSON aus /ticksleuth compare, in dessen Sprache). */
    public static void sendCompare(JsonObject compare, String names, Consumer<DiscordClient.Result> done) {
        TickSleuthWorker.submit("Discord: comparison", () -> {
            String url = DiscordSecrets.url();
            if (url == null) {
                done.accept(new DiscordClient.Result(false, Txt.of("ticksleuth.discord.not_set_up"), 0));
                return;
            }
            Lang lang = languageOf(compare);
            try (L.Scope ignored = L.use(lang)) {
                JsonObject c = prepared(compare);
                JsonObject a = c.getAsJsonObject("a");
                JsonObject b = c.getAsJsonObject("b");
                JsonObject e = new JsonObject();
                e.addProperty("title", L.tr("ticksleuth.discord.cmp.title"));
                e.addProperty("color", 0x3B82F6);
                StringBuilder d = new StringBuilder("**").append(str(c, "verdict")).append("**\n")
                        .append(L.tr("ticksleuth.discord.cmp.before", str(a, "kindName"), time(str(a, "start"))))
                        .append('\n').append(L.tr("ticksleuth.discord.cmp.after", str(b, "kindName"), time(str(b, "start"))));
                e.addProperty("description", cut(d.toString(), 1200));
                JsonArray warnings = arr(c, "warnings");
                StringBuilder w = new StringBuilder();
                for (JsonElement x : warnings) {
                    w.append("⚠ ").append(x.getAsString()).append('\n');
                }
                addField(e, L.tr("ticksleuth.discord.cmp.comparability"), w.length() > 0 ? w.toString().trim()
                        : "✅ " + L.tr("ticksleuth.discord.cmp.comparable"), false);
                StringBuilder mods = new StringBuilder();
                int n = 0;
                for (JsonElement x : arr(c, "mods")) {
                    JsonObject o = x.getAsJsonObject();
                    if (isSame(str(o, "status")) || ++n > 6) {
                        continue;
                    }
                    mods.append(arrow(str(o, "status"))).append(' ').append(str(o, "name")).append(change(o)).append('\n');
                }
                addField(e, L.tr("ticksleuth.discord.cmp.mods"), mods.length() > 0 ? mods.toString().trim()
                        : L.tr("ticksleuth.discord.cmp.no_changes"), false);
                StringBuilder hs = new StringBuilder();
                n = 0;
                for (JsonElement x : arr(c, "hotspots")) {
                    JsonObject o = x.getAsJsonObject();
                    if (++n > 4) {
                        break;
                    }
                    hs.append(arrow(str(o, "status"))).append(' ').append(cut(str(o, "label"), 80)).append(change(o)).append('\n');
                }
                if (hs.length() > 0) {
                    addField(e, "Hotspots", hs.toString().trim(), false);
                }
                footer(e, "TickSleuth " + TickSleuth.version() + (TickSleuthConfig.get(TickSleuthConfig.DISCORD_ANONYMIZE)
                        ? L.tr("ticksleuth.discord.footer_anon") : "") + L.tr("ticksleuth.discord.footer_compare"));
                List<DiscordClient.Attachment> files = new ArrayList<>();
                String note = attachHtml("compare.html", c, "compare_" + names, files, false, lang);
                if (note != null) {
                    addField(e, L.tr("ticksleuth.discord.note"), note, false);
                }
                DiscordClient.send(url, message(e), files).thenAccept(done);
            } catch (Exception ex) {
                done.accept(new DiscordClient.Result(false, Txt.of("ticksleuth.discord.cmp.failed", ex.getClass().getSimpleName()), 0));
            }
        });
    }

    /** ": 1,20 → 0,80 ms (besser)" in der aktuellen Sprache. */
    private static String change(JsonObject o) {
        return ": " + L.num(num(o, "a"), 2) + " → " + L.num(num(o, "b"), 2) + " ms (" + ReportCompare.statusLabel(statusId(str(o, "status"))) + ")";
    }

    // =================================================================== automatisch

    /**
     * Nach jedem automatischen Server-Lag-Bericht (Worker, nach dem Schreiben): bei schweren Lags senden – mit
     * Abklingzeit und ohne Wiederholung bei gleicher Hauptursache.
     */
    public static void onAutoReport(LagEvent e) {
        if (!TickSleuthConfig.get(TickSleuthConfig.DISCORD_AUTO_SEND) || e.manual() || e.assessment() == null) {
            return;
        }
        String url = DiscordSecrets.url();
        if (url == null) {
            return;
        }
        if (!DiscordSecrets.consentGiven()) {
            TickSleuth.LOGGER.info("[TickSleuth] Automatic Discord sending waits for the one-time confirmation (/ticksleuth share).");
            return;
        }
        var a = e.assessment();
        boolean severe = a.health() >= 0 && a.health() < 50 || a.problems().stream().anyMatch(p -> p.light() == de.ticksleuth.analysis.Assessment.Light.CRITICAL);
        if (!severe) {
            return;
        }
        long now = System.currentTimeMillis();
        long cooldown = TickSleuthConfig.get(TickSleuthConfig.DISCORD_AUTO_COOLDOWN_MINUTES) * 60_000L;
        String key = a.topProblem() != null ? a.topProblem().key() : e.type().name();
        if (lastAutoMillis != 0 && now - lastAutoMillis < cooldown) {
            return;
        }
        if (key.equals(lastAutoKey) && now - lastAutoMillis < cooldown * 4) {
            TickSleuth.LOGGER.info("[TickSleuth] Same main cause as the last Discord report – not sent again.");
            return;
        }
        lastAutoMillis = now;
        lastAutoKey = key;
        Path file = LagReportWriter.reportDir().resolve(e.reportFile());
        if (!Files.isRegularFile(file)) {
            return;
        }
        sendReport(file, "ticksleuth.discord.auto_headline").thenAccept(r -> {
            if (r.ok()) {
                TickSleuth.LOGGER.info("[TickSleuth] Automatic report sent to Discord.");
            } else {
                TickSleuth.LOGGER.warn("[TickSleuth] Automatic Discord report failed: {}", r.logText());
            }
        });
    }

    // =================================================================== Helfer

    private static JsonObject message(JsonObject embed) {
        JsonObject m = new JsonObject();
        m.addProperty("username", "TickSleuth");
        JsonArray embeds = new JsonArray();
        embeds.add(embed);
        m.add("embeds", embeds);
        JsonObject mentions = new JsonObject();
        mentions.add("parse", new JsonArray()); // niemals @everyone o. Ä. auslösen
        m.add("allowed_mentions", mentions);
        return m;
    }

    private static void addField(JsonObject embed, String name, String value, boolean inline) {
        JsonArray f = embed.has("fields") ? embed.getAsJsonArray("fields") : new JsonArray();
        if (f.size() >= 25) {
            return;
        }
        JsonObject o = new JsonObject();
        o.addProperty("name", cut(name, 256));
        o.addProperty("value", cut(value == null || value.isBlank() ? "–" : value, 1024));
        o.addProperty("inline", inline);
        f.add(o);
        embed.add("fields", f);
    }

    private static void footer(JsonObject embed, String text) {
        JsonObject f = new JsonObject();
        f.addProperty("text", cut(text, 2048));
        embed.add("footer", f);
    }

    private static String light(String l) {
        return "CRITICAL".equals(l) ? "🔴" : "WARN".equals(l) ? "🟠" : "🟢";
    }

    /** Status-Kennung; Vergleiche vor Teil B speicherten deutsche Wörter. */
    private static String statusId(String status) {
        return switch (status == null ? "" : status) {
            case "besser" -> "better";
            case "verschwunden" -> "gone";
            case "schlechter" -> "worse";
            case "neu" -> "new";
            case "gleich" -> "same";
            default -> status;
        };
    }

    private static boolean isSame(String status) {
        return "same".equals(statusId(status));
    }

    private static String arrow(String status) {
        return switch (statusId(status) == null ? "" : statusId(status)) {
            case "better", "gone" -> "🟢";
            case "worse", "new" -> "🔴";
            default -> "⚪";
        };
    }

    private static String kind(String k) {
        String key = "ticksleuth.kind." + (k == null ? "general" : k.toLowerCase(Locale.ROOT));
        return L.has(key) ? L.tr(key) : L.tr("ticksleuth.kind.general");
    }

    private static String time(String iso) {
        try {
            return iso == null ? "" : DateTimeFormatter.ofPattern(L.tr("ticksleuth.discord.date_pattern"), L.locale())
                    .withZone(ZoneId.systemDefault()).format(Instant.parse(iso));
        } catch (RuntimeException e) {
            return iso;
        }
    }

    private static String cut(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

    private static JsonObject obj(JsonObject o, String k) {
        return o != null && o.has(k) && o.get(k).isJsonObject() ? o.getAsJsonObject(k) : null;
    }

    private static JsonArray arr(JsonObject o, String k) {
        return o != null && o.has(k) && o.get(k).isJsonArray() ? o.getAsJsonArray(k) : new JsonArray();
    }

    private static String str(JsonObject o, String k) {
        return o != null && o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : null;
    }

    private static double num(JsonObject o, String k) {
        try {
            return o != null && o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsDouble() : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
