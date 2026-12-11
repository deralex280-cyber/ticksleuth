package de.ticksleuth.analysis;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.analysis.Assessment.Confidence;
import de.ticksleuth.analysis.Assessment.Kind;
import de.ticksleuth.analysis.Assessment.LagShare;
import de.ticksleuth.analysis.Assessment.Light;
import de.ticksleuth.analysis.Assessment.ModRating;
import de.ticksleuth.analysis.Assessment.Problem;
import de.ticksleuth.api.AnalysisContext;
import de.ticksleuth.api.TickSleuthApi;
import de.ticksleuth.api.Recommendation;
import de.ticksleuth.api.RecommendationProvider;
import de.ticksleuth.attribution.ModKey;
import de.ticksleuth.attribution.ModResolver;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.environment.EnvironmentWarning;
import de.ticksleuth.environment.KnownMods;
import de.ticksleuth.environment.ModEntry;
import de.ticksleuth.environment.StaticEnvironment;
import de.ticksleuth.environment.VanillaSettings;
import de.ticksleuth.environment.WorldSnapshot;
import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Labels;
import de.ticksleuth.instrument.Category;
import de.ticksleuth.monitor.LagEvent;
import de.ticksleuth.monitor.LagType;
import de.ticksleuth.sampler.SamplerResult;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Phase 7: macht aus allen Messdaten eines Fensters eine verständliche Aussage – Lag-Arten mit
 * Anteil, Ampel pro Mod (ineffizient / zu viel / nur Spitzen / erwartbar), konkrete Probleme mit
 * Ort und Empfehlung (mildeste Lösung zuerst, Warnung bei Mods mit eigenen Inhalten) und den
 * Modpack-Gesundheitswert. Läuft im TickSleuth-Worker auf unveränderlichen Daten.
 * <p>
 * Die Ampel-Schwellen hängen am festen 50-ms-Tick-Budget (gilt auf jeder Hardware gleich) und am
 * Anteil an der Server-Thread-Zeit; auf schwacher Hardware (≤ 4 Threads oder < 8 GB RAM) sind sie
 * 30 % strenger, weil dort weniger Reserve für Weltgenerierung, GC und andere Threads bleibt.
 */
public final class Assessor {

    private static final double TICK_BUDGET_MS = 50.0;

    /**
     * Letzter Ausweg "Mod entfernen" – bei mitgelieferten Mods (Jar-in-Jar in anderen Mods, 1.0.1) nicht möglich: dann den
     * Hinweis, dass sie in anderen Mods steckt und den Autoren gemeldet werden sollte.
     */
    static String removeLast(ModKey mod) {
        return mod.bundled() ? L.tr("ticksleuth.advice.bundled_remove", mod.name(), L.joinLimited(mod.bundledBy(), 3))
                : L.tr("ticksleuth.advice.remove_last");
    }
    /** Kosten pro Instanz und Tick, ab denen eine Entity bzw. Block Entity als teuer gilt (µs). */
    private static final double EXPENSIVE_ENTITY_US = 300;
    private static final double EXPENSIVE_BLOCK_ENTITY_US = 50;
    private static final int MANY_ENTITIES = 40;
    private static final int MANY_BLOCK_ENTITIES = 100;
    private static final double SPIKE_SINGLE_MS = 50;
    private static final int MAX_RATINGS = 30;
    private static final int MAX_PROBLEMS = 12;

    private Assessor() {
    }

    /**
     * Reihenfolge der Probleme: Ampel, dann Anteil. Ticket-Quellen ("hält Chunks geladen") überlappen meist
     * mit einem Hotspot an derselben Stelle – bei ähnlichem Anteil geht der konkretere Hotspot vor.
     */
    private static final Comparator<Problem> PROBLEM_ORDER = Comparator.comparing((Problem x) -> -x.light().ordinal())
            .thenComparing(x -> -(x.share() * (x.key().startsWith("chunks:") ? 0.85 : 1.0)));

    /** Ampel-Schwellen eines Fensters. */
    private record Thresholds(double warnShare, double critShare, double warnMs, double critMs, boolean weakHardware) {
        Light light(double ms, double share) {
            if (share >= critShare && ms >= critMs) {
                return Light.CRITICAL;
            }
            if (share >= warnShare && ms >= warnMs) {
                return Light.WARN;
            }
            return Light.OK;
        }

        String text(String unit) {
            return L.tr("ticksleuth.assess.thresholds", warnShare * 100, warnMs, unit, critShare * 100, critMs, unit,
                    weakHardware ? L.tr("ticksleuth.assess.thresholds_weak") : "");
        }
    }

    private static Thresholds thresholds(StaticEnvironment env, double budgetMs) {
        boolean weak = env != null && (env.usableThreads() <= 4
                || (env.totalRamBytes() > 0 && env.totalRamBytes() < 8L * 1024 * 1024 * 1024));
        double f = weak ? 0.7 : 1.0;
        double warn = TickSleuthConfig.get(TickSleuthConfig.RATING_WARN_PERCENT) / 100.0;
        double crit = TickSleuthConfig.get(TickSleuthConfig.RATING_CRITICAL_PERCENT) / 100.0;
        return new Thresholds(warn * f, crit * f, budgetMs * 0.05 * f, budgetMs * 0.15 * f, weak);
    }

    // ======================================================================= Server

    /**
     * @param event    das Ereignis (vorläufige Lag-Art, GC, längster Tick)
     * @param p        Mod-Zuordnung (nicht null)
     * @param env      statische Umgebung oder null
     * @param warnings Umgebungswarnungen (RAM, JVM, Distanzen …)
     * @param world    Welt-Kennzahlen (Distanzen) oder null
     */
    public static Assessment assessServer(LagEvent event, ProfileResult p, StaticEnvironment env,
                                          List<EnvironmentWarning> warnings, WorldSnapshot world) {
        Thresholds th = thresholds(env, TICK_BUDGET_MS);
        double load = Math.max(0.001, p.loadMsPerTick());
        WorldAnalysis w = p.world();
        List<String> dims = w != null ? w.dimensions().stream().map(WorldAnalysis.DimensionCost::id).toList() : List.of();

        List<LagShare> lagTypes = serverLagTypes(event, p, load);
        if (event.loadingPhase()) {
            return loadingAssessment(event, p, lagTypes, warnings, th);
        }
        List<ModRating> ratings = ratings(p, event.maxTickMs(), th, p.unitLabel());
        List<Problem> problems = new ArrayList<>();
        if (w != null) {
            hotspotProblems(p, w, th, load, problems);
            dimensionProblems(w, th, load, problems);
            worldgenProblems(p, w, lagTypes, env, world, problems);
        }
        modProblems(p, ratings, dims, problems);
        gcProblems(event, lagTypes, warnings, env, problems);
        environmentProblems(warnings, problems);
        providerProblems("Server", p, lagTypes, env, problems);
        // Phase 9b: Sicht-/Simulationsweite kurz vor oder während des Lags erhöht?
        double rise = event.baselineMspt() > 0 && event.avgMspt() > 0
                ? Math.max(0, (event.avgMspt() - event.baselineMspt()) / event.avgMspt()) : 0;
        dropDuplicateEnvironment(SettingsChangeProblems.add(event, p, env, de.ticksleuth.environment.SettingsChanges.Side.SERVER,
                rise, problems), problems);
        problems.sort(PROBLEM_ORDER);
        if (problems.size() > MAX_PROBLEMS) {
            problems = new ArrayList<>(problems.subList(0, MAX_PROBLEMS));
        }
        List<String> notes = new ArrayList<>();
        int health = health(event, p, ratings, problems, warnings, w, load, notes);
        return new Assessment(List.copyOf(lagTypes), List.copyOf(ratings), List.copyOf(problems), health, List.copyOf(notes),
                th.text(p.unitLabel()));
    }

    private static List<LagShare> serverLagTypes(LagEvent e, ProfileResult p, double load) {
        List<LagShare> out = new ArrayList<>();
        WorldAnalysis w = p.world();
        double used = 0;
        // Garbage Collection: Anteil der Fensterzeit, in der die JVM pausierte
        double windowMs = Math.max(1, e.durationSeconds() * 1000.0);
        double gc = Math.min(1, e.gcPauseMs() / windowMs);
        if (gc >= 0.03 || e.type() == LagType.GC) {
            out.add(share(LagType.GC, gc, L.tr("ticksleuth.lagshare.gc", e.gcPauseMs(), e.durationSeconds())
                    + (e.heapAfterGcPercent() > 0 ? L.tr("ticksleuth.lagshare.gc_heap", e.heapAfterGcPercent()) : "")));
        }
        // Warten auf Chunks: Weltgenerierung oder Chunk-IO
        if (w != null && w.chunkWaitMs() / load >= 0.05) {
            boolean generating = w.worldgen() != null && (!w.worldgen().features().isEmpty() || !w.worldgen().structureStart().isEmpty());
            double s = w.chunkWaitMs() / load;
            out.add(share(generating ? LagType.WORLDGEN : LagType.CHUNK_IO, s,
                    L.tr(generating ? "ticksleuth.lagshare.chunk_wait_gen" : "ticksleuth.lagshare.chunk_wait", w.chunkWaitMs())));
            used += s;
        }
        if (w != null && w.worldgen() != null) {
            double io = (w.worldgen().chunkSave().serverMs() + w.worldgen().chunkLoad().serverMs()) / Math.max(1, p.ticks()) / load;
            if (io >= 0.05) {
                out.add(share(LagType.CHUNK_IO, io, L.tr("ticksleuth.lagshare.chunk_io")));
                used += io;
            }
        }
        // Server-Thread zwischen den Ticks beschäftigt (ohne Chunk-Warten, das oben schon zählt)
        double between = Math.max(0, p.betweenTicksMsPerTick() - (w != null ? w.chunkWaitMs() : 0)) / load;
        if (between >= 0.05) {
            SamplerResult.WaitCost wc = p.topWait();
            out.add(share(LagType.OUTSIDE_TICK, between, wc != null
                    ? L.tr("ticksleuth.lagshare.between_wait", Labels.waitReason(wc.label()), wc.initiator().displayName())
                    : L.tr("ticksleuth.lagshare.between")));
            used += between;
        }
        // Dimensionen ohne Spieler und ohne tickende Chunks (Grundtick + Event-Handler). Dimensionen mit
        // dauerhaft geladenen Chunks zählen zur Tick-Last bzw. zum Problem "Chunk-Loader".
        double idleDims = idleDimensionsMs(w);
        if (idleDims / load >= 0.03) {
            double s = idleDims / load;
            out.add(share(LagType.EMPTY_DIMENSIONS, s, L.tr("ticksleuth.lagshare.empty_dims", idleDimensions(w).size(), idleDims)));
            used += s;
        }
        // Netzwerk (Sampler-Teilsysteme)
        SamplerResult.GroupResult server = p.sampler() != null ? p.sampler().server() : null;
        if (server != null) {
            double net = (server.buckets().getOrDefault(Labels.VANILLA + "network", 0.0)
                    + server.buckets().getOrDefault(Labels.VANILLA + "entity_tracking", 0.0)) / Math.max(1, p.ticks()) / load;
            if (net >= 0.05) {
                out.add(share(LagType.NETWORK, net, L.tr("ticksleuth.lagshare.network")));
                used += net;
            }
        }
        // Tick-Last: der Rest. Eine Spitze ist ein Ereignis, kein Zeitanteil – sie wird zusätzlich genannt
        // (Anteil = Überschuss der längsten Spitze an der Fensterzeit, angezeigt als "längster Tick …").
        double rest = Math.max(0, 1 - used - gc);
        if (rest >= 0.05) {
            ModCost top = p.mainCause();
            out.add(share(LagType.SERVER_TICK, rest, top != null ? L.tr("ticksleuth.lagshare.tick_top", top.mod().displayName())
                    : L.tr("ticksleuth.lagshare.tick")));
        }
        if (e.type() == LagType.SPIKE || e.maxTickMs() >= TickSleuthConfig.get(TickSleuthConfig.SPIKE_THRESHOLD_MS)) {
            out.add(share(LagType.SPIKE, Math.max(0, (e.maxTickMs() - e.avgMspt()) / windowMs),
                    L.tr("ticksleuth.lagshare.spike", e.maxTickMs())));
        }
        out.sort(Comparator.comparingDouble(LagShare::share).reversed());
        // GC- bzw. Spike-Auslöser bleiben vorn, wenn der Detektor sie eindeutig erkannt hat
        for (LagType forced : new LagType[]{LagType.SPIKE, LagType.GC}) {
            if (e.type() == forced) {
                for (int i = 0; i < out.size(); i++) {
                    if (out.get(i).type().equals(forced.name())) {
                        out.add(0, out.remove(i));
                        break;
                    }
                }
            }
        }
        return out;
    }

    /** Dimensionen ohne Spieler und ohne tickende Chunks. */
    static List<WorldAnalysis.DimensionCost> idleDimensions(WorldAnalysis w) {
        return w == null ? List.of() : w.dimensions().stream().filter(d -> d.players() == 0 && d.tickingChunks() <= 0).toList();
    }

    static double idleDimensionsMs(WorldAnalysis w) {
        return idleDimensions(w).stream().mapToDouble(WorldAnalysis.DimensionCost::msPerTick).sum();
    }

    private static LagShare share(LagType t, double s, String reason) {
        return new LagShare(t.name(), t.displayName(), Math.max(0, Math.min(1, s)), reason);
    }

    // ===================================================================== Ratings

    private static Set<String> expectedMods() {
        Set<String> ids = new HashSet<>();
        for (KnownMods.Group g : KnownMods.GROUPS) {
            ids.addAll(g.modIds());
        }
        return ids;
    }

    private static List<ModRating> ratings(ProfileResult p, int maxTickMs, Thresholds th, String unit) {
        Set<String> expected = expectedMods();
        Set<String> excluded = TickSleuthConfig.excludedMods();
        Map<ModKey, double[]> inst = new HashMap<>(); // {Instanzen, ms Entity/BE, max Einzel-ms}
        for (TypeCost t : p.types()) {
            double[] a = inst.computeIfAbsent(t.mod(), k -> new double[3]);
            if (t.category() == Category.ENTITY || t.category() == Category.BLOCK_ENTITY) {
                a[0] += t.instancesPerTick();
                a[1] += t.msPerTick();
            }
            a[2] = Math.max(a[2], t.maxMs());
        }
        SamplerResult.GroupResult group = p.sampler() == null ? null
                : p.perFrame() ? p.sampler().group(de.ticksleuth.sampler.ThreadGroups.RENDER) : p.sampler().server();
        double resolution = group != null && group.resolutionMs() > 0 ? group.resolutionMs() / Math.max(1, p.ticks()) : Double.NaN;
        List<ModRating> out = new ArrayList<>();
        for (ModCost m : p.mods()) {
            if (m.mod().isInfrastructure() && !m.mod().equals(ModKey.MINECRAFT)) {
                continue;
            }
            double ms = m.bestMs();
            if (ms < 0.01) {
                continue;
            }
            double[] a = inst.getOrDefault(m.mod(), new double[3]);
            double instances = a[0];
            double micros = instances > 0 ? a[1] * 1000 / instances : 0;
            double maxSingle = a[2];
            Kind kind;
            String why;
            boolean mixinHeavy = m.hasSampler() && m.samplerCulpritMs() >= 0.3 && m.samplerViaMixinMs() >= m.samplerCulpritMs() * 0.5;
            boolean isEntity = instances > 0 && a[1] >= ms * 0.5;
            if (expected.contains(m.mod().id())) {
                kind = Kind.EXPECTED;
                why = L.tr("ticksleuth.rating.why.expected");
            } else if (mixinHeavy) {
                kind = Kind.INEFFICIENT;
                boolean blockAccess = m.topMethods().stream().anyMatch(mc -> mc.method().contains("BlockStateBase")
                        || mc.method().contains("BlockState#"));
                why = L.tr(blockAccess ? "ticksleuth.rating.why.mixin_block" : "ticksleuth.rating.why.mixin",
                        m.samplerViaMixinMs() / m.samplerCulpritMs() * 100);
            } else if (isEntity && micros >= expensiveUs(p, m.mod())) {
                kind = Kind.INEFFICIENT;
                why = L.tr("ticksleuth.rating.why.expensive", micros, instances);
            } else if (isEntity && instances >= manyThreshold(p, m.mod())) {
                kind = Kind.TOO_MANY;
                why = L.tr("ticksleuth.rating.why.too_many", instances, micros);
            } else if (maxSingle >= SPIKE_SINGLE_MS && ms < 0.5) {
                kind = Kind.SPIKES;
                why = L.tr("ticksleuth.rating.why.spikes", maxSingle, ms);
            } else {
                kind = Kind.GENERAL;
                why = null;
            }
            Light light = th.light(ms, m.bestShare());
            if (kind == Kind.EXPECTED && light != Light.OK) {
                light = Light.OK; // erwartbare Arbeit nicht als Problem darstellen
            }
            if (excluded.contains(m.mod().id())) {
                light = Light.OK; // vom Nutzer ausgeschlossen (rating.excludedMods): messen, aber nicht bemängeln
                why = why == null ? L.tr("ticksleuth.rating.why.excluded") : why + "; " + L.tr("ticksleuth.rating.why.excluded");
            } else if (de.ticksleuth.TickSleuth.MODID.equals(m.mod().id())) {
                // 1.0.1: TickSleuth bewertet sich nie selbst (frische Instanz: F7-Fenster offen während der Client-Analyse →
                // "TickSleuth kostet FPS (7 %)" mit "keine Einstellung"). Die Kosten bleiben in der Tabelle sichtbar.
                light = Light.OK;
                why = why == null ? L.tr("ticksleuth.rating.why.self") : why + "; " + L.tr("ticksleuth.rating.why.self");
            }
            if (kind == Kind.SPIKES && light == Light.OK && maxSingle >= SPIKE_SINGLE_MS * 2) {
                light = Light.WARN;
            }
            Confidence conf = confidence(m, ms, resolution);
            String summary = L.tr("ticksleuth.rating.summary", m.mod().displayName(), ms, unit, percent(m.bestShare()))
                    + (why != null ? L.tr("ticksleuth.rating.summary_why", kind.displayName(), why) : "");
            out.add(new ModRating(m.mod().id(), m.mod().displayName(), light, kind, conf, ms, m.bestShare(),
                    Double.isNaN(m.normalBestMs()) ? -1 : m.normalBestMs(),
                    instances, micros, maxSingle, maxTickMs > 0 ? Math.min(1, maxSingle / maxTickMs) : 0, summary));
        }
        out.sort(Comparator.comparing((ModRating r) -> -r.light().ordinal()).thenComparing(r -> -r.msPerTick()));
        return out.size() > MAX_RATINGS ? List.copyOf(out.subList(0, MAX_RATINGS)) : out;
    }

    /** Schwelle "teuer pro Instanz": Entities bzw. Block Entities, je nachdem was bei der Mod überwiegt. */
    private static double expensiveUs(ProfileResult p, ModKey mod) {
        return dominantCategory(p, mod) == Category.BLOCK_ENTITY ? EXPENSIVE_BLOCK_ENTITY_US : EXPENSIVE_ENTITY_US;
    }

    private static double manyThreshold(ProfileResult p, ModKey mod) {
        return dominantCategory(p, mod) == Category.BLOCK_ENTITY ? MANY_BLOCK_ENTITIES : MANY_ENTITIES;
    }

    private static Category dominantCategory(ProfileResult p, ModKey mod) {
        double ent = 0;
        double be = 0;
        for (TypeCost t : p.types()) {
            if (t.mod().equals(mod)) {
                if (t.category() == Category.ENTITY) {
                    ent += t.msPerTick();
                } else if (t.category() == Category.BLOCK_ENTITY) {
                    be += t.msPerTick();
                }
            }
        }
        return be > ent ? Category.BLOCK_ENTITY : Category.ENTITY;
    }

    private static Confidence confidence(ModCost m, double ms, double resolution) {
        if (m.msPerTick() >= ms * 0.7) {
            return Confidence.CERTAIN;
        }
        if (!Double.isNaN(resolution) && resolution > 0 && ms / resolution >= 20) {
            return Confidence.LIKELY;
        }
        return Confidence.SUSPECTED;
    }

    // ==================================================================== Probleme

    private static void hotspotProblems(ProfileResult p, WorldAnalysis w, Thresholds th, double load, List<Problem> out) {
        int n = 0;
        for (WorldAnalysis.Hotspot h : w.hotspots()) {
            if (n >= 5 || (h.share() < 0.03 && h.msPerTick() < 1)) {
                break;
            }
            // 1.0.0: Grüne Hotspots unter dem ms-Boden der Ampel (5 % des Tick-Budgets) sind kein Handlungsbedarf – auf einem
            // fast leeren Server waren sonst 4 Hühner (1 ms, 33 % von 2,8 ms) ein "Problem" mit "Mobs verringern"
            if (th.light(h.msPerTick(), h.share()) == Light.OK && h.msPerTick() < th.warnMs()) {
                continue;
            }
            n++;
            Category cat = categoryOf(h.mainCategory());
            String what = VanillaExplainer.describeType(h.mainType(), cat);
            String title = patternTitle(h, what);
            // WER: Mod des Typs, bei Vanilla-Typen Mixins anderer Mods (nur Verdacht – Anteil nicht direkt messbar)
            String who = h.mainMod();
            Confidence conf = Confidence.CERTAIN;
            for (TypeCost t : p.types()) {
                if (t.id().equals(h.mainType()) && !t.mixinMods().isEmpty() && t.mod().equals(ModKey.MINECRAFT)) {
                    who = L.tr("ticksleuth.problem.hotspot.who_mixins",
                            L.joinLimited(t.mixinMods().stream().map(ModKey::displayName).toList(), 4));
                    break;
                }
            }
            String detail = L.tr("ticksleuth.problem.hotspot.what", what, h.msPerTick(), percent(h.share()), instanceText(h, cat),
                    h.verdictKind() == null ? "" : L.tr(WorldAnalysis.Hotspot.VERDICT_TOO_MANY.equals(h.verdictKind())
                            ? "ticksleuth.problem.hotspot.verdict_too_many" : "ticksleuth.problem.hotspot.verdict_expensive"),
                    h.patternText() != null ? L.tr("ticksleuth.problem.hotspot.recognized", h.patternText()) : "");
            List<String> actions = new ArrayList<>(patternAdvice(h, cat));
            if (!h.holders().isEmpty()) {
                actions.add(L.tr("ticksleuth.problem.hotspot.holders", de.ticksleuth.i18n.Txt.join(", ", h.holders())));
            }
            if (h.nearestPlayer() == null) {
                actions.add(L.tr("ticksleuth.problem.hotspot.no_player"));
            }
            out.add(new Problem("hotspot:" + h.dimension() + ":" + (h.x() >> 6) + ":" + (h.z() >> 6) + ":" + h.mainType(), title,
                    th.light(h.msPerTick(), h.share()), conf, detail, who, h.dimension(), h.x(), h.y(), h.z(), h.share(),
                    List.copyOf(actions), null, "TickSleuth"));
        }
    }

    /** Muster-Schlüssel → Typ, dessen Ratschläge passen (Reihenfolge = Priorität). */
    private static final String[][] PATTERN_TYPES = {
            {WorldAnalyzer.PATTERN_VILLAGERS, "minecraft:villager"}, {WorldAnalyzer.PATTERN_ITEMS, "minecraft:item"},
            {WorldAnalyzer.PATTERN_HOPPERS, "minecraft:hopper"}, {WorldAnalyzer.PATTERN_REDSTONE, "minecraft:repeater"}};

    /** Kurztitel eines Musters (ohne Zahlen), z. B. "Villager-Ansammlung". */
    private static String patternTitle(de.ticksleuth.i18n.Txt pattern) {
        return L.tr(pattern.key() + ".title", pattern.args().toArray());
    }

    /** Titel: das Muster, das zum teuersten Typ passt, sonst das erste Muster, sonst der Typ. */
    private static String patternTitle(WorldAnalysis.Hotspot h, String fallback) {
        if (h.patterns().isEmpty()) {
            return fallback;
        }
        for (de.ticksleuth.i18n.Txt part : h.patterns()) {
            for (String[] pt : PATTERN_TYPES) {
                if (part.key().equals(pt[0]) && pt[1].equals(h.mainType())) {
                    return patternTitle(part);
                }
            }
            if (part.key().equals(WorldAnalyzer.PATTERN_MOB_FARM) && h.mainType().equals(String.valueOf(part.args().get(1)))) {
                return patternTitle(part);
            }
        }
        return patternTitle(h.patterns().get(0));
    }

    /** Ratschläge zum teuersten Typ und zu jedem erkannten Muster, ohne Dopplungen. */
    private static List<String> patternAdvice(WorldAnalysis.Hotspot h, Category cat) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>(VanillaExplainer.adviceForType(h.mainType(), cat));
        if (!h.patterns().isEmpty()) {
            for (de.ticksleuth.i18n.Txt part : h.patterns()) {
                for (String[] pt : PATTERN_TYPES) {
                    if (part.key().equals(pt[0])) {
                        out.addAll(VanillaExplainer.adviceForType(pt[1], pt[1].equals("minecraft:hopper") ? Category.BLOCK_ENTITY
                                : pt[1].equals("minecraft:repeater") ? Category.BLOCK_SCHEDULED_TICK : Category.ENTITY));
                    }
                }
                if (part.key().equals(WorldAnalyzer.PATTERN_MOD_MOBS)) {
                    out.add(L.tr("ticksleuth.advice.mod_mobs"));
                    int colon = h.mainType().indexOf(':');
                    if (colon > 0) {
                        ModKey owner = ModResolver.byNamespace(h.mainType().substring(0, colon));
                        ModConfigFinder.Result cfg = ModConfigFinder.find(owner.id(), ModConfigFinder.Purpose.SPAWN);
                        if (cfg.found() || cfg.gated()) {
                            out.add(ModConfigFinder.advice(owner.displayName(), cfg, L.tr("ticksleuth.advice.spawns"),
                                    L.tr("ticksleuth.advice.spawns_less")));
                        }
                    }
                }
                if (part.key().equals(WorldAnalyzer.PATTERN_CABLES) || part.key().equals(WorldAnalyzer.PATTERN_MACHINES)) {
                    out.addAll(VanillaExplainer.adviceForType("modded", Category.BLOCK_ENTITY));
                }
            }
        }
        return List.copyOf(out);
    }

    private static String instanceText(WorldAnalysis.Hotspot h, Category cat) {
        return cat == Category.ENTITY || cat == Category.BLOCK_ENTITY
                ? L.tr("ticksleuth.problem.hotspot.instances", h.mainInstances(), h.microsPerInstance())
                : L.tr("ticksleuth.problem.hotspot.ticks_per_s", h.mainInstances());
    }

    private static Category categoryOf(String name) {
        try {
            return Category.valueOf(name);
        } catch (IllegalArgumentException | NullPointerException e) {
            return Category.ENTITY;
        }
    }

    private static void dimensionProblems(WorldAnalysis w, Thresholds th, double load, List<Problem> out) {
        List<WorldAnalysis.DimensionCost> idle = idleDimensions(w);
        double idleMs = idleDimensionsMs(w);
        double share = idleMs / load;
        if (idle.size() >= 3 && share >= 0.05) {
            double handlers = idle.stream().mapToDouble(d -> d.preHandlersMs() + d.postHandlersMs()).sum();
            List<String> actions = new ArrayList<>();
            de.ticksleuth.i18n.Txt top = WorldAnalyzer.topHandlerText(w.levelTickHandlers(), 3);
            if (handlers >= idleMs * 0.3 && top != null) {
                actions.add(L.tr("ticksleuth.problem.dims.tell_authors", top));
            }
            actions.addAll(dimensionOwners(idle));
            actions.add(L.tr("ticksleuth.problem.dims.details"));
            out.add(new Problem("dimensions:empty", L.tr("ticksleuth.problem.dims.title", idle.size()),
                    th.light(idleMs, share), Confidence.CERTAIN,
                    L.tr("ticksleuth.problem.dims.what", idle.size(), idleMs, percent(share), handlers), null, null, 0, 0, 0, share,
                    List.copyOf(actions), null, "TickSleuth"));
        }
        // Dimensionen ohne Spieler, die Chunks laden (Chunk-Loader, Forceload, Spawn-Chunks …)
        for (WorldAnalysis.DimensionCost d : w.dimensions()) {
            for (WorldAnalysis.SourceSummary s : d.sources()) {
                if (s.kind().equals("PLAYER") || s.kind().equals("TEMPORARY") || s.chunkCostMs() < 0.3) {
                    continue;
                }
                if (th.light(s.chunkCostMs(), s.chunkCostMs() / load) == Light.OK && s.chunkCostMs() < th.warnMs()) {
                    continue; // wie bei Hotspots: grün und unter dem ms-Boden – keine Empfehlung (Werte stehen weiter in den Tabellen)
                }
                List<String> recs = d.recommendations().stream().filter(r -> s.key().equals(r.source())).map(r -> r.text().get()).toList();
                double sh = s.chunkCostMs() / load;
                out.add(new Problem("chunks:" + d.id() + ":" + s.key(), L.tr("ticksleuth.problem.chunks.title", s.label()),
                        th.light(s.chunkCostMs(), sh), Confidence.CERTAIN,
                        L.tr("ticksleuth.problem.chunks.what", s.label(), d.id(), s.tickingChunks(), s.chunkCostMs(), percent(sh)),
                        s.modName(), d.id(), 0, 0, 0, sh,
                        recs.isEmpty() ? List.of(L.tr("ticksleuth.problem.chunks.check")) : recs, null, "TickSleuth"));
            }
        }
    }

    /**
     * Wer die leeren Dimensionen hinzufügt. Eine Mod-Einstellung zum Abschalten wird bewusst nicht
     * empfohlen: Vanilla tickt jede registrierte Dimension, und Config-Optionen wie "Planeten ausblenden"
     * entfernen sie nicht – das lässt sich aus einer Config nicht sicher ablesen.
     */
    private static List<String> dimensionOwners(List<WorldAnalysis.DimensionCost> idle) {
        Map<String, Integer> owners = new LinkedHashMap<>();
        for (WorldAnalysis.DimensionCost d : idle) {
            int colon = d.id().indexOf(':');
            if (colon > 0 && !d.id().startsWith("minecraft:")) {
                owners.merge(ModResolver.byNamespace(d.id().substring(0, colon)).displayName(), 1, Integer::sum);
            }
        }
        if (owners.isEmpty()) {
            return List.of();
        }
        List<String> all = owners.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                .map(e -> e.getKey() + " (" + e.getValue() + ")").toList();
        return List.of(L.tr("ticksleuth.problem.dims.owners", L.joinLimited(all, 5)));
    }

    private static void worldgenProblems(ProfileResult p, WorldAnalysis w, List<LagShare> lagTypes, StaticEnvironment env,
                                         WorldSnapshot world, List<Problem> out) {
        double share = lagTypes.stream().filter(l -> l.type().equals(LagType.WORLDGEN.name())).mapToDouble(LagShare::share).sum();
        WorldAnalysis.WorldgenResult g = w.worldgen();
        if (g == null || (share < 0.15 && g.samplerWorldgenThreadsMs() < g.seconds() * 1000)) {
            return; // weder Warten auf Chunks noch ≥ 1 Kern Worldgen im Hintergrund
        }
        boolean chunky = env != null && env.mods().stream().anyMatch(m -> m.modId().equals("chunky"));
        List<String> actions = new ArrayList<>();
        actions.add(L.tr(chunky ? "ticksleuth.problem.worldgen.pregen_chunky" : "ticksleuth.problem.worldgen.pregen"));
        actions.add(L.tr("ticksleuth.problem.worldgen.slower"));
        if (world != null && world.viewDistance() > 8) {
            actions.add(L.tr("ticksleuth.problem.worldgen.view_distance", world.viewDistance(), VanillaSettings.serverViewDistance(env)));
        }
        Map<String, Double> byMod = new LinkedHashMap<>();
        // 1.0.1: Zeit im Code anderer Mods während einer Platzierung (Worldgen-Sonde) zählt zu der Mod, die sie verursacht
        WorldAnalysis.WorldgenCost topForeign = null;
        Map<String, Double> foreignByMod = new LinkedHashMap<>();
        for (List<WorldAnalysis.WorldgenCost> list : List.of(g.features(), g.structureStart(), g.structurePlace())) {
            for (WorldAnalysis.WorldgenCost c : list) {
                if (list != g.structurePlace()) {
                    byMod.merge(c.modName(), c.totalMs(), Double::sum);
                }
                if (c.foreignMs() > 0 && c.foreignMod() != null) {
                    byMod.merge(c.foreignMod(), c.foreignMs(), Double::sum);
                    foreignByMod.merge(c.foreignMod(), c.foreignMs(), Double::sum);
                    if (topForeign == null || c.foreignMs() > topForeign.foreignMs()) {
                        topForeign = c;
                    }
                }
            }
        }
        List<String> top = byMod.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(4)
                .map(e -> L.tr("ticksleuth.problem.worldgen.mod_seconds", e.getKey(), e.getValue() / 1000)).toList();
        if (!top.isEmpty()) {
            actions.add(L.tr("ticksleuth.problem.worldgen.top_mods", String.join(", ", top)));
        }
        double foreignTotal = topForeign != null ? foreignByMod.get(topForeign.foreignMod()) : 0;
        if (topForeign != null && foreignTotal >= 100) {
            actions.add(L.tr("ticksleuth.problem.worldgen.foreign", topForeign.foreignMod(), foreignTotal / 1000,
                    topForeign.id(), topForeign.modName(), topForeign.foreignMod()));
        }
        double cores = g.samplerWorldgenThreadsMs() / 1000 / Math.max(0.001, g.seconds());
        out.add(new Problem("worldgen", L.tr("ticksleuth.problem.worldgen.title"), share >= 0.3 ? Light.CRITICAL : Light.WARN,
                Confidence.CERTAIN, share > 0 ? L.tr("ticksleuth.problem.worldgen.what_wait", percent(share), cores)
                : L.tr("ticksleuth.problem.worldgen.what", cores), null, null, 0, 0, 0, share,
                List.copyOf(actions), null, "TickSleuth"));
    }

    private static void modProblems(ProfileResult p, List<ModRating> ratings, List<String> dims, List<Problem> out) {
        WorldAnalysis w = p.world();
        for (ModRating r : ratings) {
            if (r.light() == Light.OK || r.modId().equals("minecraft") || r.kind() == Kind.EXPECTED) {
                continue;
            }
            ModKey mod = ModResolver.byModId(r.modId());
            WorldAnalysis.Hotspot where = null;
            if (w != null) {
                for (WorldAnalysis.Hotspot h : w.hotspots()) {
                    if (h.mainMod().equals(r.modName())) {
                        where = h;
                        break;
                    }
                }
            }
            List<String> actions = new ArrayList<>();
            switch (r.kind()) {
                case TOO_MANY -> {
                    actions.add(L.tr("ticksleuth.advice.fewer_or_spread"));
                    actions.add(L.tr("ticksleuth.advice.not_permanently_loaded"));
                }
                case INEFFICIENT, GENERAL -> {
                    // Gefundene Option zuerst (mildeste Lösung); gibt es keine, steht zuerst etwas Machbares
                    ModConfigFinder.Result cfg = ModConfigFinder.find(mod.id(), ModConfigFinder.Purpose.TICK);
                    String cfgText = ModConfigFinder.advice(r.modName(), cfg, L.tr("ticksleuth.advice.purpose_tick"),
                            L.tr("ticksleuth.advice.purpose_tick_try"));
                    if (cfg.found()) {
                        actions.add(cfgText);
                    }
                    if (where != null) {
                        actions.add(L.tr("ticksleuth.advice.fewer_at_spot"));
                    } else if (r.instances() > 0) {
                        actions.add(L.tr("ticksleuth.advice.fewer"));
                    }
                    actions.add(L.tr("ticksleuth.advice.send_report_helps"));
                    if (!cfg.found()) {
                        actions.add(cfgText);
                    }
                }
                case SPIKES -> actions.add(L.tr("ticksleuth.advice.watch_spikes"));
                default -> actions.add(L.tr("ticksleuth.advice.send_report"));
            }
            String removal;
            if (r.light() == Light.CRITICAL) {
                actions.add(removeLast(mod));
                removal = ModContent.removalText(mod, dims);
            } else {
                // Entfernen wird nicht empfohlen – der Hinweis steht aber bereit, falls jemand darüber nachdenkt
                removal = L.tr("ticksleuth.advice.if_removing", ModContent.removalText(mod, dims));
            }
            String what = r.summary() + (where != null ? L.tr("ticksleuth.problem.mod.top_spot", where.x(), where.y(), where.z()) : "");
            out.add(new Problem("mod:" + r.modId(), L.tr("ticksleuth.problem.mod.title", r.modName(), r.kind().displayName()), r.light(), r.confidence(), what,
                    r.modName(), where != null ? where.dimension() : null, where != null ? where.x() : 0, where != null ? where.y() : 0,
                    where != null ? where.z() : 0, r.share(), List.copyOf(actions), removal, "TickSleuth"));
        }
    }

    private static void gcProblems(LagEvent e, List<LagShare> lagTypes, List<EnvironmentWarning> warnings, StaticEnvironment env,
                                   List<Problem> out) {
        double share = lagTypes.stream().filter(l -> l.type().equals(LagType.GC.name())).mapToDouble(LagShare::share).sum();
        if (share < 0.05 && e.type() != LagType.GC) {
            return;
        }
        List<String> actions = new ArrayList<>();
        for (EnvironmentWarning w : warnings) {
            if (w.topic() == EnvironmentWarning.Topic.MEMORY) {
                actions.add(w.message() + (w.advice() != null ? " – " + w.advice() : ""));
            }
        }
        if (actions.isEmpty()) {
            actions.add(L.tr("ticksleuth.problem.gc.check_ram", VanillaSettings.heap(env)));
        }
        actions.add(L.tr("ticksleuth.problem.gc.close_programs"));
        out.add(new Problem("gc", L.tr("ticksleuth.problem.gc.title"), share >= 0.15 ? Light.CRITICAL : Light.WARN, Confidence.CERTAIN,
                L.tr("ticksleuth.problem.gc.what", e.gcPauseMs(), percent(share), e.heapAfterGcPercent()), null, null, 0, 0, 0, share, List.copyOf(actions),
                null, "TickSleuth"));
    }

    private static void environmentProblems(List<EnvironmentWarning> warnings, List<Problem> out) {
        for (EnvironmentWarning w : warnings) {
            if (w.severity() == EnvironmentWarning.Severity.INFO) {
                continue;
            }
            out.add(new Problem("env:" + w.id(), w.message().get(),
                    w.severity() == EnvironmentWarning.Severity.CRITICAL ? Light.CRITICAL : Light.WARN, Confidence.CERTAIN,
                    w.message().get(), null, null, 0, 0, 0, 0, w.advice() != null ? List.of(w.advice().get()) : List.of(), null, "TickSleuth"));
        }
    }

    // ============================================================ Erweiterungspunkt

    private static void providerProblems(String side, ProfileResult p, List<LagShare> lagTypes, StaticEnvironment env,
                                         List<Problem> out) {
        List<RecommendationProvider> providers = TickSleuthApi.recommendationProviders();
        if (providers.isEmpty()) {
            return;
        }
        Map<String, Double> lt = new LinkedHashMap<>();
        lagTypes.forEach(l -> lt.put(l.type(), l.share()));
        Map<String, Double> modMs = new LinkedHashMap<>();
        Map<String, Double> modShare = new LinkedHashMap<>();
        for (ModCost m : p.mods()) {
            modMs.put(m.mod().id(), m.bestMs());
            modShare.put(m.mod().id(), m.bestShare());
        }
        Map<String, Double> typeMs = new LinkedHashMap<>();
        Map<String, Double> typeInst = new LinkedHashMap<>();
        for (TypeCost t : p.types()) {
            typeMs.put(t.id(), t.msPerTick());
            typeInst.put(t.id(), t.instancesPerTick());
        }
        List<String> installed = env != null ? env.mods().stream().map(ModEntry::modId).toList() : List.of();
        AnalysisContext ctx = new AnalysisContext(side, Map.copyOf(lt), Map.copyOf(modMs), Map.copyOf(modShare), Map.copyOf(typeMs),
                Map.copyOf(typeInst), installed, p.avgTickMs());
        for (RecommendationProvider rp : providers) {
            try {
                for (Recommendation r : rp.recommend(ctx)) {
                    out.add(new Problem("provider:" + rp.name() + ":" + r.title(), r.title(), Light.WARN, Confidence.SUSPECTED, r.what(),
                            r.modId(), null, 0, 0, 0, r.share(), List.copyOf(r.actions()), null, rp.name()));
                }
            } catch (Throwable t) {
                TickSleuth.LOGGER.warn("[TickSleuth] Recommendation provider '{}' failed: {}", safeName(rp), t.toString());
            }
        }
    }

    private static String safeName(RecommendationProvider rp) {
        try {
            return rp.name();
        } catch (Throwable t) {
            return rp.getClass().getName();
        }
    }

    // ================================================================== Gesundheit

    private static int health(LagEvent e, ProfileResult p, List<ModRating> ratings, List<Problem> problems,
                              List<EnvironmentWarning> warnings, WorldAnalysis w, double load, List<String> notes) {
        Map<String, Double> ded = new LinkedHashMap<>();
        // Normalzustand zählt mehr als die Lag-Spitze: Basislinie, sonst Ø im Fenster
        double normal = e.baselineMspt() > 0 ? e.baselineMspt() : p.avgTickMs();
        if (normal > 15) {
            ded.put(L.tr("ticksleuth.health.normal_mspt", normal), Math.min(30, (normal - 15) / 35 * 30));
        }
        if (e.avgMspt() > 50) {
            ded.put(L.tr("ticksleuth.health.lag_mspt", e.avgMspt()),
                    Math.min(20, (e.avgMspt() - 50) / 100 * 20));
        }
        if (e.maxTickMs() >= 1000) {
            ded.put(L.tr("ticksleuth.health.spikes"), 5.0);
        }
        int crit = 0;
        int warn = 0;
        for (Problem pr : problems) {
            if (pr.light() == Light.CRITICAL) {
                crit++;
            } else if (pr.light() == Light.WARN) {
                warn++;
            }
        }
        if (crit > 0) {
            ded.put(L.tr("ticksleuth.health.critical", crit), Math.min(24.0, crit * 8.0));
        }
        if (warn > 0) {
            ded.put(L.tr("ticksleuth.health.warn", warn), Math.min(12.0, warn * 3.0));
        }
        if (idleDimensionsMs(w) / load >= 0.1) {
            ded.put(L.tr("ticksleuth.health.empty_dims", percent(idleDimensionsMs(w) / load)), 5.0);
        }
        if (e.heapAfterGcPercent() >= 85) {
            ded.put(L.tr("ticksleuth.health.heap", e.heapAfterGcPercent()), 8.0);
        }
        double total = ded.values().stream().mapToDouble(Double::doubleValue).sum();
        ded.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .forEach(en -> notes.add(L.tr("ticksleuth.health.deduction", en.getValue(), en.getKey())));
        if (notes.isEmpty()) {
            notes.add(L.tr("ticksleuth.health.none"));
        }
        return (int) Math.max(0, Math.min(100, Math.round(100 - total)));
    }

    // ======================================================================= Client

    /**
     * Bewertung einer Client-Analyse (Render-Thread, Bezug: Bildzeit).
     */
    public static Assessment assessClient(LagEvent event, ProfileResult p, StaticEnvironment env, List<EnvironmentWarning> warnings) {
        double frameMs = Math.max(1, p.avgTickMs());
        Thresholds th = thresholds(env, frameMs);
        List<LagShare> types = new ArrayList<>();
        double windowMs = Math.max(1, event.durationSeconds() * 1000.0);
        double gc = Math.min(1, event.gcPauseMs() / windowMs);
        if (gc >= 0.03) {
            types.add(share(LagType.GC, gc, L.tr("ticksleuth.lagshare.gc_client", event.gcPauseMs())));
        }
        types.add(share(LagType.CLIENT_RENDER, 1 - gc, L.tr("ticksleuth.lagshare.client", event.avgFps(), event.maxFrameMs())));
        types.sort(Comparator.comparingDouble(LagShare::share).reversed());
        if (event.loadingPhase()) {
            return loadingAssessment(event, p, types, warnings, th);
        }
        List<ModRating> ratings = ratings(p, event.maxFrameMs(), th, p.unitLabel());
        List<Problem> problems = new ArrayList<>();
        de.ticksleuth.environment.ClientSnapshot client = de.ticksleuth.environment.ClientSnapshot.current();
        // Phase 9: was pro Bild am meisten kostet (Renderer, Partikel, Shader, Grafikkarte, Chunk-Bau)
        java.util.Set<String> covered = new java.util.HashSet<>();
        if (p.render() != null) {
            renderProblems(event, p.render(), env, client, problems, covered);
        }
        for (ModRating r : ratings) {
            if (r.light() == Light.OK || r.modId().equals("minecraft") || r.kind() == Kind.EXPECTED || covered.contains(r.modId())) {
                continue;
            }
            ModKey mod = ModResolver.byModId(r.modId());
            ModContent.Content c = ModContent.of(mod, List.of());
            List<String> actions = new ArrayList<>();
            ModConfigFinder.Result cfg = ModConfigFinder.find(mod.id(), ModConfigFinder.Purpose.RENDER);
            String cfgText = ModConfigFinder.advice(r.modName(), cfg, L.tr("ticksleuth.advice.purpose_render"),
                    L.tr("ticksleuth.advice.purpose_render_try"));
            if (cfg.found()) {
                actions.add(cfgText);
            }
            // Vanilla-Einstellungen nur, wenn sie hoch stehen und hier wirken – sonst bringt Senken kaum etwas
            if (client != null && client.renderDistance() > 12) {
                actions.add(L.tr("ticksleuth.advice.render_distance_high", client.renderDistance(), VanillaSettings.renderDistance(env)));
            }
            if (client != null && client.entityDistance() > 1.0 && c.entities() > 0) { // wirkt nur auf Entities der Mod
                actions.add(L.tr("ticksleuth.advice.entity_distance_high", Math.round(client.entityDistance() * 100), VanillaSettings.entityDistance(env)));
            }
            if (!cfg.found()) {
                actions.add(cfgText);
            }
            String removal;
            if (!c.hasContent()) {
                actions.add(mod.bundled() ? removeLast(mod) : L.tr("ticksleuth.advice.visual_only"));
                removal = null;
            } else if (r.light() == Light.CRITICAL) {
                actions.add(L.tr("ticksleuth.advice.send_report"));
                actions.add(removeLast(mod));
                removal = ModContent.removalText(mod, List.of());
            } else {
                actions.add(L.tr("ticksleuth.advice.send_report"));
                removal = L.tr("ticksleuth.advice.if_removing", ModContent.removalText(mod, List.of()));
            }
            problems.add(new Problem("client:" + r.modId(), L.tr("ticksleuth.problem.client_mod.title", r.modName()), r.light(), r.confidence(),
                    r.summary() + L.tr("ticksleuth.problem.client_mod.what_suffix"), r.modName(), null, 0, 0, 0, r.share(), List.copyOf(actions),
                    removal, "TickSleuth"));
        }
        for (EnvironmentWarning w : warnings) {
            if (w.severity() != EnvironmentWarning.Severity.INFO && w.topic() == EnvironmentWarning.Topic.RENDER) {
                problems.add(new Problem("env:" + w.id(), w.message().get(),
                        w.severity() == EnvironmentWarning.Severity.CRITICAL ? Light.CRITICAL : Light.WARN, Confidence.CERTAIN,
                        w.message().get(), null, null, 0, 0, 0, 0, w.advice() != null ? List.of(w.advice().get()) : List.of(), null, "TickSleuth"));
            }
        }
        providerProblems("Client", p, types, env, problems);
        // Phase 9b: Grafikeinstellung kurz vor oder während des Einbruchs geändert (z. B. Sichtweite 12 → 42, Shader an)?
        double fpsLoss = event.baselineFps() > 0 && event.avgFps() > 0 ? Math.max(0, 1 - event.avgFps() / event.baselineFps()) : 0;
        dropDuplicateEnvironment(SettingsChangeProblems.add(event, p, env, de.ticksleuth.environment.SettingsChanges.Side.CLIENT,
                fpsLoss, problems), problems);
        problems.sort(PROBLEM_ORDER);
        List<String> notes = new ArrayList<>();
        double drop = event.baselineFps() > 0 ? 1 - event.avgFps() / event.baselineFps() : 0;
        int health = (int) Math.max(0, Math.min(100, Math.round(100 - Math.max(0, drop) * 60
                - problems.stream().filter(x -> x.light() == Light.CRITICAL).count() * 8L)));
        notes.add(L.tr("ticksleuth.health.fps", event.avgFps(), event.baselineFps()));
        return new Assessment(List.copyOf(types), List.copyOf(ratings),
                List.copyOf(problems.size() > MAX_PROBLEMS ? problems.subList(0, MAX_PROBLEMS) : problems), health,
                List.copyOf(notes), th.text(p.unitLabel()));
    }

    /**
     * 1.0.1: Analyse aus der Ladephase nach dem Weltbeitritt ({@link de.ticksleuth.monitor.LoadingPhase}). Die Werte werden
     * gezeigt (Lag-Arten, Mod-Liste im Bericht), aber nicht bewertet: keine Ampel pro Mod, keine Mod-Probleme, keine
     * Hauptursache, Gesundheitswert -1 ("nicht bewertet"). Stattdessen ein Hinweis mit den in dieser Zeit beschäftigtsten Mods
     * ("+N weitere") und die Umgebungshinweise (RAM, Java …), die nicht von den Messwerten abhängen.
     */
    private static Assessment loadingAssessment(LagEvent event, ProfileResult p, List<LagShare> lagTypes,
                                                List<EnvironmentWarning> warnings, Thresholds th) {
        List<String> busy = p.mods().stream()
                .filter(m -> !m.mod().isInfrastructure() && m.bestMs() >= 0.05)
                .sorted(Comparator.comparingDouble(ModCost::bestMs).reversed())
                .map(m -> L.tr("ticksleuth.problem.loading.mod", m.mod().displayName(), m.bestMs(), p.unitLabel()))
                .toList();
        String what = L.tr("ticksleuth.problem.loading.what", event.loadingSeconds())
                + (busy.isEmpty() ? "" : " " + L.tr("ticksleuth.problem.loading.busy", L.joinLimited(busy, 3)));
        List<String> actions = List.of(L.tr(event.manual() ? "ticksleuth.problem.loading.action_manual"
                : "ticksleuth.problem.loading.action"));
        List<Problem> problems = new ArrayList<>();
        environmentProblems(warnings, problems);
        problems.sort(PROBLEM_ORDER);
        // Anteil 0: im Chat "Wichtigster Hinweis" statt "Hauptursache (100 %)"
        problems.add(0, new Problem("loading", L.tr("ticksleuth.problem.loading.title"), Light.OK, Confidence.CERTAIN, what, null,
                null, 0, 0, 0, 0.0, actions, null, "TickSleuth"));
        if (problems.size() > MAX_PROBLEMS) {
            problems = new ArrayList<>(problems.subList(0, MAX_PROBLEMS));
        }
        return new Assessment(List.copyOf(lagTypes), List.of(), List.copyOf(problems), -1,
                List.of(L.tr("ticksleuth.health.loading")), th.text(p.unitLabel()));
    }

    /**
     * Phase 9b: Ist eine Einstellungsänderung als Problem gemeldet, entfällt der allgemeine Umgebungshinweis zum selben Wert
     * ("Sehr hohe Renderdistanz") – die Änderung sagt mehr (alter Wert, Zeitpunkt).
     */
    private static void dropDuplicateEnvironment(Set<String> keys, List<Problem> problems) {
        if (keys.isEmpty()) {
            return;
        }
        problems.removeIf(x -> (keys.contains("renderDistance") || keys.contains("viewDistance"))
                && (x.key().equals("env:" + EnvironmentWarning.ID_RENDER_DISTANCE) || x.key().equals("env:" + EnvironmentWarning.ID_VIEW_DISTANCE))
                || keys.contains("simulationDistance") && x.key().equals("env:" + EnvironmentWarning.ID_SIMULATION_DISTANCE));
    }

    static String percent(double share) {
        return L.pct(share);
    }

    // ------------------------------------------------------------------ Phase 9: Render-Probleme

    private static Light renderLight(double share) {
        return share >= 0.25 ? Light.CRITICAL : Light.WARN;
    }

    /**
     * Probleme aus der Aufschlüsselung der Bildzeit. Jede Empfehlung ist umsetzbar: Mod-Optionen nur aus der echten
     * Config-Datei (ModConfigFinder), Vanilla-Einstellungen nur, wenn sie hier wirken, mit genauem Ort.
     *
     * @param covered Mods, die hier schon ein eigenes Problem bekommen haben (keine doppelte Meldung)
     */
    private static void renderProblems(LagEvent event, RenderAnalysis ra, StaticEnvironment env,
                                       de.ticksleuth.environment.ClientSnapshot client, List<Problem> problems,
                                       java.util.Set<String> covered) {
        double fm = Math.max(0.001, ra.frameMs());
        // 1) Partikel
        RenderAnalysis.Part pa = ra.part("particles");
        if (pa != null && pa.share() >= 0.10 && pa.msPerFrame() >= 1.0) {
            RenderAnalysis.ParticleMod top = ra.particles().isEmpty() ? null : ra.particles().get(0);
            boolean topIsMod = top != null && top.share() >= 0.3 && !top.modId().equals("minecraft");
            List<String> actions = new ArrayList<>();
            String removal = null;
            String who = null;
            if (topIsMod) {
                ModKey mod = ModResolver.byModId(top.modId());
                who = top.modName();
                covered.add(top.modId());
                ModConfigFinder.Result cfg = ModConfigFinder.find(mod.id(), ModConfigFinder.Purpose.RENDER);
                actions.add(ModConfigFinder.advice(top.modName(), cfg, L.tr("ticksleuth.advice.purpose_particles"),
                        L.tr("ticksleuth.advice.purpose_particles_try")));
                ModContent.Content c = ModContent.of(mod, List.of());
                if (!c.hasContent()) {
                    actions.add(mod.bundled() ? removeLast(mod) : L.tr("ticksleuth.advice.visual_only_particles"));
                } else {
                    removal = L.tr("ticksleuth.advice.if_removing", ModContent.removalText(mod, List.of()));
                }
            }
            if (client != null && !"minimal".equals(client.particles())) {
                boolean decreased = "decreased".equals(client.particles());
                actions.add(L.tr("ticksleuth.advice.particles_setting", VanillaSettings.particleValue(client.particles()),
                        VanillaSettings.particleValue(decreased ? "minimal" : "decreased"), VanillaSettings.particles(env)));
            }
            if (actions.isEmpty()) {
                actions.add(L.tr("ticksleuth.advice.particles_minimal", VanillaSettings.particleValue("minimal")));
            }
            String what = L.tr("ticksleuth.problem.particles.what", pa.msPerFrame(), percent(pa.share()), ra.particlesOnScreen())
                    + (topIsMod ? L.tr("ticksleuth.problem.particles.what_mod", top.modName(), percent(top.share())) : "");
            problems.add(new Problem("render:particles" + (topIsMod ? ":" + top.modId() : ""),
                    topIsMod ? L.tr("ticksleuth.problem.particles.title_mod", top.modName()) : L.tr("ticksleuth.problem.particles.title"),
                    renderLight(pa.share()), topIsMod ? Confidence.LIKELY : Confidence.CERTAIN,
                    what, who, null, 0, 0, 0, pa.share(), List.copyOf(actions), removal, "TickSleuth"));
        }
        // 2) Block-Entity- und Entity-Renderer, je Mod
        rendererProblem(ra, Category.BLOCK_ENTITY_RENDER, "blockEntities", env, client, problems, covered, fm);
        rendererProblem(ra, Category.ENTITY_RENDER, "entities", env, client, problems, covered, fm);
        // 3) Shader
        double gpuShare = ra.gpuWaitMs() / fm;
        if (ra.shaderPack() != null && (gpuShare >= 0.3 || ra.shaderMs() / fm >= 0.10)) {
            List<String> actions = new ArrayList<>();
            if (ra.shaderToggleKey() != null) {
                actions.add(L.tr("ticksleuth.advice.shader_toggle", ra.shaderToggleKey()));
            }
            actions.add(L.tr("ticksleuth.advice.shader_lighter", VanillaSettings.shaderPacks()));
            if (client != null && client.renderDistance() > 12) {
                actions.add(L.tr("ticksleuth.advice.render_distance_shader", client.renderDistance(), VanillaSettings.renderDistance(env)));
            }
            problems.add(new Problem("render:shader", L.tr("ticksleuth.problem.shader.title", ra.shaderPack()),
                    renderLight(Math.max(gpuShare, ra.shaderMs() / fm)), Confidence.LIKELY,
                    L.tr("ticksleuth.problem.shader.what", ra.gpuWaitMs(), percent(gpuShare), ra.shaderMs()), "Iris", null, 0, 0, 0,
                    Math.max(gpuShare, ra.shaderMs() / fm),
                    List.copyOf(actions), null, "TickSleuth"));
        } else if (ra.shaderPack() == null && gpuShare >= 0.4 && event.avgFps() < 60) {
            // 4) Grafikkarte ist der Engpass (ohne Shader) – nur wenn nicht einfach VSync/Bildschirm-Limit greift
            boolean vsyncCap = client != null && client.vsync() && client.monitorRefreshRate() > 0
                    && event.avgFps() >= client.monitorRefreshRate() * 0.9;
            if (!vsyncCap) {
                List<String> actions = new ArrayList<>();
                if (client != null && client.renderDistance() > 12) {
                    actions.add(L.tr("ticksleuth.advice.render_distance_lower", client.renderDistance(), VanillaSettings.renderDistance(env)));
                }
                if (client != null && "fabulous".equals(client.graphicsMode())) {
                    actions.add(L.tr("ticksleuth.advice.graphics_fabulous", VanillaSettings.graphicsValue("fabulous"),
                            VanillaSettings.graphicsValue("fancy"), VanillaSettings.graphicsMode(env)));
                }
                if (client != null && client.vsync()) {
                    actions.add(L.tr("ticksleuth.advice.vsync", VanillaSettings.vsync(env)));
                }
                if (actions.isEmpty()) {
                    actions.add(L.tr("ticksleuth.advice.gpu_limit"));
                }
                problems.add(new Problem("render:gpu", L.tr("ticksleuth.problem.gpu.title"), renderLight(gpuShare), Confidence.LIKELY,
                        L.tr("ticksleuth.problem.gpu.what", ra.gpuWaitMs(), percent(gpuShare)), null, null, 0, 0, 0, gpuShare, List.copyOf(actions), null, "TickSleuth"));
            }
        }
        // 5) Chunk-Bau auf eigenen Threads
        if (ra.chunkBuildCores() >= 2.0) {
            List<String> actions = new ArrayList<>();
            actions.add(L.tr("ticksleuth.advice.chunkbuild_wait"));
            if (client != null && client.renderDistance() > 12) {
                actions.add(L.tr("ticksleuth.advice.render_distance_build", client.renderDistance(), VanillaSettings.renderDistance(env)));
            }
            String who = null;
            if (!ra.chunkBuildMods().isEmpty()) {
                RenderAnalysis.ModLoad m = ra.chunkBuildMods().get(0);
                if (!m.modId().equals("minecraft") && m.cores() >= 0.3) {
                    who = m.modName();
                    ModConfigFinder.Result cfg = ModConfigFinder.find(m.modId(), ModConfigFinder.Purpose.RENDER);
                    if (cfg.found() || cfg.gated()) {
                        actions.add(ModConfigFinder.advice(m.modName(), cfg, L.tr("ticksleuth.advice.purpose_visuals"),
                                L.tr("ticksleuth.advice.purpose_visuals_try")));
                    }
                }
            }
            String mods = ra.chunkBuildMods().stream().limit(3)
                    .map(m -> m.modName() + " " + L.num(m.cores(), 1)).reduce((a, b) -> a + ", " + b).orElse("");
            problems.add(new Problem("render:chunkbuild", L.tr("ticksleuth.problem.chunkbuild.title", ra.chunkBuildCores()),
                    Light.WARN, Confidence.CERTAIN, L.tr(mods.isEmpty() ? "ticksleuth.problem.chunkbuild.what" : "ticksleuth.problem.chunkbuild.what_mods",
                    ra.chunkBuildThreads(), mods), who, null, 0, 0, 0, 0,
                    List.copyOf(actions), null, "TickSleuth"));
        }
    }

    private static void rendererProblem(RenderAnalysis ra, Category cat, String partKey, StaticEnvironment env,
                                        de.ticksleuth.environment.ClientSnapshot client, List<Problem> problems,
                                        java.util.Set<String> covered, double fm) {
        RenderAnalysis.Part part = ra.part(partKey);
        if (part == null || part.share() < 0.10 || part.msPerFrame() < 1.0) {
            return;
        }
        // teuerste Mod in dieser Kategorie
        Map<ModKey, double[]> byMod = new LinkedHashMap<>();
        Map<ModKey, TypeCost> topType = new HashMap<>();
        for (TypeCost t : ra.types()) {
            if (t.category() == cat) {
                double[] v = byMod.computeIfAbsent(t.mod(), k -> new double[2]);
                v[0] += t.msPerTick();
                v[1] += t.instancesPerTick();
                topType.putIfAbsent(t.mod(), t);
            }
        }
        ModKey top = null;
        for (Map.Entry<ModKey, double[]> e : byMod.entrySet()) {
            if (top == null || e.getValue()[0] > byMod.get(top)[0]) {
                top = e.getKey();
            }
        }
        if (top == null) {
            return;
        }
        double ms = byMod.get(top)[0];
        double count = byMod.get(top)[1];
        double share = ms / fm;
        if (share < 0.08) {
            return;
        }
        TypeCost t = topType.get(top);
        boolean entity = cat == Category.ENTITY_RENDER;
        String what = L.tr(entity ? "ticksleuth.problem.renderer.entities" : "ticksleuth.problem.renderer.block_entities");
        boolean tooMany = count >= (entity ? 60 : 100) && t.microsPerCall() < (entity ? 150 : 50);
        List<String> actions = new ArrayList<>();
        String removal = null;
        boolean vanilla = top.equals(ModKey.MINECRAFT);
        if (!vanilla) {
            covered.add(top.id());
            ModConfigFinder.Result cfg = ModConfigFinder.find(top.id(), ModConfigFinder.Purpose.RENDER);
            String cfgText = ModConfigFinder.advice(top.displayName(), cfg, L.tr("ticksleuth.advice.purpose_render"),
                    L.tr("ticksleuth.advice.purpose_render_try"));
            if (cfg.found()) {
                actions.add(cfgText);
            }
            if (tooMany) {
                actions.add(L.tr("ticksleuth.advice.renderer_too_many", count));
            }
            if (entity && client != null && client.entityDistance() > 1.0) {
                actions.add(L.tr("ticksleuth.advice.entity_distance_high", Math.round(client.entityDistance() * 100), VanillaSettings.entityDistance(env)));
            }
            if (!cfg.found()) {
                actions.add(cfgText);
            }
            ModContent.Content c = ModContent.of(top, List.of());
            if (!c.hasContent()) {
                actions.add(top.bundled() ? removeLast(top) : L.tr("ticksleuth.advice.visual_only"));
            } else {
                actions.add(L.tr("ticksleuth.advice.send_report"));
                removal = L.tr("ticksleuth.advice.if_removing", ModContent.removalText(top, List.of()));
            }
        } else {
            actions.add(L.tr("ticksleuth.advice.renderer_vanilla", what, count));
            if (entity && client != null && client.entityDistance() > 1.0) {
                actions.add(L.tr("ticksleuth.advice.entity_distance_high", Math.round(client.entityDistance() * 100), VanillaSettings.entityDistance(env)));
            }
        }
        if (client != null && client.renderDistance() > 12) {
            actions.add(L.tr("ticksleuth.advice.render_distance_count", client.renderDistance(), VanillaSettings.renderDistance(env)));
        }
        // Anteil nicht im Titel – Chat und Fenster hängen ihn selbst an (sonst "72 % der Bildzeit (72 %)")
        String title = L.tr("ticksleuth.problem.renderer.title", cat.displayName(), top.displayName());
        String text = L.tr("ticksleuth.problem.renderer.what", ms, count, what, t.id(), t.microsPerCall(), tooMany
                ? L.tr("ticksleuth.problem.renderer.too_many") : t.microsPerCall() >= (entity ? 150 : 50) ? L.tr("ticksleuth.problem.renderer.expensive") : "");
        problems.add(new Problem("render:" + partKey + ":" + top.id(), title, renderLight(share), Confidence.CERTAIN, text.trim(),
                top.displayName(), null, 0, 0, 0, share, List.copyOf(actions), removal, "TickSleuth"));
    }
}
