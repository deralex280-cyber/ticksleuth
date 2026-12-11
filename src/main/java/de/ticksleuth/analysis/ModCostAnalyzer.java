package de.ticksleuth.analysis;

import de.ticksleuth.attribution.MixinInspector;
import de.ticksleuth.attribution.ModKey;
import de.ticksleuth.attribution.ModResolver;
import de.ticksleuth.instrument.Category;
import de.ticksleuth.instrument.Instrumentation;
import de.ticksleuth.instrument.ProfileData;
import de.ticksleuth.instrument.TypeStats;
import de.ticksleuth.sampler.SamplerResult;
import de.ticksleuth.i18n.Labels;
import de.ticksleuth.i18n.Txt;
import de.ticksleuth.sampler.ThreadGroups;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.material.Fluid;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Wertet ein Analysefenster aus: Instrumentierung (Phase 4) und Stack-Sampler (Phase 5) werden pro
 * Mod zusammengeführt, mit der letzten Normal-Stichprobe verglichen und die wahrscheinlichste
 * Ursache bestimmt. Läuft im TickSleuth-Worker.
 */
public final class ModCostAnalyzer {

    private static final int MAX_TYPES = 200;
    private static final int MIXIN_LOOKUP_LIMIT = 30;
    private static final double MIN_DELTA_MS = 0.05;
    /** Phase 9b: Mindest-Anstieg gegenüber der Normal-Stichprobe, damit er die Hauptursache bestimmt. */
    private static final double MIN_CAUSE_DELTA_MS = 0.5;
    /**
     * Geschätzte Unterbrechung des Server-Threads pro JFR-Sample (Thread anhalten + Stack lesen). Phase 10, direkt gemessen unter
     * Windows (Thread in enger Schleife, Lücken gezählt): ~30 µs je Sample bei 10 ms, ~90 µs bei 4 ms.
     */
    private static final double JFR_PAUSE_MS_PER_SAMPLE = 0.03;

    private ModCostAnalyzer() {
    }

    /**
     * @param data           Instrumentierung des Fensters
     * @param sampler        Sampler-Ergebnis oder null
     * @param normal         letzte Normal-Stichprobe oder null
     */
    public static ProfileResult analyze(ProfileData data, SamplerResult sampler, ProfileResult normal,
                                        long normalAgeSeconds) {
        int ticks = Math.max(1, data.serverTicks);
        double avgTickMs = data.serverTicks > 0 ? data.serverTickNanos / 1e6 / data.serverTicks : 0;
        double durationSeconds = (data.endNanos - data.startNanos) / 1e9;

        // 1) Instrumentierte Typen auflösen und sortieren
        List<TypeCost> sorted = resolveTypes(data, ticks);

        // 2) [I] pro Mod
        Map<ModKey, double[]> perCategory = new LinkedHashMap<>();
        Map<ModKey, Integer> typeCount = new HashMap<>();
        Map<ModKey, TypeCost> topType = new HashMap<>();
        double measured = 0;
        for (TypeCost t : sorted) {
            perCategory.computeIfAbsent(t.mod(), k -> new double[Category.values().length])[t.category().ordinal()] += t.msPerTick();
            typeCount.merge(t.mod(), 1, Integer::sum);
            topType.putIfAbsent(t.mod(), t);
            measured += t.msPerTick();
        }

        // 3) [S] Server-Thread; Bezugsgröße = Tick-Zeit + Arbeit/Warten zwischen den Ticks
        SamplerResult.GroupResult server = sampler != null ? sampler.server() : null;
        double loadMs = avgTickMs + (server != null ? server.betweenTicksMs() / ticks : 0);
        List<ModCost> mods = merge(perCategory, typeCount, topType, server, ticks, loadMs, normal);
        mods.sort(Comparator.comparingDouble((ModCost m) -> server != null ? m.samplerSelfMs() : m.msPerTick()).reversed());

        // 4) Dimensionen
        Map<String, Double> dims = new LinkedHashMap<>();
        data.levelNanos().forEach((dim, v) -> dims.put(dim.location().toString(), v[0] / 1e6 / ticks));

        // 5) Nicht zugeordnet
        double instrUnattributed = avgTickMs <= 0 ? 0 : Math.max(0, 1 - measured / avgTickMs);
        double samplerUnattributed = server != null && server.inTickMs() > 0
                ? server.unattributedInTickMs() / server.inTickMs() : Double.NaN;

        // 6) Hauptursache
        Cause cause = mainCause(mods, normal, server);

        // 7) Messaufwand
        double instrMs = data.totalMeasurements() * Instrumentation.nanosPerMeasurement() / 1e6 / ticks;
        double pauseMs = 0;
        double cpuPercent = 0;
        if (sampler != null) {
            // tatsächlich genommene JFR-Samples des Server-Threads (busyMs ist hochgerechnet)
            boolean jfr = sampler.backend().key() != null && sampler.backend().key().startsWith("ticksleuth.sampler.backend_jfr");
            double jfrSamples = server != null && jfr && server.resolutionMs() > 0
                    ? server.busyMs() / server.resolutionMs() : 0;
            // Sonde: im JFR-Modus nur Zustandsabfragen bzw. Stack eines ohnehin wartenden Threads →
            // keine Verzögerung; im Fallback hält jede Abfrage den Thread kurz an.
            double probePause = jfr ? 0 : sampler.probeNanos() / 1e6;
            pauseMs = (jfrSamples * JFR_PAUSE_MS_PER_SAMPLE + probePause) / ticks;
            cpuPercent = sampler.durationSeconds() > 0 ? sampler.samplerCpuMs() / (sampler.durationSeconds() * 1000) * 100 : 0;
        }
        double estimated = avgTickMs > 0 ? (instrMs + pauseMs) / avgTickMs * 100 : 0;
        // gemessener Messaufwand: letzter Selbsttest der vollständigen Analyse (/ticksleuth selftest)
        de.ticksleuth.monitor.SelfTest.Result st = de.ticksleuth.monitor.SelfTest.last(de.ticksleuth.monitor.SelfTest.Mode.FULL);
        ProfileResult.Overhead overhead = new ProfileResult.Overhead(instrMs, pauseMs, cpuPercent, estimated,
                st != null ? st.meanPercent() : Double.NaN, st != null ? st.rounds() : 0, st != null ? st.ciPercent() : Double.NaN,
                st != null && st.reliable());

        return new ProfileResult(data.kind, durationSeconds, data.serverTicks, avgTickMs, measured,
                List.copyOf(mods), List.copyOf(sorted.subList(0, Math.min(MAX_TYPES, sorted.size()))),
                dims, normal != null ? normalAgeSeconds : -1, cause.mod, cause.reason, cause.detail,
                sampler, instrUnattributed, samplerUnattributed, overhead, ProfileResult.UNIT_TICK, loadMs, world(data, sampler, loadMs), null);
    }

    /**
     * Client-Analyse: nur Sampler-Daten des Render-Threads, bezogen auf Bilder statt Ticks.
     */
    public static ProfileResult analyzeClient(SamplerResult sampler, int frames, double seconds) {
        return analyzeClient(sampler, frames, seconds, null);
    }

    /**
     * Client-Analyse mit Render-Messung (Phase 9): Block-Entity-/Entity-Renderer und Partikel als [I] pro Mod,
     * dazu die Aufschlüsselung der Bildzeit ({@link RenderAnalysis}).
     */
    public static ProfileResult analyzeClient(SamplerResult sampler, int frames, double seconds, de.ticksleuth.instrument.RenderSample rs) {
        int n = Math.max(1, frames);
        double avgFrameMs = seconds * 1000 / n;
        SamplerResult.GroupResult render = sampler != null ? sampler.group(ThreadGroups.RENDER) : null;
        // JFR erfasst auch den Render-Thread nicht in jedem Intervall (ohne Sonde keine exakte
        // Hochrechnung). Leerlauf (FPS-Limit) ist bereits herausgefiltert; der Rest der Bildzeit ist
        // Arbeit des Render-Threads. Deshalb wird die gesampelte Arbeit auf die Bildzeit verteilt:
        // Divisor = gesampelte Zeit / Ø Bildzeit statt Anzahl Bilder. (Grenze: Zeit im Grafiktreiber
        // erfasst JFR seltener als Java-Code – sie ist eher unterschätzt.)
        double divisor = n;
        if (render != null && render.busyMs() + render.waitMs() > 0 && avgFrameMs > 0) {
            double sampled = render.busyMs() + render.waitMs();
            double activeShare = sampled / (sampled + render.idleMs());
            divisor = sampled / (avgFrameMs * activeShare);
        }
        // [I] Render-Messung pro Mod (ms pro Bild)
        List<TypeCost> renderTypes = rs != null ? renderTypes(rs, n) : List.of();
        Map<ModKey, double[]> perCategory = new LinkedHashMap<>();
        Map<ModKey, Integer> typeCount = new HashMap<>();
        Map<ModKey, TypeCost> topType = new HashMap<>();
        for (TypeCost t : renderTypes) {
            perCategory.computeIfAbsent(t.mod(), k -> new double[Category.values().length])[t.category().ordinal()] += t.msPerTick();
            typeCount.merge(t.mod(), 1, Integer::sum);
            topType.putIfAbsent(t.mod(), t);
        }
        List<ModCost> mods = merge(perCategory, typeCount, topType, render, divisor, avgFrameMs, null);
        mods.sort(Comparator.comparingDouble((ModCost m) -> Double.isNaN(m.samplerSelfMs()) ? m.msPerTick() : Math.max(m.samplerSelfMs(), m.msPerTick()))
                .reversed());
        Cause cause = mainCause(mods, null, render);
        double unattributed = render != null && render.busyMs() > 0
                ? render.buckets().getOrDefault(Labels.UNATTRIBUTED, 0.0) / render.busyMs() : Double.NaN;
        double cpu = sampler != null && sampler.durationSeconds() > 0
                ? sampler.samplerCpuMs() / (sampler.durationSeconds() * 1000) * 100 : 0;
        double measured = renderTypes.stream().mapToDouble(TypeCost::msPerTick).sum();
        double idleShare = render != null && render.busyMs() + render.waitMs() + render.idleMs() > 0
                ? render.idleMs() / (render.busyMs() + render.waitMs() + render.idleMs()) : 0;
        RenderAnalysis ra = rs != null ? renderAnalysis(rs, renderTypes, mods, sampler, render, divisor, avgFrameMs, n, idleShare) : null;
        return new ProfileResult(ProfileData.Kind.CLIENT, seconds, frames, avgFrameMs, measured, List.copyOf(mods),
                List.copyOf(renderTypes.subList(0, Math.min(MAX_TYPES, renderTypes.size()))),
                Map.of(), -1, cause.mod, cause.reason, cause.detail, sampler, Double.NaN, unattributed,
                new ProfileResult.Overhead(0, 0, cpu, 0, Double.NaN, 0, Double.NaN, false), ProfileResult.UNIT_FRAME, avgFrameMs, null, ra);
    }

    /** Render-Typen (ms pro Bild): Block-Entity-/Entity-Typen exakt, Partikel nach Anzahl aufgeteilt. */
    private static List<TypeCost> renderTypes(de.ticksleuth.instrument.RenderSample rs, int frames) {
        List<TypeCost> out = new ArrayList<>();
        double f = Math.max(1, rs.frames() > 0 ? rs.frames() : frames);
        addRenderTypes(out, rs.blockEntities(), Category.BLOCK_ENTITY_RENDER, f);
        addRenderTypes(out, rs.entities(), Category.ENTITY_RENDER, f);
        long total = 0;
        for (long c : rs.particleCounts().values()) {
            total += c;
        }
        double particleMs = rs.particleNanos() / 1e6 / f;
        if (total > 0 && particleMs > 0) {
            double samples = Math.max(1, rs.particleCountSamples());
            for (Map.Entry<Class<?>, Long> e : rs.particleCounts().entrySet()) {
                double share = e.getValue() / (double) total;
                String cls = e.getKey().getName();
                out.add(new TypeCost(cls.substring(cls.lastIndexOf('.') + 1), Category.PARTICLE, ModResolver.byClassName(cls),
                        particleMs * share, e.getValue() / samples, 0, 0, List.of()));
            }
        }
        out.sort(Comparator.comparingDouble(TypeCost::msPerTick).reversed());
        return out;
    }

    private static void addRenderTypes(List<TypeCost> out, Map<Object, long[]> map, Category cat, double frames) {
        for (Map.Entry<Object, long[]> e : map.entrySet()) {
            long[] v = e.getValue();
            ResourceLocation key = registryKey(cat, e.getKey());
            ModKey mod = key != null ? ModResolver.byNamespace(key.getNamespace()) : ModResolver.byClassName(e.getKey().getClass().getName());
            out.add(new TypeCost(key != null ? key.toString() : String.valueOf(e.getKey()), cat, mod, v[0] / 1e6 / frames,
                    v[1] / frames, v[1] > 0 ? v[0] / 1e3 / v[1] : 0, v[2] / 1e6, List.of()));
        }
    }

    /** Aufschlüsselung der Bildzeit (Phase 9). */
    private static RenderAnalysis renderAnalysis(de.ticksleuth.instrument.RenderSample rs, List<TypeCost> types, List<ModCost> mods,
                                                 SamplerResult sampler, SamplerResult.GroupResult render, double divisor,
                                                 double frameMs, int frames, double idleShare) {
        double be = 0;
        double en = 0;
        double pa = 0;
        int beCount = 0;
        int enCount = 0;
        for (TypeCost t : types) {
            switch (t.category()) {
                case BLOCK_ENTITY_RENDER -> {
                    be += t.msPerTick();
                    beCount += (int) Math.round(t.instancesPerTick());
                }
                case ENTITY_RENDER -> {
                    en += t.msPerTick();
                    enCount += (int) Math.round(t.instancesPerTick());
                }
                case PARTICLE -> pa += t.msPerTick();
                default -> {
                }
            }
        }
        // Partikel pro Mod
        Map<ModKey, double[]> pm = new LinkedHashMap<>();
        double onScreen = 0;
        for (TypeCost t : types) {
            if (t.category() == Category.PARTICLE) {
                double[] v = pm.computeIfAbsent(t.mod(), k -> new double[2]);
                v[0] += t.instancesPerTick();
                v[1] += t.msPerTick();
                onScreen += t.instancesPerTick();
            }
        }
        List<RenderAnalysis.ParticleMod> particles = new ArrayList<>();
        for (Map.Entry<ModKey, double[]> e : pm.entrySet()) {
            particles.add(new RenderAnalysis.ParticleMod(e.getKey().id(), e.getKey().displayName(), e.getValue()[0],
                    onScreen > 0 ? e.getValue()[0] / onScreen : 0, e.getValue()[1]));
        }
        particles.sort(Comparator.comparingDouble(RenderAnalysis.ParticleMod::count).reversed());

        // Shader (Iris/Oculus) und Warten auf die Grafikkarte
        double shaderMs = 0;
        for (ModCost m : mods) {
            String id = m.mod().id();
            if ((id.equals("iris") || id.equals("oculus")) && !Double.isNaN(m.samplerCulpritMs())) {
                shaderMs += m.samplerCulpritMs();
            }
        }
        double gpuWait = render != null && divisor > 0 ? render.waitMs() / divisor : 0;

        // Chunk-Bau auf eigenen Threads
        double cores = 0;
        List<Txt> groupNames = new ArrayList<>();
        Map<ModKey, Double> buildMods = new LinkedHashMap<>();
        if (sampler != null && sampler.durationSeconds() > 0) {
            double windowMs = sampler.durationSeconds() * 1000;
            for (SamplerResult.GroupResult g : sampler.groups()) {
                String lower = g.name().toLowerCase(Locale.ROOT);
                boolean build = (g.name().startsWith(ThreadGroups.CLIENT_PREFIX) && (lower.contains("chunk") || lower.contains("section")
                        || lower.contains("builder") || lower.contains("task executor"))) || g.name().equals(ThreadGroups.VANILLA_WORKERS);
                if (!build || g.busyMs() <= 0) {
                    continue;
                }
                cores += g.busyMs() / windowMs;
                groupNames.add(g.name().equals(ThreadGroups.VANILLA_WORKERS) ? Txt.of("ticksleuth.render.vanilla_workers_build")
                        : Txt.literal(g.name().substring(ThreadGroups.CLIENT_PREFIX.length())));
                for (SamplerResult.ModSample s : g.mods()) {
                    if (!s.mod().isInfrastructure() || s.mod().equals(ModKey.MINECRAFT)) {
                        buildMods.merge(s.mod(), s.culpritMs() / windowMs, Double::sum);
                    }
                }
            }
        }
        List<RenderAnalysis.ModLoad> loads = new ArrayList<>();
        buildMods.forEach((k, v) -> {
            if (v >= 0.01) {
                loads.add(new RenderAnalysis.ModLoad(k.id(), k.displayName(), v));
            }
        });
        loads.sort(Comparator.comparingDouble(RenderAnalysis.ModLoad::cores).reversed());

        double fm = Math.max(0.001, frameMs);
        List<RenderAnalysis.Part> parts = new ArrayList<>();
        parts.add(new RenderAnalysis.Part("blockEntities", Txt.of("ticksleuth.render.part.block_entities"), be, be / fm,
                Txt.of("ticksleuth.render.part.block_entities.detail", beCount)));
        parts.add(new RenderAnalysis.Part("entities", Txt.of("ticksleuth.render.part.entities"), en, en / fm,
                Txt.of("ticksleuth.render.part.entities.detail", enCount)));
        parts.add(new RenderAnalysis.Part("particles", Txt.of("ticksleuth.render.part.particles"), pa, pa / fm,
                Txt.of("ticksleuth.render.part.particles.detail", onScreen)));
        if (rs.shaderPack() != null || shaderMs > 0.01) {
            parts.add(new RenderAnalysis.Part("shader", Txt.of("ticksleuth.render.part.shader"), shaderMs, shaderMs / fm,
                    rs.shaderPack() != null ? Txt.of("ticksleuth.render.part.shader.active", rs.shaderPack())
                            : Txt.of("ticksleuth.render.part.shader.none")));
        }
        parts.add(new RenderAnalysis.Part("gpu", Txt.of("ticksleuth.render.part.gpu"), gpuWait, gpuWait / fm,
                Txt.of("ticksleuth.render.part.gpu.detail")));
        // Leerlauf: der Render-Thread wartet absichtlich (Max. Bildrate, VSync) – keine Last
        double idle = fm * Math.max(0, Math.min(1, idleShare));
        if (idle >= 0.01) {
            parts.add(new RenderAnalysis.Part("idle", Txt.of("ticksleuth.render.part.idle"), idle, idle / fm, Txt.of("ticksleuth.render.part.idle.detail")));
        }
        double rest = Math.max(0, fm - be - en - pa - shaderMs - gpuWait - idle);
        parts.add(new RenderAnalysis.Part("rest", Txt.of("ticksleuth.render.part.rest"), rest, rest / fm,
                Txt.of("ticksleuth.render.part.rest.detail")));
        parts.sort(Comparator.comparingDouble(RenderAnalysis.Part::msPerFrame).reversed());
        List<TypeCost> top = new ArrayList<>(types.subList(0, Math.min(40, types.size())));
        return new RenderAnalysis(frameMs, rs.frames() > 0 ? rs.frames() : frames, List.copyOf(parts), List.copyOf(top),
                List.copyOf(particles), onScreen, cores, groupNames.isEmpty() ? null : Txt.join(", ", groupNames), List.copyOf(loads),
                rs.shaderPack(), rs.shaderToggleKey(), shaderMs, gpuWait);
    }

    // ------------------------------------------------------------- Interna

    /** Räumliche Auswertung (Phase 6); Fehler dort dürfen die Mod-Auswertung nie verhindern. */
    private static WorldAnalysis world(ProfileData data, SamplerResult sampler, double loadMs) {
        try {
            return WorldAnalyzer.analyze(data, sampler, loadMs);
        } catch (RuntimeException e) {
            de.ticksleuth.TickSleuth.LOGGER.warn("[TickSleuth] Spatial analysis failed: {}", e.toString(), e);
            return null;
        }
    }

    private static List<TypeCost> resolveTypes(ProfileData data, int ticks) {
        List<TypeCost> types = new ArrayList<>();
        List<Class<?>> sampleClasses = new ArrayList<>();
        // 1.0.1: GC-Pausen stecken in der längsten Einzelmessung, wenn sie hineinfielen ("Zombie 24,7 ms" war eine GC-Pause)
        long[] gc = de.ticksleuth.monitor.GcMonitor.pauseIntervals(data.startNanos, data.endNanos > 0 ? data.endNanos : System.nanoTime());
        for (Category category : Category.values()) {
            for (TypeStats s : data.stats(category).values()) {
                ResourceLocation key = registryKey(category, s.type);
                String id = key != null ? key.toString() : s.sampleClass.getName();
                ModKey mod = key != null ? ModResolver.byNamespace(key.getNamespace()) : ModResolver.byClassName(s.sampleClass.getName());
                long max = de.ticksleuth.monitor.GcMonitor.withoutPauses(gc, s.maxNanos, s.maxEndNanos);
                long totalNanos = s.totalNanos - (s.maxNanos - max);
                types.add(new TypeCost(id, category, mod, totalNanos / 1e6 / ticks, s.calls / (double) ticks,
                        s.calls > 0 ? totalNanos / 1e3 / s.calls : 0, max / 1e6, List.of()));
                sampleClasses.add(s.sampleClass);
            }
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < types.size(); i++) {
            order.add(i);
        }
        order.sort(Comparator.comparingDouble((Integer i) -> types.get(i).msPerTick()).reversed());
        List<TypeCost> sorted = new ArrayList<>();
        int lookups = 0;
        for (int i : order) {
            TypeCost t = types.get(i);
            if (t.mod().equals(ModKey.MINECRAFT) && lookups < MIXIN_LOOKUP_LIMIT) {
                lookups++;
                t = new TypeCost(t.id(), t.category(), t.mod(), t.msPerTick(), t.instancesPerTick(), t.microsPerCall(),
                        t.maxMs(), MixinInspector.mixinMods(sampleClasses.get(i)));
            }
            sorted.add(t);
        }
        return sorted;
    }

    private static List<ModCost> merge(Map<ModKey, double[]> perCategory, Map<ModKey, Integer> typeCount,
                                       Map<ModKey, TypeCost> topType, SamplerResult.GroupResult group,
                                       double ticks, double avgMs, ProfileResult normal) {
        Set<ModKey> keys = new LinkedHashSet<>(perCategory.keySet());
        if (group != null) {
            group.mods().forEach(m -> keys.add(m.mod()));
        }
        List<ModCost> out = new ArrayList<>();
        for (ModKey key : keys) {
            double[] cats = perCategory.getOrDefault(key, new double[Category.values().length]);
            double instr = 0;
            for (double v : cats) {
                instr += v;
            }
            double self = Double.NaN;
            double total = Double.NaN;
            double culprit = Double.NaN;
            double viaMixin = Double.NaN;
            double wrapped = Double.NaN;
            List<SamplerResult.MethodCost> methods = List.of();
            if (group != null) {
                SamplerResult.ModSample s = group.mod(key.id());
                self = s != null ? s.selfMs() / ticks : 0;
                total = s != null ? s.totalMs() / ticks : 0;
                culprit = s != null ? s.culpritMs() / ticks : 0;
                viaMixin = s != null ? s.viaMixinMs() / ticks : 0;
                wrapped = s != null ? s.wrappedMs() / ticks : 0;
                if (s != null) {
                    methods = s.topMethods().stream()
                            .map(mc -> new SamplerResult.MethodCost(mc.method(), mc.ms() / ticks, mc.mixinFrom()))
                            .toList();
                }
            }
            double best = Math.max(instr, Double.isNaN(culprit) ? 0 : culprit);
            double normalBest = Double.NaN;
            if (normal != null) {
                ModCost n = normal.mod(key.id());
                normalBest = n != null ? n.bestMs() : 0;
            }
            out.add(new ModCost(key, instr, avgMs > 0 ? instr / avgMs : 0, cats, typeCount.getOrDefault(key, 0),
                    topType.get(key), self, total, culprit, viaMixin, wrapped, methods, best, avgMs > 0 ? best / avgMs : 0, normalBest));
        }
        return out;
    }

    private record Cause(ModCost mod, Txt reason, Txt detail) {
    }

    /**
     * Hauptursache: mit Normal-Stichprobe die Mod mit dem größten Anstieg der verursachten Zeit;
     * sonst die teuerste echte Mod – außer Vanilla dominiert deutlich (dann Vanilla mit Teilsystem).
     */
    private static Cause mainCause(List<ModCost> mods, ProfileResult normal, SamplerResult.GroupResult group) {
        ModCost cause = null;
        Txt reason = null;
        // Ausgeschlossene Mods (Config) und Performance-Mods (KnownMods) werden nie Hauptursache: Letztere erledigen Vanilla-
        // Arbeit nur anders bzw. schneller (Phase 10: "Lithium 43 %" bei 580 gestapelten Tieren – das Schieben ist Vanilla-Arbeit).
        java.util.Set<String> excluded = new java.util.HashSet<>(de.ticksleuth.config.TickSleuthConfig.excludedMods());
        for (de.ticksleuth.environment.KnownMods.Group g : de.ticksleuth.environment.KnownMods.GROUPS) {
            excluded.addAll(g.modIds());
        }
        excluded.add(de.ticksleuth.TickSleuth.MODID); // nie sich selbst (eigene Kosten = Messaufwand bzw. offenes Fenster)
        if (normal != null) {
            double best = MIN_DELTA_MS;
            double totalIncrease = 0;
            for (ModCost m : mods) {
                if (m.mod().equals(ModKey.JAVA) || m.mod().equals(ModKey.LIBRARY) || m.mod().equals(ModKey.UNKNOWN)) {
                    continue;
                }
                double d = m.deltaMsPerTick();
                if (d > 0) {
                    totalIncrease += d;
                }
                if (d > best && !excluded.contains(m.mod().id())) {
                    best = d;
                    cause = m;
                }
            }
            // Phase 9b: ein Anstieg um wenige Zehntel ms ist Rauschen – im Modpack wurde sonst bei einer ruhigen manuellen
            // Messung "Creeper Overhaul, +0,1 ms (0 % der Tick-Zeit)" zur Hauptursache. Dann zählt der größte Anteil.
            if (cause != null && best < MIN_CAUSE_DELTA_MS) {
                cause = null;
            }
            if (cause != null) {
                reason = Txt.of("ticksleuth.cause.reason_delta",
                        cause.deltaMsPerTick(), totalIncrease > 0 ? cause.deltaMsPerTick() / totalIncrease * 100 : 0);
            }
        }
        if (cause == null) {
            ModCost topMod = null;
            ModCost vanilla = null;
            for (ModCost m : mods) {
                if (m.mod().equals(ModKey.MINECRAFT)) {
                    vanilla = m;
                } else if (!m.mod().isInfrastructure() && !excluded.contains(m.mod().id())
                        && (topMod == null || m.bestMs() > topMod.bestMs())) {
                    topMod = m;
                }
            }
            if (topMod != null && (vanilla == null || topMod.bestMs() * 2 >= vanilla.bestMs())) {
                cause = topMod;
            } else if (vanilla != null && vanilla.bestMs() > 0) {
                cause = vanilla;
            } else {
                cause = topMod;
            }
            if (cause != null) {
                reason = Txt.of(normal == null ? "ticksleuth.cause.reason_largest_no_normal" : "ticksleuth.cause.reason_largest");
            }
        }
        return new Cause(cause, reason, cause != null ? detail(cause, group) : null);
    }

    /** Was genau an der Ursache teuer ist. */
    private static Txt detail(ModCost m, SamplerResult.GroupResult group) {
        if (m.mod().equals(ModKey.MINECRAFT) && group != null) {
            // Vanilla: größter Topf laut Sampler (Teilsystem oder Wartegrund), falls größer als der teuerste Typ
            for (Map.Entry<String, Double> e : group.buckets().entrySet()) {
                String k = e.getKey();
                if (k.startsWith(Labels.VANILLA) || k.startsWith(Labels.WAIT)) {
                    Txt sub = k.startsWith(Labels.WAIT) ? Txt.of("ticksleuth.cause.waiting_for", Txt.wait(k.substring(Labels.WAIT.length())))
                            : Txt.subsystem(k.substring(Labels.VANILLA.length()));
                    if (m.topType() == null || m.topType().msPerTick() * 2 < m.samplerCulpritMs()) {
                        return sub;
                    }
                    break;
                }
            }
        }
        if (m.topType() != null && m.topType().msPerTick() >= m.bestMs() * 0.3) {
            return Txt.of("ticksleuth.cause.detail_type", m.topType().id(), m.topType().category(), Math.round(m.topType().instancesPerTick()));
        }
        if (!m.topMethods().isEmpty()) {
            SamplerResult.MethodCost mc = m.topMethods().get(0);
            return mc.mixinFrom() != null ? Txt.of("ticksleuth.cause.detail_method_mixin", mc.method()) : Txt.literal(mc.method());
        }
        return m.topType() != null ? Txt.literal(m.topType().id()) : null;
    }

    static ResourceLocation registryKey(Category category, Object type) {
        try {
            return switch (category) {
                case ENTITY, ENTITY_RENDER -> BuiltInRegistries.ENTITY_TYPE.getKey((EntityType<?>) type);
                case BLOCK_ENTITY, BLOCK_ENTITY_RENDER -> BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey((BlockEntityType<?>) type);
                case PARTICLE -> null; // Partikel: Klasse → Mod
                case BLOCK_RANDOM_TICK, BLOCK_SCHEDULED_TICK -> BuiltInRegistries.BLOCK.getKey((Block) type);
                case FLUID_TICK -> BuiltInRegistries.FLUID.getKey((Fluid) type);
            };
        } catch (RuntimeException e) {
            return null;
        }
    }
}
