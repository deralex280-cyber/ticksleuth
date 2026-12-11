package de.ticksleuth.analysis;

import de.ticksleuth.attribution.ModKey;
import de.ticksleuth.attribution.ModResolver;
import de.ticksleuth.environment.WorldScan;
import de.ticksleuth.i18n.Labels;
import de.ticksleuth.i18n.Txt;
import de.ticksleuth.instrument.Category;
import de.ticksleuth.instrument.ProfileData;
import de.ticksleuth.instrument.TypeStats;
import de.ticksleuth.instrument.WorldgenStats;
import de.ticksleuth.sampler.SamplerResult;
import de.ticksleuth.sampler.ThreadGroups;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Räumliche Auswertung (Phase 6), läuft im TickSleuth-Worker auf den unveränderlichen Daten eines
 * beendeten Fensters: Dimensionen, Hotspot-Cluster mit Mustererkennung, Ticket-Quellen und
 * Weltgenerierung.
 */
public final class WorldAnalyzer {

    /** Chunks unter diesen Kosten bilden keinen Hotspot-Kern. */
    private static final double MIN_CHUNK_MS = 0.03;
    private static final double MIN_HOTSPOT_MS = 0.1;
    private static final int MAX_HOTSPOTS = 15;
    /** Kern-Chunk eines Hotspots: mindestens so teuer bzw. so großer Anteil an der Last. */
    private static final double MIN_CORE_MS = 0.15;
    private static final double CORE_SHARE = 0.01;
    /** Muster für Mod-Mobs/Maschinen zählen nur, wenn sie diesen Anteil der Cluster-Kosten ausmachen. */
    private static final double PATTERN_MIN_SHARE = 0.15;
    /** Wartegründe des Server-Threads, die auf Chunks hindeuten. */
    private static final Set<String> CHUNK_WAITS = Set.of("chunk_load", "chunk_system");

    private WorldAnalyzer() {
    }

    /**
     * @param loadMs Bezugsgröße für Anteile (Server-Thread-Zeit pro Tick)
     */
    public static WorldAnalysis analyze(ProfileData data, SamplerResult sampler, double loadMs) {
        int ticks = Math.max(1, data.serverTicks);
        double seconds = Math.max(0.001, (data.endNanos - data.startNanos) / 1e9);
        // Ortsdaten stammen nur aus jedem SPATIAL_STRIDE-ten Tick: auf deren Anzahl beziehen
        int spatial = Math.max(1, data.spatialTicks);
        double spatialSeconds = seconds * spatial / ticks;
        WorldScan scan = data.worldScan;

        // Typ → Kategorie (für die Auflösung der Typen in Chunks)
        IdentityHashMap<Object, Category> categoryOf = new IdentityHashMap<>();
        for (Category c : Category.values()) {
            for (TypeStats st : data.stats(c).values()) {
                categoryOf.put(st.type, c);
            }
        }
        Map<Object, TypeInfo> typeCache = new IdentityHashMap<>();

        List<WorldAnalysis.Hotspot> hotspots = new ArrayList<>();
        Map<String, Double> chunkCostByDim = new HashMap<>();
        for (var e : data.chunks().entrySet()) {
            String dim = e.getKey().location().toString();
            double sum = 0;
            for (ProfileData.ChunkCost c : e.getValue().values()) {
                sum += c.totalNanos() / 1e6 / spatial;
            }
            chunkCostByDim.put(dim, sum);
            hotspots.addAll(clusters(dim, e.getValue(), spatial, spatialSeconds, loadMs, scan, categoryOf, typeCache));
        }
        hotspots.sort(Comparator.comparingDouble(WorldAnalysis.Hotspot::msPerTick).reversed());
        if (hotspots.size() > MAX_HOTSPOTS) {
            hotspots = new ArrayList<>(hotspots.subList(0, MAX_HOTSPOTS));
        }

        // Sampler: LevelTickEvent-Handler und Warten auf Chunks
        SamplerResult.GroupResult server = sampler != null ? sampler.server() : null;
        Map<String, Double> handlers = new LinkedHashMap<>();
        double chunkWait = 0;
        if (server != null) {
            server.levelTickHandlers().forEach((k, v) -> handlers.put(k, v / ticks));
            for (SamplerResult.WaitCost w : server.waits()) {
                if (CHUNK_WAITS.contains(w.label())) {
                    chunkWait += w.ms() / ticks;
                }
            }
        }

        List<WorldAnalysis.DimensionCost> dims = dimensions(data, scan, ticks, spatial, loadMs, chunkCostByDim, hotspots, handlers);
        double total = 0;
        double empty = 0;
        for (WorldAnalysis.DimensionCost d : dims) {
            total += d.msPerTick();
            if (d.players() == 0) {
                empty += d.msPerTick();
            }
        }
        List<WorldAnalysis.SourceCost> sources = sources(data, scan, spatial);
        WorldAnalysis.WorldgenResult worldgen = worldgen(data.worldgen, sampler, seconds);

        // Lag durch Weltgenerierung bzw. Chunk-IO?
        String type = null;
        Txt reason = null;
        double serverIoMs = worldgen != null ? (worldgen.chunkSave().serverMs() + worldgen.chunkLoad().serverMs()) / ticks : 0;
        boolean generating = worldgen != null && (!worldgen.features().isEmpty() || !worldgen.structureStart().isEmpty()
                || worldgen.samplerWorldgenThreadsMs() > seconds * 100); // Worldgen-Threads > 10 % eines Kerns
        if (loadMs > 0 && chunkWait / loadMs >= 0.25) {
            type = generating ? "WORLDGEN" : "CHUNK_IO";
            reason = Txt.of(generating ? "ticksleuth.world.reason_chunk_wait_gen" : "ticksleuth.world.reason_chunk_wait", chunkWait,
                    chunkWait / loadMs * 100);
        } else if (loadMs > 0 && serverIoMs / loadMs >= 0.25) {
            type = "CHUNK_IO";
            reason = Txt.of("ticksleuth.world.reason_chunk_io", serverIoMs, serverIoMs / loadMs * 100);
        }
        return new WorldAnalysis(List.copyOf(dims), total, empty, handlers, List.copyOf(hotspots), sources, worldgen,
                scan != null ? scan.entities() : List.of(), type, reason, chunkWait, playerSpots(scan),
                scan != null ? scan.dayTimeStart() : -1, scan != null ? scan.dayTimeEnd() : -1);
    }

    private static List<WorldAnalysis.PlayerSpot> playerSpots(WorldScan scan) {
        List<WorldAnalysis.PlayerSpot> out = new ArrayList<>();
        if (scan != null) {
            for (WorldScan.Dimension d : scan.dimensions()) {
                for (WorldScan.PlayerPos p : d.players()) {
                    out.add(new WorldAnalysis.PlayerSpot(p.name(), d.id(), (int) Math.floor(p.x()), (int) Math.floor(p.y()),
                            (int) Math.floor(p.z())));
                }
            }
        }
        return List.copyOf(out);
    }

    // ----------------------------------------------------------- Hotspots

    private record TypeInfo(String id, Category category, ModKey mod) {
    }

    private static TypeInfo typeInfo(Object type, IdentityHashMap<Object, Category> categoryOf, Map<Object, TypeInfo> cache) {
        TypeInfo t = cache.get(type);
        if (t == null) {
            Category c = categoryOf.getOrDefault(type, Category.ENTITY);
            ResourceLocation key = ModCostAnalyzer.registryKey(c, type);
            String id = key != null ? key.toString() : type.getClass().getSimpleName();
            ModKey mod = key != null ? ModResolver.byNamespace(key.getNamespace()) : ModResolver.byClassName(type.getClass().getName());
            t = new TypeInfo(id, c, mod);
            cache.put(type, t);
        }
        return t;
    }

    private static List<WorldAnalysis.Hotspot> clusters(String dim, Long2ObjectOpenHashMap<ProfileData.ChunkCost> chunks,
                                                       int ticks, double seconds, double loadMs, WorldScan scan,
                                                       IdentityHashMap<Object, Category> categoryOf,
                                                       Map<Object, TypeInfo> typeCache) {
        // Kandidaten: Chunks ab MIN_CHUNK_MS
        // Kern-Chunks: deutlich teuer (ab 0,15 ms bzw. 1 % der Last). Nur sie bilden Cluster, und nur
        // direkt benachbarte (Abstand 1). Günstigere Chunks werden höchstens an einen angrenzenden Kern
        // angehängt, verbinden aber keine Kerne – sonst verschmilzt die ganze Spielerumgebung zu einem
        // einzigen riesigen "Hotspot" (im Modpack-Test: 103 Chunks).
        double coreMs = Math.max(MIN_CORE_MS, loadMs * CORE_SHARE);
        List<ProfileData.ChunkCost> cores = new ArrayList<>();
        List<ProfileData.ChunkCost> minor = new ArrayList<>();
        for (ProfileData.ChunkCost c : chunks.values()) {
            double cms = c.totalNanos() / 1e6 / ticks;
            if (cms >= coreMs) {
                cores.add(c);
            } else if (cms >= MIN_CHUNK_MS) {
                minor.add(c);
            }
        }
        int n = cores.size();
        int[] parent = new int[n];
        for (int i = 0; i < n; i++) {
            parent[i] = i;
        }
        Long2ObjectOpenHashMap<Integer> index = new Long2ObjectOpenHashMap<>();
        for (int i = 0; i < n; i++) {
            index.put(cores.get(i).pos, Integer.valueOf(i));
        }
        for (int i = 0; i < n; i++) {
            int cx = ChunkPos.getX(cores.get(i).pos);
            int cz = ChunkPos.getZ(cores.get(i).pos);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    Integer j = index.get(ChunkPos.asLong(cx + dx, cz + dz));
                    if (j != null && j != i) {
                        union(parent, i, j);
                    }
                }
            }
        }
        Map<Integer, List<ProfileData.ChunkCost>> groups = new HashMap<>();
        for (int i = 0; i < n; i++) {
            groups.computeIfAbsent(find(parent, i), k -> new ArrayList<>()).add(cores.get(i));
        }
        // Günstigere Nachbarn an den teuersten angrenzenden Kern hängen
        for (ProfileData.ChunkCost c : minor) {
            int cx = ChunkPos.getX(c.pos);
            int cz = ChunkPos.getZ(c.pos);
            int best = -1;
            long bestNanos = -1;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    Integer j = index.get(ChunkPos.asLong(cx + dx, cz + dz));
                    if (j != null && cores.get(j).totalNanos() > bestNanos) {
                        bestNanos = cores.get(j).totalNanos();
                        best = j;
                    }
                }
            }
            if (best >= 0) {
                groups.get(find(parent, best)).add(c);
            }
        }
        WorldScan.Dimension sd = scan != null ? scan.dimension(dim) : null;
        List<WorldAnalysis.Hotspot> out = new ArrayList<>();
        for (List<ProfileData.ChunkCost> g : groups.values()) {
            double ms = 0;
            double wx = 0;
            double wz = 0;
            int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
            ProfileData.ChunkCost top = g.get(0);
            Map<TypeInfo, long[]> types = new HashMap<>();
            for (ProfileData.ChunkCost c : g) {
                double cms = c.totalNanos() / 1e6 / ticks;
                int cx = ChunkPos.getX(c.pos);
                int cz = ChunkPos.getZ(c.pos);
                ms += cms;
                wx += (cx * 16 + 8) * cms;
                wz += (cz * 16 + 8) * cms;
                minX = Math.min(minX, cx);
                minZ = Math.min(minZ, cz);
                maxX = Math.max(maxX, cx);
                maxZ = Math.max(maxZ, cz);
                if (c.totalNanos() > top.totalNanos()) {
                    top = c;
                }
                for (var te : c.types.entrySet()) {
                    long[] acc = types.computeIfAbsent(typeInfo(te.getKey(), categoryOf, typeCache), k -> new long[2]);
                    acc[0] += te.getValue()[0];
                    acc[1] += te.getValue()[1];
                }
            }
            if (ms < MIN_HOTSPOT_MS) {
                continue;
            }
            int x = (int) Math.round(wx / ms);
            int z = (int) Math.round(wz / ms);
            List<Map.Entry<TypeInfo, long[]>> sorted = new ArrayList<>(types.entrySet());
            sorted.sort(Comparator.comparingLong((Map.Entry<TypeInfo, long[]> e) -> -e.getValue()[0]));
            Map.Entry<TypeInfo, long[]> main = sorted.get(0);
            TypeInfo mt = main.getKey();
            double instances = perUnit(mt.category(), main.getValue()[1], ticks, seconds);
            double micros = main.getValue()[1] > 0 ? main.getValue()[0] / 1e3 / main.getValue()[1] : 0;
            List<Txt> topTypes = new ArrayList<>();
            for (int i = 0; i < Math.min(5, sorted.size()); i++) {
                var e = sorted.get(i);
                topTypes.add(Txt.of("ticksleuth.world.top_type", e.getKey().id(), e.getValue()[0] / 1e6 / ticks,
                        unitText(e.getKey().category(), perUnit(e.getKey().category(), e.getValue()[1], ticks, seconds))));
            }
            List<Txt> pattern = pattern(sorted, ticks, seconds);
            String verdict = verdictKind(mt, instances, micros);
            // Nächster Spieler
            String nearest = null;
            double dist = -1;
            if (sd != null) {
                for (WorldScan.PlayerPos p : sd.players()) {
                    double d = Math.hypot(p.x() - x, p.z() - z);
                    if (dist < 0 || d < dist) {
                        dist = d;
                        nearest = p.name();
                    }
                }
            }
            // Wer hält diese Chunks geladen (ohne Spieler und vorübergehende Tickets)?
            List<Txt> holders = new ArrayList<>();
            if (sd != null) {
                for (WorldScan.TicketSource s : sd.sources()) {
                    if (s.kind() == WorldScan.SourceKind.PLAYER || s.kind() == WorldScan.SourceKind.TEMPORARY) {
                        continue;
                    }
                    for (ProfileData.ChunkCost c : g) {
                        if (Arrays.binarySearch(s.tickingChunks(), c.pos) >= 0) {
                            holders.add(s.mod().isPlatform() ? s.label() : Txt.of("ticksleuth.world.holder_mod", s.label(), s.mod().displayName()));
                            break;
                        }
                    }
                }
            }
            out.add(new WorldAnalysis.Hotspot(dim, x, top.y, z, g.size(), minX, minZ, maxX, maxZ, ms,
                    loadMs > 0 ? ms / loadMs : 0, mt.id(), mt.category().name(), mt.mod().displayName(), instances,
                    micros, pattern, verdict, nearest, dist, List.copyOf(topTypes), List.copyOf(holders)));
        }
        return out;
    }

    /** Entities/Block Entities: Ø Anzahl pro Tick; Block-/Flüssigkeits-Ticks: pro Sekunde. */
    private static double perUnit(Category c, long calls, int ticks, double seconds) {
        return c == Category.ENTITY || c == Category.BLOCK_ENTITY ? calls / (double) ticks : calls / seconds;
    }

    private static Txt unitText(Category c, double v) {
        return Txt.of(c == Category.ENTITY || c == Category.BLOCK_ENTITY ? "ticksleuth.world.unit_count" : "ticksleuth.world.unit_ticks_per_s", v);
    }

    /**
     * "zu viele": je Instanz nicht teurer als üblich, aber in großer Zahl. "teuer pro Instanz":
     * schon einzelne Instanzen kosten viel (mögliche Ineffizienz der Mod). Grobe Schwellen – die
     * Bewertung mit Ampel folgt in Phase 7.
     */
    private static String verdictKind(TypeInfo t, double instances, double micros) {
        if (t.category() == Category.ENTITY || t.category() == Category.BLOCK_ENTITY) {
            double expensive = t.category() == Category.ENTITY ? 500 : 100; // µs pro Instanz und Tick
            if (micros >= expensive) {
                return WorldAnalysis.Hotspot.VERDICT_EXPENSIVE;
            }
            if (instances >= (t.category() == Category.ENTITY ? 40 : 100)) {
                return WorldAnalysis.Hotspot.VERDICT_TOO_MANY;
            }
        }
        return null;
    }

    private static final Set<String> REDSTONE = Set.of("minecraft:repeater", "minecraft:comparator", "minecraft:observer",
            "minecraft:redstone_torch", "minecraft:redstone_wall_torch", "minecraft:redstone_wire", "minecraft:piston",
            "minecraft:sticky_piston", "minecraft:dropper", "minecraft:dispenser", "minecraft:note_block");

    /**
     * Bekannte Muster (Schlüssel "ticksleuth.pattern.…" mit Zahlen; leer = keins). Ein Muster wird nur genannt, wenn es auch einen
     * nennenswerten Teil der Kosten des Clusters ausmacht – viele Lootr-Kisten sind z. B. viele
     * Block Entities, kosten aber fast nichts und sind keine "Maschinenanlage".
     */
    private static List<Txt> pattern(List<Map.Entry<TypeInfo, long[]>> types, int ticks, double seconds) {
        long total = 0;
        for (var e : types) {
            total += e.getValue()[0];
        }
        if (total <= 0) {
            return List.of();
        }
        double[] items = new double[2];      // {Anzahl, ns}
        double[] villagers = new double[2];
        double[] hoppers = new double[2];
        double[] redstone = new double[2];
        Map<String, double[]> entitiesByMod = new HashMap<>();
        Map<String, double[]> beByMod = new HashMap<>();
        Map<String, Boolean> cableMods = new HashMap<>();
        String biggestMob = null;
        double[] biggestMobAcc = {0, 0};
        for (var e : types) {
            TypeInfo t = e.getKey();
            double per = perUnit(t.category(), e.getValue()[1], ticks, seconds);
            double ns = e.getValue()[0];
            switch (t.category()) {
                case ENTITY -> {
                    if (t.id().equals("minecraft:item")) {
                        add(items, per, ns);
                    } else if (t.id().equals("minecraft:villager")) {
                        add(villagers, per, ns);
                    } else {
                        if (per > biggestMobAcc[0]) {
                            biggestMobAcc = new double[]{per, ns};
                            biggestMob = t.id();
                        }
                        if (!t.mod().isPlatform()) {
                            add(entitiesByMod.computeIfAbsent(t.mod().displayName(), k -> new double[2]), per, ns);
                        }
                    }
                }
                case BLOCK_ENTITY -> {
                    if (t.id().equals("minecraft:hopper")) {
                        add(hoppers, per, ns);
                    } else if (!t.mod().isPlatform()) {
                        add(beByMod.computeIfAbsent(t.mod().displayName(), k -> new double[2]), per, ns);
                        String path = t.id().toLowerCase(Locale.ROOT);
                        if (path.contains("cable") || path.contains("pipe") || path.contains("conduit") || path.contains("wire")
                                || path.contains("duct") || path.contains("belt")) {
                            cableMods.put(t.mod().displayName(), true);
                        }
                    }
                }
                case BLOCK_SCHEDULED_TICK -> {
                    if (REDSTONE.contains(t.id())) {
                        add(redstone, per, ns);
                    }
                }
                default -> {
                }
            }
        }
        List<Txt> found = new ArrayList<>();
        if (items[0] >= 100 && items[1] / total >= 0.05) {
            found.add(Txt.of(PATTERN_ITEMS, items[0]));
        }
        if (villagers[0] >= 30 || (villagers[0] >= 5 && villagers[1] / total >= 0.3)) {
            found.add(Txt.of(PATTERN_VILLAGERS, villagers[0], villagers[1] / total * 100));
        }
        if (hoppers[0] >= 50 && hoppers[1] / total >= 0.05) {
            found.add(Txt.of(PATTERN_HOPPERS, hoppers[0]));
        }
        if (redstone[0] >= 20) {
            found.add(Txt.of(PATTERN_REDSTONE, redstone[0]));
        }
        for (var e : entitiesByMod.entrySet()) {
            if (e.getValue()[0] >= 20 && e.getValue()[1] / total >= PATTERN_MIN_SHARE) {
                found.add(Txt.of(PATTERN_MOD_MOBS, e.getKey(), e.getValue()[0], e.getValue()[1] / total * 100));
            }
        }
        if (biggestMob != null && biggestMobAcc[0] >= 40 && biggestMobAcc[1] / total >= PATTERN_MIN_SHARE
                && found.stream().noneMatch(f -> f.key().equals(PATTERN_MOD_MOBS))) {
            found.add(Txt.of(PATTERN_MOB_FARM, biggestMobAcc[0], biggestMob));
        }
        for (var e : beByMod.entrySet()) {
            if (e.getValue()[0] >= 50 && e.getValue()[1] / total >= PATTERN_MIN_SHARE) {
                found.add(Txt.of(cableMods.containsKey(e.getKey()) ? PATTERN_CABLES : PATTERN_MACHINES, e.getKey(), e.getValue()[0],
                        e.getValue()[1] / total * 100));
            }
        }
        return List.copyOf(found);
    }

    /** Muster-Schlüssel (die Bewertung erkennt Muster am Schlüssel, nicht am Text). */
    public static final String PATTERN_ITEMS = "ticksleuth.pattern.items";
    public static final String PATTERN_VILLAGERS = "ticksleuth.pattern.villagers";
    public static final String PATTERN_HOPPERS = "ticksleuth.pattern.hoppers";
    public static final String PATTERN_REDSTONE = "ticksleuth.pattern.redstone";
    public static final String PATTERN_MOD_MOBS = "ticksleuth.pattern.mod_mobs";
    public static final String PATTERN_MOB_FARM = "ticksleuth.pattern.mob_farm";
    public static final String PATTERN_CABLES = "ticksleuth.pattern.cables";
    public static final String PATTERN_MACHINES = "ticksleuth.pattern.machines";

    private static void add(double[] acc, double count, double nanos) {
        acc[0] += count;
        acc[1] += nanos;
    }

    private static int find(int[] p, int i) {
        while (p[i] != i) {
            p[i] = p[p[i]];
            i = p[i];
        }
        return i;
    }

    private static void union(int[] p, int a, int b) {
        int ra = find(p, a);
        int rb = find(p, b);
        if (ra != rb) {
            p[ra] = rb;
        }
    }

    // ---------------------------------------------------------- Dimensionen

    private static List<WorldAnalysis.DimensionCost> dimensions(ProfileData data, WorldScan scan, int ticks, int spatial, double loadMs,
                                                                Map<String, Double> chunkCostByDim,
                                                                List<WorldAnalysis.Hotspot> hotspots,
                                                                Map<String, Double> handlers) {
        Map<String, long[]> measured = new LinkedHashMap<>();
        data.levelNanos().forEach((k, v) -> measured.put(k.location().toString(), v));
        Set<String> ids = new LinkedHashSet<>(measured.keySet());
        if (scan != null) {
            scan.dimensions().forEach(d -> ids.add(d.id()));
        }
        int dimCount = ids.size();
        Txt topHandlers = topHandlerText(handlers, 3);
        List<WorldAnalysis.DimensionCost> out = new ArrayList<>();
        for (String id : ids) {
            long[] v = measured.get(id);
            double total = v != null ? v[0] / 1e6 / ticks : 0;
            double pre = v != null ? v[2] / 1e6 / ticks : 0;
            double post = v != null ? v[3] / 1e6 / ticks : 0;
            double vanilla = Math.max(0, total - pre - post);
            WorldScan.Dimension sd = scan != null ? scan.dimension(id) : null;
            List<WorldAnalysis.SourceSummary> sources = new ArrayList<>();
            Long2ObjectOpenHashMap<ProfileData.ChunkCost> chunkMap = chunkMapFor(data, id);
            if (sd != null) {
                for (WorldScan.TicketSource s : sd.sources()) {
                    sources.add(new WorldAnalysis.SourceSummary(s.key(), s.label(), s.kind().name(), s.mod().id(), s.mod().displayName(),
                            s.tickets(), s.bestLevel(), s.tickingChunks().length, s.loadedChunks(),
                            costIn(s.tickingChunks(), chunkMap, spatial), s.examples()));
                }
            }
            int players = sd != null ? sd.players().size() : 0;
            List<String> names = sd != null ? sd.players().stream().map(WorldScan.PlayerPos::name).toList() : List.of();
            List<WorldAnalysis.Rec> recs = new ArrayList<>();
            Txt verdict = verdict(id, sd, total, pre + post, vanilla, sources, hotspots, topHandlers, dimCount, recs);
            out.add(new WorldAnalysis.DimensionCost(id, total, loadMs > 0 ? total / loadMs : 0, vanilla, pre, post, players,
                    names, sd != null ? sd.loadedChunks() : -1, sd != null ? sd.tickingChunks() : -1,
                    sd != null ? sd.entities() : -1, sd != null ? sd.blockEntityTickers() : -1,
                    sd != null ? sd.forcedChunks() : -1, chunkCostByDim.getOrDefault(id, 0.0), List.copyOf(sources),
                    verdict, List.copyOf(recs)));
        }
        out.sort(Comparator.comparingDouble(WorldAnalysis.DimensionCost::msPerTick).reversed());
        return out;
    }

    private static Long2ObjectOpenHashMap<ProfileData.ChunkCost> chunkMapFor(ProfileData data, String dim) {
        for (var e : data.chunks().entrySet()) {
            if (e.getKey().location().toString().equals(dim)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static double costIn(long[] sortedChunks, Long2ObjectOpenHashMap<ProfileData.ChunkCost> chunkMap, int ticks) {
        if (chunkMap == null || sortedChunks.length == 0) {
            return 0;
        }
        double sum = 0;
        for (ProfileData.ChunkCost c : chunkMap.values()) {
            if (Arrays.binarySearch(sortedChunks, c.pos) >= 0) {
                sum += c.totalNanos() / 1e6 / ticks;
            }
        }
        return sum;
    }

    static Txt topHandlerText(Map<String, Double> handlers, int limit) {
        List<Txt> parts = new ArrayList<>();
        for (var e : handlers.entrySet()) {
            if (parts.size() >= limit) {
                break;
            }
            String k = e.getKey();
            Object name = k.startsWith(Labels.MOD) ? Txt.modName(k.substring(Labels.MOD.length())) : Txt.bucket(k);
            parts.add(Txt.of("ticksleuth.world.handler_ms", name, e.getValue()));
        }
        if (parts.isEmpty()) {
            return null;
        }
        // mehr Handler als angezeigt → "+N weitere" (nie mitten in einem Namen kürzen)
        return handlers.size() > parts.size()
                ? Txt.join(" ", List.of(Txt.join(", ", parts), Txt.of("ticksleuth.list.more", handlers.size() - parts.size())))
                : Txt.join(", ", parts);
    }

    /** Kurzurteil + Empfehlungen einer Dimension. */
    private static Txt verdict(String id, WorldScan.Dimension sd, double total, double handlerMs, double vanillaMs,
                               List<WorldAnalysis.SourceSummary> sources, List<WorldAnalysis.Hotspot> hotspots,
                               Txt topHandlers, int dimCount, List<WorldAnalysis.Rec> recs) {
        if (sd == null) {
            return Txt.of("ticksleuth.dim.verdict.no_snapshot");
        }
        boolean handlersDominate = total > 0 && handlerMs >= total * 0.5;
        List<WorldAnalysis.SourceSummary> holders = sources.stream()
                .filter(s -> !s.kind().equals("PLAYER") && !s.kind().equals("TEMPORARY") && s.tickingChunks() > 0)
                .toList();
        if (!sd.players().isEmpty()) {
            // Auch mit Spielern: Quellen, die zusätzlich etwas kosten (z. B. Spawn-Chunks weit weg vom Spieler)
            holderRecommendations(id, sd, holders.stream().filter(s -> s.chunkCostMs() >= 0.2).toList(), recs);
            for (WorldAnalysis.Hotspot h : hotspots) {
                if (h.dimension().equals(id)) {
                    recs.add(new WorldAnalysis.Rec(null, Txt.of("ticksleuth.dim.rec.top_spot", h.x(), h.y(), h.z(), h.msPerTick(), h.mainType())));
                    break;
                }
            }
            return Txt.of("ticksleuth.dim.verdict.players", sd.players().size());
        }
        if (sd.tickingChunks() <= 0 && holders.isEmpty()) {
            if (handlersDominate) {
                recs.add(new WorldAnalysis.Rec(null, Txt.of("ticksleuth.dim.rec.empty_handlers", total, handlerMs, dimCount,
                        topHandlers == null ? Txt.of("ticksleuth.dim.no_sampler_data") : topHandlers)));
            } else if (total >= 0.05) {
                recs.add(new WorldAnalysis.Rec(null, Txt.of("ticksleuth.dim.rec.empty_vanilla", total)));
            }
            return Txt.of("ticksleuth.dim.verdict.empty");
        }
        holderRecommendations(id, sd, holders, recs);
        if (handlersDominate) {
            recs.add(new WorldAnalysis.Rec(null, Txt.of("ticksleuth.dim.rec.extra_handlers", handlerMs,
                    topHandlers == null ? Txt.of("ticksleuth.dim.no_sampler_data") : topHandlers)));
        }
        return Txt.of("ticksleuth.dim.verdict.no_players", sd.tickingChunks());
    }

    /** Empfehlungen zu Ticket-Quellen, die Chunks tickend halten. */
    private static void holderRecommendations(String id, WorldScan.Dimension sd, List<WorldAnalysis.SourceSummary> holders,
                                              List<WorldAnalysis.Rec> recs) {
        for (WorldAnalysis.SourceSummary s : holders) {
            Object where = s.examples().isEmpty() ? "" : Txt.of("ticksleuth.dim.rec.example", s.examples().get(0));
            Txt text = switch (s.kind()) {
                case "FORCED" -> Txt.of("ticksleuth.dim.rec.forced", s.tickets(), s.chunkCostMs(), where, id, id);
                case "SPAWN" -> s.chunkCostMs() < 0.1 ? null // kostet praktisch nichts – keine Empfehlung nötig
                        : Txt.of("ticksleuth.dim.rec.spawn", s.tickingChunks(), s.chunkCostMs(), sd.spawnChunkRadius());
                case "PORTAL" -> Txt.of("ticksleuth.dim.rec.portal");
                case "MOD" -> Txt.of("ticksleuth.dim.rec.mod", s.label(), s.modName(), s.tickingChunks(), s.chunkCostMs(), where);
                default -> Txt.of("ticksleuth.dim.rec.other", s.label(), s.tickingChunks(), s.chunkCostMs(), where);
            };
            if (text != null) {
                recs.add(new WorldAnalysis.Rec(s.key(), text));
            }
        }
    }

    // ------------------------------------------------------ Ticket-Quellen

    private static List<WorldAnalysis.SourceCost> sources(ProfileData data, WorldScan scan, int ticks) {
        if (scan == null) {
            return List.of();
        }
        record Key(String key, Txt label, String kind, String mod) {
        }
        Map<Key, Object[]> acc = new LinkedHashMap<>(); // {tickets, ticking, loaded, cost, dims, examples}
        for (WorldScan.Dimension d : scan.dimensions()) {
            Long2ObjectOpenHashMap<ProfileData.ChunkCost> chunkMap = chunkMapFor(data, d.id());
            for (WorldScan.TicketSource s : d.sources()) {
                if (s.kind() == WorldScan.SourceKind.TEMPORARY) {
                    continue;
                }
                Key k = new Key(s.key(), s.label(), s.kind().name(), s.mod().displayName());
                Object[] a = acc.computeIfAbsent(k, x -> new Object[]{0, 0, 0, 0.0, new ArrayList<String>(), new ArrayList<String>()});
                a[0] = (int) a[0] + s.tickets();
                a[1] = (int) a[1] + s.tickingChunks().length;
                a[2] = (int) a[2] + s.loadedChunks();
                a[3] = (double) a[3] + costIn(s.tickingChunks(), chunkMap, ticks);
                @SuppressWarnings("unchecked") List<String> dims = (List<String>) a[4];
                dims.add(d.id() + " (" + s.tickingChunks().length + ")");
                @SuppressWarnings("unchecked") List<String> ex = (List<String>) a[5];
                for (String e : s.examples()) {
                    if (ex.size() < 5) {
                        ex.add(d.id() + ": " + e);
                    }
                }
            }
        }
        List<WorldAnalysis.SourceCost> out = new ArrayList<>();
        for (var e : acc.entrySet()) {
            Object[] a = e.getValue();
            @SuppressWarnings("unchecked") List<String> dims = (List<String>) a[4];
            @SuppressWarnings("unchecked") List<String> ex = (List<String>) a[5];
            out.add(new WorldAnalysis.SourceCost(e.getKey().key(), e.getKey().label(), e.getKey().kind(), e.getKey().mod(), (int) a[0], (int) a[1],
                    (int) a[2], (double) a[3], List.copyOf(dims), List.copyOf(ex)));
        }
        out.sort(Comparator.comparingDouble(WorldAnalysis.SourceCost::chunkCostMs).reversed()
                .thenComparing(Comparator.comparingInt(WorldAnalysis.SourceCost::tickingChunks).reversed()));
        return List.copyOf(out);
    }

    // ----------------------------------------------------- Weltgenerierung

    private static WorldAnalysis.WorldgenResult worldgen(WorldgenStats.Window w, SamplerResult sampler, double seconds) {
        if (w == null) {
            return null;
        }
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        Registry<PlacedFeature> features = null;
        Registry<Structure> structures = null;
        try {
            if (server != null) {
                features = server.registryAccess().registryOrThrow(Registries.PLACED_FEATURE);
                structures = server.registryAccess().registryOrThrow(Registries.STRUCTURE);
            }
        } catch (RuntimeException ignored) {
            // ohne Namen
        }
        final Registry<PlacedFeature> fr = features;
        final Registry<Structure> sr = structures;
        // 1.0.1: GC-Pausen aus den längsten Einzelplatzierungen herausrechnen
        long[] gc = de.ticksleuth.monitor.GcMonitor.pauseIntervals(w.startNanos, w.endNanos > 0 ? w.endNanos : System.nanoTime());
        List<WorldAnalysis.WorldgenCost> f = costs(w.features, gc, key -> {
            if (key instanceof PlacedFeature pf) {
                ResourceLocation id = fr != null ? fr.getKey(pf) : null;
                if (id != null) {
                    return id.toString();
                }
                // nicht registriert (inline): Mod der Feature-Klasse + Klassenname
                Class<?> fc = pf.feature().value().feature().getClass();
                return ModResolver.byClassName(fc.getName()).id() + ":inline/" + fc.getSimpleName();
            }
            return null;
        });
        java.util.function.Function<Object, String> structureName = key -> {
            ResourceLocation id = key instanceof Structure st && sr != null ? sr.getKey(st) : null;
            return id != null ? id.toString() : null;
        };
        List<WorldAnalysis.WorldgenCost> sp = costs(w.structurePlace, gc, structureName);
        List<WorldAnalysis.WorldgenCost> ss = costs(w.structureStart, gc, structureName);
        // Sampler: Mods auf den Worldgen-/Chunk-Threads (C2ME, Vanilla-Worker, sonstige "(Weltgenerierung)")
        Map<String, Double> samplerMods = new HashMap<>();
        double threadsMs = 0;
        if (sampler != null) {
            for (SamplerResult.GroupResult g : sampler.groups()) {
                if (g.name().equals(ThreadGroups.SERVER) || ThreadGroups.isClientGroup(g.name()) || g.name().equals(ThreadGroups.VANILLA_IO)) {
                    continue;
                }
                threadsMs += g.busyMs();
                g.buckets().forEach((k, v) -> samplerMods.merge(k, v, Double::sum));
            }
        }
        Map<String, Double> sortedMods = new LinkedHashMap<>();
        samplerMods.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(15)
                .forEach(e -> sortedMods.put(e.getKey(), e.getValue()));
        return new WorldAnalysis.WorldgenResult(seconds, WorldgenStats.featureHookSeen, f, sp, ss,
                single(CHUNK_SAVE, w.chunkSave, gc), single(CHUNK_LOAD, w.chunkLoad, gc), sortedMods, threadsMs);
    }

    private static List<WorldAnalysis.WorldgenCost> costs(Map<Object, WorldgenStats.Entry> map, long[] gc,
                                                          java.util.function.Function<Object, String> namer) {
        Map<String, double[]> merged = new HashMap<>(); // id → {calls, total, server, max}
        Map<String, String> modOf = new HashMap<>();
        Map<String, Map<String, Double>> foreign = new HashMap<>(); // id → (Mod-Anzeigename → ms im Code dieser Mod)
        for (WorldgenStats.Entry e : map.values()) {
            String id = null;
            try {
                id = namer.apply(e.key);
            } catch (RuntimeException ignored) {
                // ohne Namen
            }
            String name = id != null ? id : e.key.getClass().getSimpleName();
            double[] a = merged.computeIfAbsent(name, k -> new double[4]);
            long max = de.ticksleuth.monitor.GcMonitor.withoutPauses(gc, e.maxNanos, e.maxEndNanos);
            a[0] += e.calls.sum();
            a[1] += (e.nanos.sum() - (e.maxNanos - max)) / 1e6;
            a[2] += e.serverNanos.sum() / 1e6;
            a[3] = Math.max(a[3], max / 1e6);
            modOf.put(name, id != null && id.indexOf(':') > 0 ? ModResolver.byNamespace(id.substring(0, id.indexOf(':'))).displayName() : "?");
            e.foreignBy.forEach((mod, ns) -> foreign.computeIfAbsent(name, k -> new HashMap<>())
                    .merge(mod.displayName(), ns.sum() / 1e6, Double::sum));
        }
        List<WorldAnalysis.WorldgenCost> out = new ArrayList<>();
        merged.forEach((k, a) -> {
            Map<String, Double> fb = foreign.getOrDefault(k, Map.of());
            double foreignMs = fb.values().stream().mapToDouble(Double::doubleValue).sum();
            String foreignMod = fb.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
            // Server-Anteil ist nicht GC-bereinigt (unbekannt, auf welchem Thread das Maximum lag) → höchstens die Gesamtzeit
            out.add(new WorldAnalysis.WorldgenCost(k, modOf.get(k), (long) a[0], Math.max(0, a[1]), Math.min(a[2], Math.max(0, a[1])),
                    a[0] > 0 ? Math.max(0, a[1]) / a[0] : 0, a[3], foreignMs, foreignMod));
        });
        // nach Gesamtzeit inklusive fremder Zeit – ein Feature, dessen Zeit fast nur eine andere Mod verursacht, bleibt mit Hinweis sichtbar
        out.sort(Comparator.comparingDouble((WorldAnalysis.WorldgenCost c) -> c.totalMs() + c.foreignMs()).reversed());
        return List.copyOf(out.subList(0, Math.min(40, out.size())));
    }

    /** Kennungen der Chunk-NBT-Messungen (Anzeige "Chunk speichern (NBT)" usw. über die Übersetzung). */
    public static final String CHUNK_SAVE = "chunk_save";
    public static final String CHUNK_LOAD = "chunk_load";

    private static WorldAnalysis.WorldgenCost single(String name, WorldgenStats.Entry e, long[] gc) {
        long calls = e.calls.sum();
        long max = de.ticksleuth.monitor.GcMonitor.withoutPauses(gc, e.maxNanos, e.maxEndNanos);
        double total = (e.nanos.sum() - (e.maxNanos - max)) / 1e6;
        return new WorldAnalysis.WorldgenCost(name, "Minecraft (Vanilla)", calls, total, Math.min(e.serverNanos.sum() / 1e6, total),
                calls > 0 ? total / calls : 0, max / 1e6, 0, null);
    }
}
