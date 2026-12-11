package de.ticksleuth.report;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Lang;
import de.ticksleuth.i18n.Txt;
import de.ticksleuth.analysis.ModCost;
import de.ticksleuth.analysis.ProfileResult;
import de.ticksleuth.analysis.TypeCost;
import de.ticksleuth.sampler.SamplerResult;
import de.ticksleuth.instrument.Category;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.core.TickSleuthWorker;
import de.ticksleuth.environment.EnvironmentService;
import de.ticksleuth.environment.ModEntry;
import de.ticksleuth.environment.StaticEnvironment;
import de.ticksleuth.monitor.GcMonitor;
import de.ticksleuth.monitor.LagEvent;
import de.ticksleuth.monitor.LagType;
import de.ticksleuth.monitor.ServerTickMonitor;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Speichert automatische Lag-Berichte als JSON in config/ticksleuth/reports/.
 * <p>
 * Die Daten werden vom Aufrufer (Server-/Render-Thread) bereits kopiert übergeben; Aufbau und
 * Schreiben der Datei laufen im Hintergrund-Thread. Danach werden alte Berichte über der
 * konfigurierten Höchstzahl gelöscht. Das Format wird in Phase 8 (HTML/JSON-Export) erweitert;
 * {@code formatVersion} kennzeichnet die Struktur.
 */
public final class LagReportWriter {

    private static final DateTimeFormatter FILE_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).withZone(ZoneId.systemDefault());
    /** Kompakt (ohne Einrückung): Aufrufbäume sind tief verschachtelt, eingerückt würde die Datei ein Vielfaches groß. */
    /**
     * Texte ({@link Txt}) werden in der Sprache des schreibenden Threads (= Berichtssprache, siehe {@link #write}) als
     * einfache Zeichenketten geschrieben – das JSON bleibt so lesbar und mit älteren Berichten vergleichbar.
     */
    static final Gson GSON = new GsonBuilder().disableHtmlEscaping()
            .registerTypeAdapter(Txt.class, (com.google.gson.JsonSerializer<Txt>) (src, type, ctx) -> new com.google.gson.JsonPrimitive(src.get()))
            .registerTypeAdapter(de.ticksleuth.analysis.WorldAnalysis.Rec.class, (com.google.gson.JsonSerializer<de.ticksleuth.analysis.WorldAnalysis.Rec>)
                    (src, type, ctx) -> new com.google.gson.JsonPrimitive(src.text().get()))
            .create();

    private LagReportWriter() {
    }

    /** @return Ordner der Berichte (config/ticksleuth/reports) */
    public static Path reportDir() {
        return FMLPaths.CONFIGDIR.get().resolve("ticksleuth").resolve("reports");
    }

    /** @return Dateiname einer gespeicherten Normal-Stichprobe, z. B. normal_2026-11-26_15-00-00_server.json */
    public static String normalFileName(Instant start) {
        return "normal_" + FILE_TIME.format(start) + "_server.json";
    }

    /** @return Dateiname für einen Bericht, z. B. lag_2026-11-25_19-40-12_server_spike.json */
    public static String fileName(Instant start, String side, LagType type) {
        return "lag_" + FILE_TIME.format(start) + "_" + side + "_" + type.name().toLowerCase(Locale.ROOT) + ".json";
    }

    /**
     * Schreibt einen Bericht im Hintergrund.
     *
     * @param event    das Lag-Ereignis
     * @param timeline Sekunden-Verlauf des Servers oder null (Client-Bericht)
     * @param gcEvents GC-Pausen im Zeitraum
     */
    public static void submit(LagEvent event, ServerTickMonitor.ServerTimeline timeline, List<GcMonitor.GcEvent> gcEvents) {
        submit(event, timeline, null, gcEvents);
    }

    /**
     * Wie {@link #submit(LagEvent, ServerTickMonitor.ServerTimeline, List)}, zusätzlich mit
     * Client-Verlauf (FPS pro Sekunde, längstes Bild pro Sekunde in ms).
     */
    public static void submit(LagEvent event, ServerTickMonitor.ServerTimeline timeline, int[][] clientTimeline,
                              List<GcMonitor.GcEvent> gcEvents) {
        TickSleuthWorker.submit("Lag report", () -> write(event, timeline, clientTimeline, gcEvents));
    }

    /** Eingaben eines Berichts, damit er in einer anderen Sprache neu geschrieben werden kann (Export durch einen Spieler). */
    private record Source(LagEvent event, ServerTickMonitor.ServerTimeline timeline, int[][] clientTimeline,
                          List<GcMonitor.GcEvent> gcEvents) {
    }

    /** Die letzten Berichte dieser Sitzung (Dateiname → Eingaben); die Ereignisse hält LagHistory ohnehin im Speicher. */
    private static final java.util.Map<String, Source> RECENT = java.util.Collections.synchronizedMap(
            new java.util.LinkedHashMap<>(32, 0.75f, false) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, Source> eldest) {
                    return size() > 30;
                }
            });

    private static void write(LagEvent event, ServerTickMonitor.ServerTimeline timeline, int[][] clientTimeline,
                              List<GcMonitor.GcEvent> gcEvents) {
        // Phase 10, Teil B: ein Bericht hat EINE Sprache (Texte, Bewertung) – die der Config reports.language bzw. automatisch
        Lang lang = ReportLang.resolve();
        RECENT.put(event.reportFile(), new Source(event, timeline, clientTimeline, gcEvents));
        try (L.Scope ignored = L.use(lang)) {
            writeIn(lang, event, timeline, clientTimeline, gcEvents);
        }
    }

    /**
     * Teil B: Bericht dieser Sitzung in einer anderen Sprache (Export, den ein Spieler auslöst – in seiner TickSleuth-Sprache).
     * Nur im TickSleuth-Worker aufrufen.
     *
     * @return JSON-Text oder null, wenn der Bericht nicht mehr im Speicher ist (älter bzw. aus einer früheren Sitzung)
     */
    public static String render(String reportFile, Lang lang) {
        Source src = RECENT.get(reportFile);
        if (src == null) {
            return null;
        }
        try (L.Scope ignored = L.use(lang)) {
            return GSON.toJson(build(lang, src.event(), src.timeline(), src.clientTimeline(), src.gcEvents()));
        }
    }

    private static void writeIn(Lang lang, LagEvent event, ServerTickMonitor.ServerTimeline timeline, int[][] clientTimeline,
                                List<GcMonitor.GcEvent> gcEvents) {
        JsonObject root = build(lang, event, timeline, clientTimeline, gcEvents);
        save(event, root);
    }

    private static JsonObject build(Lang lang, LagEvent event, ServerTickMonitor.ServerTimeline timeline, int[][] clientTimeline,
                                    List<GcMonitor.GcEvent> gcEvents) {
        JsonObject root = new JsonObject();
        root.addProperty("formatVersion", 1);
        root.addProperty("ticksleuthVersion", TickSleuth.version());
        root.addProperty("language", lang.code());
        root.add("event", eventJson(event));
        root.add("environment", environmentJson());
        if (timeline != null) {
            root.add("serverTimeline", serverTimelineJson(timeline));
        }
        if (clientTimeline != null) {
            JsonObject c = new JsonObject();
            c.add("fps", array(clientTimeline[0]));
            c.add("maxFrameMs", array(clientTimeline[1]));
            root.add("clientTimeline", c);
        }
        if (event.profile() != null) {
            root.add("profile", profileJson(event.profile()));
        }
        if (event.assessment() != null) {
            // Phase 7: Bewertung (Lag-Arten, Ampel pro Mod, Probleme mit Empfehlungen, Gesundheitswert)
            try {
                root.add("assessment", GSON.toJsonTree(event.assessment()));
            } catch (RuntimeException ex) {
                root.addProperty("assessmentError", ex.toString());
            }
        }
        JsonArray gcs = new JsonArray();
        for (GcMonitor.GcEvent gc : gcEvents) {
            JsonObject g = new JsonObject();
            g.addProperty("time", Instant.ofEpochMilli(gc.epochMillis()).toString());
            g.addProperty("collector", gc.gcName());
            g.addProperty("action", gc.action());
            g.addProperty("cause", gc.cause());
            g.addProperty("durationMs", gc.durationMs());
            g.addProperty("heapBeforeMb", gc.heapBefore() / (1024 * 1024));
            g.addProperty("heapAfterMb", gc.heapAfter() / (1024 * 1024));
            g.addProperty("heapMaxMb", gc.heapMax() / (1024 * 1024));
            gcs.add(g);
        }
        root.add("gcPauses", gcs);
        return root;
    }

    private static void save(LagEvent event, JsonObject root) {
        Path dir = reportDir();
        try {
            Files.createDirectories(dir);
            Path file = dir.resolve(event.reportFile());
            try (Writer w = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                GSON.toJson(root, w);
            }
            if (file.getFileName().toString().startsWith("normal_")) {
                TickSleuth.LOGGER.debug("[TickSleuth] Normal sample saved: {}", file);
            } else {
                TickSleuth.LOGGER.info("[TickSleuth] Report saved: {}", file);
            }
            // Phase 8: optional zu jedem automatischen Bericht auch die HTML-Ansicht
            if (TickSleuthConfig.get(TickSleuthConfig.AUTO_HTML) && !file.getFileName().toString().startsWith("normal_")) {
                try {
                    HtmlReport.writeFor(file, HtmlReport.htmlPath(file));
                } catch (IOException | RuntimeException ex) {
                    TickSleuth.LOGGER.warn("[TickSleuth] HTML report not created: {}", ex.toString());
                }
            }
            prune(dir);
        } catch (IOException e) {
            TickSleuth.LOGGER.error("[TickSleuth] Could not save the report", e);
        }
    }

    private static JsonObject eventJson(LagEvent e) {
        JsonObject o = new JsonObject();
        o.addProperty("id", e.id());
        o.addProperty("start", e.start().toString());
        o.addProperty("durationSeconds", e.durationSeconds());
        o.addProperty("type", e.type().name());
        o.addProperty("typeName", e.type().displayName());
        o.addProperty("side", e.side());
        o.addProperty("manual", e.manual());
        o.addProperty("trigger", e.trigger() != null ? e.trigger().get() : "");
        o.addProperty("kind", e.profile() != null ? e.profile().kind().name() : e.manual() ? "MANUAL" : "LAG");
        o.addProperty("lagSeconds", e.lagSeconds());
        if (e.loadingPhase()) {
            o.addProperty("loadingPhaseSeconds", e.loadingSeconds()); // 1.0.1: Ladephase nach dem Weltbeitritt, nicht bewertet
        }
        if ("Server".equals(e.side())) {
            o.addProperty("avgMspt", round(e.avgMspt()));
            o.addProperty("peakMspt", round(e.peakMspt()));
            o.addProperty("maxTickMs", e.maxTickMs());
            o.addProperty("minTps", round(e.minTps()));
            o.addProperty("baselineMspt", round(e.baselineMspt()));
        } else {
            o.addProperty("avgFps", round(e.avgFps()));
            o.addProperty("minFps", round(e.minFps()));
            o.addProperty("baselineFps", round(e.baselineFps()));
            o.addProperty("maxFrameMs", e.maxFrameMs());
        }
        o.addProperty("gcCount", e.gcCount());
        o.addProperty("gcPauseMs", e.gcPauseMs());
        o.addProperty("maxGcPauseMs", e.maxGcPauseMs());
        o.addProperty("heapAfterGcPercent", e.heapAfterGcPercent());
        return o;
    }

    private static JsonObject profileJson(ProfileResult p) {
        JsonObject o = new JsonObject();
        o.addProperty("kind", p.kind().name());
        o.addProperty("durationSeconds", round(p.durationSeconds()));
        o.addProperty("ticks", p.ticks());
        o.addProperty("avgTickMs", round(p.avgTickMs()));
        o.addProperty("unit", p.unit());
        o.addProperty("serverThreadMsPerTick", round(p.loadMsPerTick()));
        o.addProperty("betweenTicksMsPerTick", round(p.betweenTicksMsPerTick()));
        o.addProperty("instrumentedMsPerTick", round(p.measuredMsPerTick()));
        o.addProperty("unattributedShare", round(p.unattributedShare()));
        o.addProperty("unattributedShareInstrumentationOnly", round(p.instrUnattributedShare()));
        if (!Double.isNaN(p.samplerUnattributedShare())) {
            o.addProperty("unattributedShareWithSampler", round(p.samplerUnattributedShare()));
        }
        JsonObject oh = new JsonObject();
        oh.addProperty("note", "Estimated: instrumentation (measurement points × calibrated cost) + interruption of the "
                + "server thread by the sampler. Measured: last self-test (/ticksleuth selftest).");
        oh.addProperty("instrumentationMsPerTick", round(p.overhead().instrMsPerTick()));
        oh.addProperty("samplerPauseMsPerTick", round(p.overhead().samplerPauseMsPerTick()));
        oh.addProperty("samplerCpuPercentOfOneCore", round(p.overhead().samplerCpuPercent()));
        oh.addProperty("estimatedPercentOfMspt", round(p.overhead().estimatedPercent()));
        if (!Double.isNaN(p.overhead().measuredPercent())) {
            oh.addProperty("measuredPercentOfMspt", round(p.overhead().measuredPercent()));
            oh.addProperty("measuredNormalSamples", p.overhead().measuredSamples());
        }
        o.add("overhead", oh);
        o.addProperty("normalSampleAgeSeconds", p.normalAgeSeconds());
        if (p.mainCause() != null) {
            JsonObject c = new JsonObject();
            c.addProperty("mod", p.mainCause().mod().id());
            c.addProperty("name", p.mainCause().mod().displayName());
            c.addProperty("msPerTick", round(p.mainCause().bestMs()));
            c.addProperty("share", round(p.mainCause().bestShare()));
            c.addProperty("reason", p.mainCauseReason() != null ? p.mainCauseReason().get() : "");
            if (p.mainCauseDetail() != null) {
                c.addProperty("detail", p.mainCauseDetail().get());
            }
            o.add("mainCause", c);
        }
        JsonArray mods = new JsonArray();
        for (ModCost m : p.mods()) {
            JsonObject j = new JsonObject();
            j.addProperty("mod", m.mod().id());
            j.addProperty("name", m.mod().displayName());
            if (m.mod().bundled()) {
                // 1.0.1: mitgelieferte Mod – Anzeigename mit Zusatz, "baseName" ist der Schlüssel der Sampler-Töpfe ("Mod: …")
                j.addProperty("baseName", m.mod().name());
                JsonArray by = new JsonArray();
                m.mod().bundledBy().forEach(by::add);
                j.add("bundledBy", by);
            }
            j.addProperty("causedMsPerTick", round(m.bestMs()));
            j.addProperty("causedShare", round(m.bestShare()));
            j.addProperty("instrumentedMsPerTick", round(m.msPerTick()));
            if (m.hasSampler()) {
                j.addProperty("samplerSelfMsPerTick", round(m.samplerSelfMs()));
                j.addProperty("samplerTotalMsPerTick", round(m.samplerTotalMs()));
                j.addProperty("samplerCausedMsPerTick", round(m.samplerCulpritMs()));
                j.addProperty("samplerViaMixinMsPerTick", round(m.samplerViaMixinMs()));
                j.addProperty("samplerWrappedMsPerTick", round(m.samplerWrappedMs()));
                JsonArray methods = new JsonArray();
                for (SamplerResult.MethodCost mc : m.topMethods()) {
                    JsonObject mj = new JsonObject();
                    mj.addProperty("method", mc.method());
                    mj.addProperty("msPerTick", round(mc.ms()));
                    if (mc.mixinFrom() != null) {
                        mj.addProperty("viaMixinOf", mc.mixinFrom());
                    }
                    methods.add(mj);
                }
                j.add("topMethods", methods);
            }
            if (!Double.isNaN(m.normalBestMs())) {
                j.addProperty("normalCausedMsPerTick", round(m.normalBestMs()));
                j.addProperty("deltaMsPerTick", round(m.deltaMsPerTick()));
            }
            JsonObject cats = new JsonObject();
            for (Category c : Category.values()) {
                double v = m.categoryMsPerTick()[c.ordinal()];
                if (v > 0) {
                    cats.addProperty(c.name(), round(v));
                }
            }
            j.add("byCategory", cats);
            j.addProperty("typeCount", m.typeCount());
            mods.add(j);
        }
        o.add("mods", mods);
        JsonArray types = new JsonArray();
        for (TypeCost t : p.types()) {
            JsonObject j = new JsonObject();
            j.addProperty("id", t.id());
            j.addProperty("category", t.category().name());
            j.addProperty("mod", t.mod().id());
            j.addProperty("msPerTick", round(t.msPerTick()));
            j.addProperty("instancesPerTick", round(t.instancesPerTick()));
            j.addProperty("microsPerInstance", round(t.microsPerCall()));
            j.addProperty("maxMs", round(t.maxMs()));
            if (!t.mixinMods().isEmpty()) {
                JsonArray mx = new JsonArray();
                t.mixinMods().forEach(k -> mx.add(k.id()));
                j.add("mixinsFrom", mx);
            }
            types.add(j);
        }
        o.add("types", types);
        JsonObject dims = new JsonObject();
        p.dimensionMsPerTick().forEach((k, v) -> dims.addProperty(k, round(v)));
        o.add("dimensionsMsPerTick", dims);
        if (p.sampler() != null) {
            o.add("sampler", samplerJson(p.sampler(), Math.max(1, p.ticks())));
        }
        if (p.world() != null) {
            // Phase 6: Dimensionen, Hotspots, Ticket-Quellen, Weltgenerierung (Records → JSON über Gson)
            try {
                JsonObject w = GSON.toJsonTree(p.world()).getAsJsonObject();
                w.addProperty("note", "ms per server tick; worldgen: ms CPU over the window (all threads); "
                        + "hotspots: x/y/z = block coordinates of the cost-weighted center");
                o.add("world", w);
            } catch (RuntimeException e) {
                o.addProperty("worldError", e.toString());
            }
        }
        if (p.render() != null) {
            // Phase 9: Aufschlüsselung der Bildzeit (Client)
            try {
                JsonObject r = GSON.toJsonTree(p.render()).getAsJsonObject();
                r.addProperty("note", "ms per frame; chunkBuildCores = busy cores of the chunk build threads; particle time split "
                        + "by the number of particles per mod");
                o.add("render", r);
            } catch (RuntimeException e) {
                o.addProperty("renderError", e.toString());
            }
        }
        return o;
    }

    /** Sampler-Rohdaten: pro Thread-Gruppe Mods, Töpfe, Wartegründe und gekürzter Aufrufbaum. */
    private static JsonObject samplerJson(SamplerResult s, int ticks) {
        JsonObject o = new JsonObject();
        o.addProperty("backend", s.backend() != null ? s.backend().get() : "");
        o.addProperty("intervalMs", s.intervalMs());
        o.addProperty("durationSeconds", round(s.durationSeconds()));
        o.addProperty("probeCalls", s.probeCalls());
        o.addProperty("probeMs", round(s.probeNanos() / 1e6));
        o.addProperty("samplerCpuMs", round(s.samplerCpuMs()));
        o.addProperty("note", "Times in ms over the whole window (samples × period, extrapolated for the server thread); 'perTick' = divided by server ticks; resolutionMs = weight of one sample.");
        JsonArray groups = new JsonArray();
        for (SamplerResult.GroupResult g : s.groups()) {
            JsonObject gj = new JsonObject();
            gj.addProperty("name", g.name());
            gj.addProperty("label", de.ticksleuth.i18n.Labels.threadGroup(g.name()));
            gj.addProperty("threads", g.threads());
            gj.addProperty("samples", g.samples());
            gj.addProperty("busyMs", round(g.busyMs()));
            gj.addProperty("waitMs", round(g.waitMs()));
            gj.addProperty("idleMs", round(g.idleMs()));
            gj.addProperty("resolutionMs", round(g.resolutionMs()));
            if (g.name().equals(de.ticksleuth.sampler.ThreadGroups.SERVER)) {
                gj.addProperty("inTickMs", round(g.inTickMs()));
                gj.addProperty("betweenTicksMs", round(g.betweenTicksMs()));
                gj.addProperty("unattributedInTickMs", round(g.unattributedInTickMs()));
            }
            JsonObject buckets = new JsonObject();
            g.buckets().forEach((k, v) -> buckets.addProperty(k, round(v)));
            gj.add("buckets", buckets);
            JsonArray mods = new JsonArray();
            for (SamplerResult.ModSample m : g.mods()) {
                if (m.totalMs() <= 0 && m.culpritMs() <= 0) {
                    continue;
                }
                JsonObject mj = new JsonObject();
                mj.addProperty("mod", m.mod().id());
                mj.addProperty("selfMs", round(m.selfMs()));
                mj.addProperty("totalMs", round(m.totalMs()));
                mj.addProperty("causedMs", round(m.culpritMs()));
                mj.addProperty("viaMixinMs", round(m.viaMixinMs()));
                mj.addProperty("wrappedMs", round(m.wrappedMs()));
                mods.add(mj);
            }
            gj.add("mods", mods);
            JsonArray waits = new JsonArray();
            for (SamplerResult.WaitCost w : g.waits()) {
                JsonObject wj = new JsonObject();
                wj.addProperty("reason", w.label());
                wj.addProperty("waiter", w.waiter());
                wj.addProperty("initiator", w.initiator().id());
                wj.addProperty("ms", round(w.ms()));
                wj.addProperty("inTickMs", round(w.inTickMs()));
                wj.addProperty("msPerTick", round(w.ms() / ticks));
                waits.add(wj);
            }
            gj.add("waits", waits);
            gj.add("callTree", treeJson(g.tree()));
            groups.add(gj);
        }
        o.add("threadGroups", groups);
        return o;
    }

    private static JsonObject treeJson(SamplerResult.TreeNode n) {
        JsonObject o = new JsonObject();
        o.addProperty("f", n.frame());
        if (n.mod() != null) {
            o.addProperty("mod", n.mod());
        }
        if (n.mixinFrom() != null) {
            o.addProperty("mixin", n.mixinFrom());
        }
        o.addProperty("ms", round(n.totalMs()));
        if (n.selfMs() > 0) {
            o.addProperty("self", round(n.selfMs()));
        }
        if (!n.children().isEmpty()) {
            JsonArray c = new JsonArray();
            n.children().forEach(ch -> c.add(treeJson(ch)));
            o.add("c", c);
        }
        return o;
    }

    private static JsonObject environmentJson() {
        JsonObject o = new JsonObject();
        StaticEnvironment env = EnvironmentService.staticEnvironment();
        if (env == null) {
            return o;
        }
        o.addProperty("minecraft", env.minecraftVersion());
        o.addProperty("neoforge", env.neoForgeVersion());
        o.addProperty("side", env.physicalSide());
        o.addProperty("java", env.javaVersion() + " (" + env.javaVendor() + ")");
        o.addProperty("gc", env.gcDisplayName());
        JsonArray args = new JsonArray();
        env.relevantJvmArguments().forEach(args::add);
        o.add("jvmArguments", args);
        o.addProperty("os", env.osName());
        o.addProperty("cpu", env.cpuModel());
        o.addProperty("cpuThreads", env.logicalCores());
        o.addProperty("cpuThreadsUsable", env.usableThreads());
        o.addProperty("ramTotalMb", env.totalRamBytes() / (1024 * 1024));
        o.addProperty("heapMaxMb", Runtime.getRuntime().maxMemory() / (1024 * 1024));
        JsonArray mods = new JsonArray();
        for (ModEntry m : env.mods()) {
            mods.add(m.modId() + " " + m.version());
        }
        o.add("mods", mods);
        return o;
    }

    private static JsonObject serverTimelineJson(ServerTickMonitor.ServerTimeline t) {
        JsonObject o = new JsonObject();
        o.addProperty("note", "One entry per second, oldest first; microseconds (µs) or ms as named.");
        o.add("avgMsptMicros", array(t.avgMsptMicros()));
        o.add("maxTickMicros", array(t.maxTickMicros()));
        o.add("ticks", array(t.ticks()));
        o.add("elapsedMicros", array(t.elapsedMicros()));
        o.add("gcPauseMs", array(t.gcPauseMs()));
        return o;
    }

    private static JsonArray array(int[] values) {
        JsonArray a = new JsonArray(values.length);
        for (int v : values) {
            a.add(v);
        }
        return a;
    }

    private static double round(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    /** Löscht die ältesten Berichte über der konfigurierten Höchstzahl. */
    /** Löscht alte Berichte (Lag-Berichte und Normal-Stichproben getrennt), mit zugehöriger HTML-Datei. */
    private static void prune(Path dir) throws IOException {
        prune(dir, "lag_", TickSleuthConfig.get(TickSleuthConfig.MAX_REPORTS));
        prune(dir, "normal_", TickSleuthConfig.get(TickSleuthConfig.MAX_NORMAL_REPORTS));
    }

    private static void prune(Path dir, String prefix, int max) throws IOException {
        List<Path> files;
        try (Stream<Path> s = Files.list(dir)) {
            files = s.filter(p -> {
                        String n = p.getFileName().toString();
                        return n.startsWith(prefix) && n.endsWith(".json");
                    })
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                    .toList();
        }
        for (int i = max; i < files.size(); i++) {
            Files.deleteIfExists(files.get(i));
            Files.deleteIfExists(HtmlReport.htmlPath(files.get(i)));
        }
    }
}
