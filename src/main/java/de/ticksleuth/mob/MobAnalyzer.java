package de.ticksleuth.mob;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.i18n.Bi;
import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Labels;
import de.ticksleuth.report.ReportLang;
import de.ticksleuth.analysis.ModConfigFinder;
import de.ticksleuth.attribution.MixinInspector;
import de.ticksleuth.attribution.ModKey;
import de.ticksleuth.attribution.ModResolver;
import de.ticksleuth.core.TickSleuthWorker;
import de.ticksleuth.sampler.SamplerSession;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.behavior.GateBehavior;
import net.minecraft.world.entity.ai.behavior.OneShot;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.npc.Villager;
import net.minecraft.world.entity.npc.VillagerProfession;
import net.minecraft.core.registries.BuiltInRegistries;
import net.neoforged.fml.loading.FMLPaths;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Wertet eine Mob-Diagnose aus: Zustand jedes Mobs lesen (Server-Thread, nur lesen), Kosten nach
 * KI-Teilen und Mods aufschlüsseln und daraus Befunde mit umsetzbaren Empfehlungen ableiten (Worker).
 */
public final class MobAnalyzer {

    /** Letztes Ergebnis in beiden Sprachen (Phase 9: Mobs-Tab im TickSleuth-Fenster). */
    private static volatile Bi<MobReport> last;

    /** @return letztes Ergebnis in der Sprache des aktuellen Threads oder null */
    public static MobReport last() {
        Bi<MobReport> b = last;
        return b == null ? null : b.get();
    }

    private static final DateTimeFormatter FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss").withZone(ZoneId.systemDefault());
    private static final Pattern LAMBDA = Pattern.compile("([A-Za-z_$][\\w$]*(?:\\.[A-Za-z_$][\\w$]*)+)\\$\\$Lambda");
    private static final Pattern MEMORY = Pattern.compile("memory=([a-z0-9_.:/-]+)");
    private static final int POI_RADIUS = 48;
    static final double MIN_SHARE = 0.15;
    /** Kennungen von KI-Teilen ohne eigene Klasse (Pfadfindung nach Auslöser, Gruppen, Rest, Event-Handler). */
    static final String PATH_PREFIX = "path:";
    static final String PATH_DIRECT = "direct";
    static final String GROUP_SUFFIX = " (group)";
    static final String BEHAVIOR_GROUPS = "behavior_groups";
    static final String REST = "Rest";
    static final String HANDLERS = "EntityTickEvent";
    /** Schweregrade der Befunde (sprachunabhängig, auch im JSON). */
    static final String HIGH = "high";
    static final String MEDIUM = "medium";
    static final String LOW = "low";

    /** Bekannte Vanilla-KI-Teile: Name → Übersetzungsschlüssel ("ticksleuth.mob.part.<…>"). */
    private static final Map<String, String> LABELS = new HashMap<>();

    static {
        String[] known = {"AcquirePoi (home)", "AcquirePoi (job_site)", "AcquirePoi (potential_job_site)", "AcquirePoi (meeting_point)",
                "PoiCompetitorScan", "ValidateNearbyPoi", "YieldJobSite", "GoToPotentialJobSite", "AssignProfessionFromJobSite",
                "ResetProfession", "SetWalkTargetFromBlockMemory", "MoveToTargetSink", "LookAtTargetSink", "InteractWithDoor", "SleepInBed",
                "WakeUp", "HarvestFarmland", "UseBonemeal", "WorkAtPoi", "WorkAtComposter", "TradeWithVillager", "VillagerMakeLove",
                "SocializeAtBell", "SetLookAndInteract", "GoToClosestVillage", "StrollAroundPoi", "StrollToPoi", "StrollToPoiList",
                "VillageBoundRandomStroll", "VillagerPanicTrigger", "VillagerCalmDown", "GoToWantedItem", "SetClosestHomeAsWalkTarget",
                "ReactToBell", "LocateHidingPlace", "RingBell", "SetRaidStatus", "GiveGiftToHero", "ShowTradesToPlayer",
                "LookAndFollowTradingPlayerSink", "JumpOnBed", "PlayTagWithOtherKids", "InsideBrownianWalk", "NearestLivingEntitySensor",
                "VillagerHostilesSensor", "NearestItemSensor", "NearestBedSensor", "SecondaryPoiSensor", "GolemSensor",
                "VillagerBabiesSensor", "PlayerSensor", "HurtBySensor", (String) MobDiag.BRAIN, (String) MobDiag.GOALS,
                (String) MobDiag.NAVIGATION, BEHAVIOR_GROUPS, REST, HANDLERS, SamplerSession.AI_PART_OTHER};
        for (String k : known) {
            LABELS.put(k, "ticksleuth.mob.part." + k.replaceAll("[^A-Za-z0-9]+", "_").replaceAll("_+$", ""));
        }
    }

    private MobAnalyzer() {
    }

    // =================================================================== Momentaufnahme

    /** Ein aufgelöstes KI-Teil eines Mobs (Server-Thread). */
    private record RawPart(String name, String mod, long nanos, long calls, long starts) {
    }

    /** Zustand eines Mobs (nur Werte, im Worker auswertbar). */
    private record Snap(int id, String uuid, String name, String type, String typeMod, BlockPos pos, boolean villager,
                        String profession, boolean jobless, boolean baby, BlockPos job, BlockPos home, BlockPos meeting,
                        BlockPos potentialJob, BlockPos walkTarget, long cantReachSeconds, boolean panicking, String hostile,
                        boolean sleeping, String vehicle, boolean trading, int nearbyEntities, int nearbyVillagers,
                        long totalNanos, long vanillaNanos, int ticks, List<RawPart> parts, int pathCalls, int pathFails,
                        String failParent, BlockPos failTarget, BlockPos failEnd, float failDistance, double pathLength,
                        double maxDistance, List<String> mixinMods) {
    }

    /** Ende der Diagnose (Server-Thread): Zustand lesen, Auswertung im Worker anstoßen. */
    static void finish(CommandSourceStack src, MobDiag.MobRequest req, IdentityHashMap<Entity, MobStats> stats, int ticks,
                       SamplerSession session) {
        MinecraftServer server = src.getServer();
        List<Snap> snaps = new ArrayList<>();
        Map<Class<?>, List<String>> mixinCache = new HashMap<>();
        IdentityHashMap<Object, String[]> names = new IdentityHashMap<>();
        boolean anyVillager = false;
        for (MobStats st : stats.values()) {
            try {
                Snap s = snapshot(st, names, mixinCache);
                snaps.add(s);
                anyVillager |= s.villager();
            } catch (RuntimeException e) {
                TickSleuth.LOGGER.debug("[TickSleuth] Mob state not readable: {}", e.toString());
            }
        }
        MobReport.Poi poi = null;
        ServerLevel level = src.getLevel();
        for (ServerLevel l : server.getAllLevels()) {
            if (l.dimension().location().toString().equals(req.dimension())) {
                level = l;
            }
        }
        if (anyVillager) {
            poi = poi(level, req.center());
        }
        MobReport.Poi poiFinal = poi;
        TickSleuthWorker.submit("Evaluate mob diagnosis", () -> {
            // Phase 10, Teil B: Befunde sind fertige Sätze – einmal pro Sprache erzeugen
            Bi<MobReport> report = Bi.of(() -> build(req, snaps, ticks, session, poiFinal));
            last = report;
            server.execute(() -> {
                try (L.Scope ignored = L.use(src)) {
                    MobChat.send(src, report.get());
                }
            });
            save(report.get(ReportLang.resolve()));
        });
    }

    private static Snap snapshot(MobStats st, IdentityHashMap<Object, String[]> names, Map<Class<?>, List<String>> mixinCache) {
        Mob m = st.entity;
        List<RawPart> parts = new ArrayList<>();
        for (Map.Entry<Object, long[]> e : st.parts.entrySet()) {
            if (e.getKey() == MobDiag.PATHFINDING) {
                continue; // getrennt nach Auslöser (pathByParent)
            }
            String[] n = names.computeIfAbsent(e.getKey(), MobAnalyzer::resolve);
            parts.add(new RawPart(n[0], n[1], e.getValue()[0], e.getValue()[1], e.getValue()[2]));
        }
        for (Map.Entry<Object, long[]> e : st.pathByParent.entrySet()) {
            String parent = e.getKey() == MobDiag.PATHFINDING ? PATH_DIRECT : names.computeIfAbsent(e.getKey(), MobAnalyzer::resolve)[0];
            parts.add(new RawPart(PATH_PREFIX + parent, "Minecraft (Vanilla)", e.getValue()[0], e.getValue()[1],
                    e.getValue()[1] - e.getValue()[2]));
        }
        String failParent = st.lastFailParent == null ? null : names.computeIfAbsent(st.lastFailParent, MobAnalyzer::resolve)[0];

        boolean villager = m instanceof Villager;
        String profession = null;
        boolean jobless = false;
        if (m instanceof Villager v) {
            VillagerProfession p = v.getVillagerData().getProfession();
            profession = p.toString();
            jobless = p == VillagerProfession.NONE;
        }
        Brain<?> brain = m.getBrain();
        String dim = m.level().dimension().location().toString();
        BlockPos job = pos(brain, MemoryModuleType.JOB_SITE, dim);
        BlockPos home = pos(brain, MemoryModuleType.HOME, dim);
        BlockPos meeting = pos(brain, MemoryModuleType.MEETING_POINT, dim);
        BlockPos potential = pos(brain, MemoryModuleType.POTENTIAL_JOB_SITE, dim);
        BlockPos walk = mem(brain, MemoryModuleType.WALK_TARGET).map(WalkTarget::getTarget).map(t -> t.currentBlockPosition()).orElse(null);
        long cantReach = mem(brain, MemoryModuleType.CANT_REACH_WALK_TARGET_SINCE)
                .map(t -> (m.level().getGameTime() - t) / 20).orElse(-1L);
        boolean panic = mem(brain, MemoryModuleType.IS_PANICKING).orElse(false);
        String hostile = mem(brain, MemoryModuleType.NEAREST_HOSTILE).map(h -> h.getType().toShortString()).orElse(null);
        int nearby = 0;
        int nearbyVillagers = 0;
        for (Entity e : m.level().getEntities(m, m.getBoundingBox().inflate(16))) {
            nearby++;
            if (e instanceof Villager) {
                nearbyVillagers++;
            }
        }
        List<String> mixins = mixinCache.computeIfAbsent(m.getClass(), c -> {
            List<String> out = new ArrayList<>();
            for (ModKey k : MixinInspector.mixinMods(c)) {
                out.add(k.displayName());
            }
            return out;
        });
        String typeId = BuiltInRegistries.ENTITY_TYPE.getKey(m.getType()).toString();
        return new Snap(m.getId(), m.getStringUUID(), m.getName().getString(), typeId,
                ModResolver.byNamespace(typeId.substring(0, typeId.indexOf(':'))).displayName(), m.blockPosition(), villager,
                profession, jobless, m.isBaby(), job, home, meeting, potential, walk, cantReach, panic, hostile, m.isSleeping(),
                m.getVehicle() != null ? m.getVehicle().getType().toShortString() : null,
                m instanceof Villager v2 && v2.isTrading(), nearby, nearbyVillagers, st.totalNanos, st.vanillaNanos, st.ticks,
                parts, st.pathCalls, st.pathFails, failParent, st.lastFailTarget, st.lastFailEnd, st.lastFailDistance,
                st.pathLength, st.maxDistance, mixins);
    }

    private static <T> Optional<T> mem(Brain<?> brain, MemoryModuleType<T> type) {
        try {
            return brain.checkMemory(type, MemoryStatus.REGISTERED) ? brain.getMemory(type) : Optional.empty();
        } catch (RuntimeException e) {
            return Optional.empty();
        }
    }

    private static BlockPos pos(Brain<?> brain, MemoryModuleType<GlobalPos> type, String dim) {
        return mem(brain, type).filter(g -> g.dimension().location().toString().equals(dim)).map(GlobalPos::pos).orElse(null);
    }

    /** {Name, Mod} eines KI-Teils. */
    private static String[] resolve(Object key) {
        if (key instanceof String s) {
            return new String[]{s, "Minecraft (Vanilla)"};
        }
        String cls = key.getClass().getName();
        if (key instanceof OneShot<?> os) {
            try {
                String dbg = ((BehaviorControl<?>) os).debugString();
                Matcher m = LAMBDA.matcher(dbg);
                while (m.find()) {
                    String c = m.group(1);
                    if (!c.contains(".declarative.") && !c.endsWith(".OneShot")) {
                        Matcher mm = MEMORY.matcher(dbg);
                        String mem = mm.find() ? mm.group(1).replace("minecraft:", "") : null;
                        String simple = simple(c);
                        return new String[]{simple + (mem != null && simple.equals("AcquirePoi") ? " (" + mem + ")" : ""),
                                ModResolver.byClassName(c).displayName()};
                    }
                }
            } catch (RuntimeException ignored) {
                // debugString einer Mod-Implementierung – unten Klassenname
            }
        }
        String name = simple(cls);
        if (key instanceof GateBehavior<?>) {
            name = name.equals("GateBehavior") || name.equals("RunOne") ? BEHAVIOR_GROUPS : name + GROUP_SUFFIX;
        }
        return new String[]{name, ModResolver.byClassName(cls).displayName()};
    }

    private static String simple(String cls) {
        String s = cls.substring(cls.lastIndexOf('.') + 1);
        int lambda = s.indexOf("$$");
        if (lambda > 0) {
            s = s.substring(0, lambda);
        }
        return s.isEmpty() ? cls : s;
    }

    private static MobReport.Poi poi(ServerLevel level, BlockPos center) {
        try {
            PoiManager pm = level.getPoiManager();
            var home = (java.util.function.Predicate<net.minecraft.core.Holder<net.minecraft.world.entity.ai.village.poi.PoiType>>)
                    h -> h.is(PoiTypes.HOME);
            var meeting = (java.util.function.Predicate<net.minecraft.core.Holder<net.minecraft.world.entity.ai.village.poi.PoiType>>)
                    h -> h.is(PoiTypes.MEETING);
            int beds = (int) pm.getCountInRange(home, center, POI_RADIUS, PoiManager.Occupancy.ANY);
            int jobs = (int) pm.getCountInRange(VillagerProfession.ALL_ACQUIRABLE_JOBS, center, POI_RADIUS, PoiManager.Occupancy.ANY);
            int bells = (int) pm.getCountInRange(meeting, center, POI_RADIUS, PoiManager.Occupancy.ANY);
            List<String> freeBeds = pm.getInRange(home, center, POI_RADIUS, PoiManager.Occupancy.HAS_SPACE)
                    .map(r -> fmt(r.getPos())).limit(200).toList();
            List<String> freeJobs = pm.getInRange(VillagerProfession.ALL_ACQUIRABLE_JOBS, center, POI_RADIUS, PoiManager.Occupancy.HAS_SPACE)
                    .map(r -> fmt(r.getPos()) + " " + r.getPoiType().unwrapKey().map(k -> k.location().getPath()).orElse("?"))
                    .limit(200).toList();
            return new MobReport.Poi(beds, freeBeds.size(), jobs, freeJobs.size(), bells, freeBeds.stream().limit(8).toList(),
                    freeJobs.stream().limit(8).toList());
        } catch (RuntimeException e) {
            TickSleuth.LOGGER.debug("[TickSleuth] POI count failed: {}", e.toString());
            return null;
        }
    }

    // =================================================================== Auswertung (Worker)

    private static MobReport build(MobDiag.MobRequest req, List<Snap> snaps, int ticks, SamplerSession session, MobReport.Poi poi) {
        double tickDiv = Math.max(1, ticks);
        long sumTotal = 0;
        Map<String, double[]> partAgg = new LinkedHashMap<>(); // Kennung → {ns, calls, starts}
        Map<String, String[]> partInfo = new HashMap<>();
        Map<String, Integer> types = new LinkedHashMap<>();
        long handlerNanos = 0;
        long restNanos = 0;
        for (Snap s : snaps) {
            sumTotal += s.totalNanos();
            types.merge(s.type(), 1, Integer::sum);
            handlerNanos += Math.max(0, s.totalNanos() - s.vanillaNanos());
            long parts = 0;
            for (RawPart p : s.parts()) {
                parts += p.nanos();
                double[] a = partAgg.computeIfAbsent(p.name(), k -> new double[3]);
                a[0] += p.nanos();
                a[1] += p.calls();
                a[2] += p.starts();
                partInfo.putIfAbsent(p.name(), new String[]{label(p.name()), p.mod()});
            }
            restNanos += Math.max(0, s.vanillaNanos() - parts);
        }
        double total = Math.max(1, sumTotal);
        List<MobReport.Part> parts = new ArrayList<>();
        partAgg.forEach((name, a) -> parts.add(new MobReport.Part(name, partInfo.get(name)[0], partInfo.get(name)[1],
                a[0] / 1e6 / tickDiv, a[0] / total, (long) a[1], (long) a[2])));
        parts.add(new MobReport.Part(REST, label(REST), "Minecraft (Vanilla)", restNanos / 1e6 / tickDiv, restNanos / total, 0, 0));
        if (handlerNanos > 0) {
            parts.add(new MobReport.Part(HANDLERS, label(HANDLERS), L.tr("ticksleuth.mob.other_mods"),
                    handlerNanos / 1e6 / tickDiv, handlerNanos / total, 0, 0));
        }
        parts.sort(Comparator.comparingDouble(MobReport.Part::msPerTick).reversed());

        // Mods laut Sampler-Fokus
        List<MobReport.ModShare> mods = new ArrayList<>();
        double vanillaShare = Double.NaN;
        String samplerNote;
        SamplerSession.Focus f = session != null ? session.focus() : null;
        if (f == null || f.totalMs <= 0) {
            samplerNote = L.tr("ticksleuth.mob.sampler_none");
        } else {
            double modCaused = 0;
            Map<String, Double> causedByMod = new HashMap<>();
            for (Map.Entry<String, Double> e : f.culprits.entrySet()) {
                String b = e.getKey();
                // Sampler-Töpfe: "Mod: <Name>", "Vanilla: <Teilsystem>", "NeoForge: …", "unattributed"
                if (b.startsWith(Labels.MOD)) {
                    causedByMod.merge(b.substring(Labels.MOD.length()), e.getValue(), Double::sum);
                    modCaused += e.getValue();
                }
            }
            vanillaShare = Math.max(0, 1 - modCaused / f.totalMs);
            List<Map.Entry<ModKey, Double>> inv = new ArrayList<>(f.involved.entrySet());
            inv.sort(Map.Entry.<ModKey, Double>comparingByValue().reversed());
            for (Map.Entry<ModKey, Double> e : inv) {
                double involved = e.getValue() / f.totalMs;
                double caused = causedByMod.getOrDefault(e.getKey().displayName(), 0.0) / f.totalMs;
                if (involved < 0.03 && caused < 0.03) {
                    continue;
                }
                String methods = String.join(", ", f.modMethods.entrySet().stream()
                        .filter(x -> x.getKey().startsWith(e.getKey().displayName() + "|"))
                        .sorted(Map.Entry.<String, Double>comparingByValue().reversed()).limit(3)
                        .map(x -> x.getKey().substring(x.getKey().indexOf('|') + 1)).toList());
                String advice = caused >= MIN_SHARE ? ModConfigFinder.advice(e.getKey().displayName(),
                        ModConfigFinder.find(e.getKey().id(), ModConfigFinder.Purpose.AI), L.tr("ticksleuth.mob.config_what"),
                        L.tr("ticksleuth.advice.purpose_tick_try")) : null;
                mods.add(new MobReport.ModShare(e.getKey().displayName(), caused, involved, methods, advice));
                if (mods.size() >= 8) {
                    break;
                }
            }
            samplerNote = L.tr("ticksleuth.mob.sampler_note", f.totalMs);
        }

        // Befunde
        List<MobReport.Finding> findings = new ArrayList<>();
        List<MobReport.MobEntry> entries = new ArrayList<>();
        snaps.sort(Comparator.comparingLong(Snap::totalNanos).reversed());
        Map<String, List<KindFinding>> byKind = new LinkedHashMap<>();
        Map<String, List<String>> whoByKind = new LinkedHashMap<>();
        for (Snap s : snaps) {
            List<String> own = new ArrayList<>();
            List<KindFinding> mine = new ArrayList<>();
            mobFindings(s, poi, mine, own);
            for (KindFinding mf : mine) {
                byKind.computeIfAbsent(mf.kind(), k -> new ArrayList<>()).add(mf);
                whoByKind.computeIfAbsent(mf.kind(), k -> new ArrayList<>()).add(s.name());
            }
            entries.add(entry(s, own));
        }
        mergeFindings(byKind, whoByKind, snaps.stream().anyMatch(Snap::villager), findings);
        groupFindings(snaps, parts, mods, vanillaShare, poi, findings, total / 1e3 / tickDiv / Math.max(1, snaps.size()));
        findings.sort(Comparator.comparing((MobReport.Finding x) -> x.severity().equals(HIGH) ? 0 : x.severity().equals(MEDIUM) ? 1 : 2));

        return new MobReport(FILE_TIME.format(Instant.now()), req.description().get(), req.dimension(), req.center().getX(),
                req.center().getY(), req.center().getZ(), req.seconds(), snaps.size(), types, sumTotal / 1e6 / tickDiv,
                snaps.isEmpty() ? 0 : sumTotal / 1e3 / tickDiv / snaps.size(), parts, mods, vanillaShare, samplerNote, poi,
                findings, entries);
    }

    /** Verständlicher Name eines KI-Teils in der aktuellen Sprache. */
    static String label(String name) {
        String key = LABELS.get(name);
        if (key != null) {
            return L.tr(key);
        }
        if (name.startsWith(PATH_PREFIX)) {
            String parent = name.substring(PATH_PREFIX.length());
            return L.tr("ticksleuth.mob.path_for", parent.equals(PATH_DIRECT) ? L.tr("ticksleuth.mob.path_direct") : label(parent));
        }
        if (name.endsWith(GROUP_SUFFIX)) {
            return L.tr("ticksleuth.mob.group", name.substring(0, name.length() - GROUP_SUFFIX.length()));
        }
        return name;
    }

    private static double share(Snap s, String... names) {
        long sum = 0;
        for (RawPart p : s.parts()) {
            for (String n : names) {
                if (p.name().startsWith(n)) {
                    sum += p.nanos();
                    break;
                }
            }
        }
        return s.totalNanos() <= 0 ? 0 : sum / (double) s.totalNanos();
    }

    private static long starts(Snap s, String prefix) {
        long n = 0;
        for (RawPart p : s.parts()) {
            if (p.name().startsWith(prefix)) {
                n += p.starts();
            }
        }
        return n;
    }

    /**
     * Ein Einzelbefund mit sprachunabhängiger Art (zum Zusammenfassen gleicher Befunde mehrerer Mobs).
     *
     * @param way bei "kommt nicht ans Ziel": "Ende → Ziel" des gescheiterten Pfads, sonst null (wird beim Zusammenfassen gesammelt)
     */
    private record KindFinding(String kind, MobReport.Finding finding, String way) {
    }

    /** Befunde zu einem einzelnen Mob. */
    private static void mobFindings(Snap s, MobReport.Poi poi, List<KindFinding> out, List<String> own) {
        String who = s.villager() ? L.tr("ticksleuth.mob.villager_named", s.name()) : s.name();
        double perTickUs = s.ticks() > 0 ? s.totalNanos() / 1e3 / s.ticks() : 0;
        if (perTickUs < 30) {
            return; // billig – keine Einzelbefunde
        }
        String sev = perTickUs >= 300 ? HIGH : MEDIUM;
        double minutes = Math.max(1, s.ticks()) / 1200.0;

        // 1) Arbeitsplatz-Suche ohne Erfolg
        double jobSearch = share(s, "AcquirePoi (job_site)", "AcquirePoi (potential_job_site)", PATH_PREFIX + "AcquirePoi (job",
                PATH_PREFIX + "AcquirePoi (potential");
        if (s.villager() && s.jobless() && !s.baby() && s.job() == null && jobSearch >= MIN_SHARE) {
            long attempts = starts(s, "AcquirePoi (job") + starts(s, "AcquirePoi (potential");
            List<String> actions = new ArrayList<>();
            String text;
            if (poi != null && poi.freeJobSites() == 0) {
                text = L.tr("ticksleuth.mob.job.none_free", who, attempts, jobSearch * 100);
                actions.add(L.tr("ticksleuth.mob.job.place"));
                actions.add(L.tr("ticksleuth.mob.job.bring"));
            } else {
                text = L.tr("ticksleuth.mob.job.unreachable", who, attempts, jobSearch * 100, poi != null ? poi.freeJobSites() : 0);
                if (poi != null && !poi.freeJobPositions().isEmpty()) {
                    actions.add(L.tr("ticksleuth.mob.job.free_list", String.join(" · ", poi.freeJobPositions().stream().limit(4).toList())));
                }
            }
            out.add(new KindFinding("job", new MobReport.Finding(sev, L.tr("ticksleuth.mob.job.title", who), text, actions, s.id(),
                    s.pos().getX(), s.pos().getY(), s.pos().getZ()), null));
            own.add(L.tr("ticksleuth.mob.own.job"));
        }
        // 2) Bettsuche ohne Erfolg
        double bedSearch = share(s, "AcquirePoi (home)", PATH_PREFIX + "AcquirePoi (home)");
        if (s.villager() && s.home() == null && bedSearch >= MIN_SHARE) {
            long attempts = starts(s, "AcquirePoi (home)");
            List<String> actions = new ArrayList<>();
            String text;
            if (poi != null && poi.freeBeds() > 0) {
                text = L.tr("ticksleuth.mob.bed.unreachable", who, attempts, bedSearch * 100, poi.freeBeds());
                actions.add(L.tr("ticksleuth.mob.bed.free_list", String.join(" · ", poi.freeBedPositions().stream().limit(4).toList())));
            } else {
                text = L.tr("ticksleuth.mob.bed.none_free", who, attempts, bedSearch * 100);
                actions.add(L.tr("ticksleuth.mob.bed.place"));
            }
            out.add(new KindFinding("bed", new MobReport.Finding(sev, L.tr("ticksleuth.mob.bed.title", who), text, actions, s.id(),
                    s.pos().getX(), s.pos().getY(), s.pos().getZ()), null));
            own.add(L.tr("ticksleuth.mob.own.bed"));
        }
        // 3) Laufziel nicht erreichbar / Pfadsuche scheitert
        if (s.cantReachSeconds() >= 0 || (s.pathFails() >= 5 && s.pathFails() >= s.pathCalls() * 0.3)) {
            List<String> actions = new ArrayList<>();
            StringBuilder text = new StringBuilder();
            String way = null;
            if (s.cantReachSeconds() >= 0) {
                text.append(s.walkTarget() != null ? L.tr("ticksleuth.mob.path.cant_reach_at", who, fmt(s.walkTarget()), s.cantReachSeconds())
                        : L.tr("ticksleuth.mob.path.cant_reach", who, s.cantReachSeconds())).append(' ');
            }
            if (s.pathCalls() > 0) {
                text.append(L.tr("ticksleuth.mob.path.fails", s.pathFails(), s.pathCalls(), s.pathFails() / minutes));
                if (s.failParent() != null) {
                    text.append(L.tr("ticksleuth.mob.path.last_for", label(s.failParent())));
                }
                text.append('.');
            }
            if (s.failEnd() != null && s.failTarget() != null) {
                text.append(L.tr("ticksleuth.mob.path.ends", fmt(s.failEnd()), Math.max(0, s.failDistance()), fmt(s.failTarget())));
                way = fmt(s.failEnd()) + " → " + fmt(s.failTarget());
                actions.add(L.tr("ticksleuth.mob.path.check_way", fmt(s.failEnd()), fmt(s.failTarget())));
            } else if (s.failTarget() != null) {
                actions.add(L.tr("ticksleuth.mob.path.check_target", fmt(s.failTarget())));
            }
            if (s.maxDistance() < 2 && s.pathLength() < 4) {
                text.append(L.tr("ticksleuth.mob.path.locked"));
                actions.add(L.tr("ticksleuth.mob.path.locked_advice"));
            }
            out.add(new KindFinding("path", new MobReport.Finding(sev, L.tr("ticksleuth.mob.path.title", who), text.toString().trim(), actions,
                    s.id(), s.pos().getX(), s.pos().getY(), s.pos().getZ()), way));
            own.add(L.tr("ticksleuth.mob.own.path"));
        }
        // 4) Arbeitsplatz/Bett weit weg
        for (Object[] t : new Object[][]{{s.job(), "far_job"}, {s.home(), "far_bed"}}) {
            BlockPos p = (BlockPos) t[0];
            String kind = (String) t[1];
            if (p != null && p.distManhattan(s.pos()) > 48
                    && share(s, PATH_PREFIX, "MoveToTargetSink", "SetWalkTargetFromBlockMemory") >= MIN_SHARE) {
                out.add(new KindFinding(kind, new MobReport.Finding(MEDIUM, L.tr("ticksleuth.mob." + kind + ".title", who),
                        L.tr("ticksleuth.mob." + kind + ".text", fmt(p), p.distManhattan(s.pos())),
                        List.of(L.tr("ticksleuth.mob." + kind + ".advice")), s.id(), s.pos().getX(), s.pos().getY(), s.pos().getZ()), null));
                own.add(L.tr("ticksleuth.mob.own." + kind));
            }
        }
        // 5) Türen
        if (share(s, "InteractWithDoor") >= MIN_SHARE) {
            own.add(L.tr("ticksleuth.mob.own.doors"));
        }
        if (s.panicking()) {
            own.add(s.hostile() != null ? L.tr("ticksleuth.mob.own.panic_near", s.hostile()) : L.tr("ticksleuth.mob.own.panic"));
        }
        if (s.vehicle() != null) {
            own.add(L.tr("ticksleuth.mob.own.vehicle", s.vehicle()));
        }
    }

    /**
     * Gleiche Einzelbefunde mehrerer Mobs zu einem Befund zusammenfassen ("14 Villager finden kein Bett"):
     * Text des teuersten als Beispiel, Empfehlungen ohne Dopplung, Hervorheben = teuerster Mob.
     */
    private static void mergeFindings(Map<String, List<KindFinding>> byKind, Map<String, List<String>> who,
                                      boolean villagers, List<MobReport.Finding> out) {
        for (Map.Entry<String, List<KindFinding>> e : byKind.entrySet()) {
            List<KindFinding> fs = e.getValue();
            MobReport.Finding first = fs.get(0).finding(); // Mobs sind nach Kosten sortiert
            if (fs.size() == 1) {
                out.add(first);
                continue;
            }
            List<String> names = who.get(e.getKey());
            LinkedHashSet<String> actions = new LinkedHashSet<>();
            LinkedHashSet<String> ways = new LinkedHashSet<>();
            for (KindFinding kf : fs) {
                if (kf.way() != null) {
                    ways.add(kf.way());
                    // die Einzel-Empfehlung zum Weg geht in der gesammelten Liste auf
                    kf.finding().actions().stream().skip(1).forEach(actions::add);
                } else {
                    actions.addAll(kf.finding().actions());
                }
            }
            if (!ways.isEmpty()) {
                List<String> merged = new ArrayList<>();
                merged.add(L.tr("ticksleuth.mob.path.check_ways", String.join(" · ", ways.stream().limit(6).toList()) + (ways.size() > 6 ? " …" : "")));
                merged.addAll(actions);
                actions = new LinkedHashSet<>(merged);
            }
            String sev = fs.stream().anyMatch(f -> f.finding().severity().equals(HIGH)) ? HIGH : first.severity();
            String text = L.tr("ticksleuth.mob.merged.text", String.join(", ", names.stream().limit(8).toList()) + (names.size() > 8 ? " …" : ""),
                    names.size(), first.text());
            String subject = L.tr(villagers ? "ticksleuth.mob.merged.villagers" : "ticksleuth.mob.merged.mobs", names.size());
            out.add(new MobReport.Finding(sev, L.tr("ticksleuth.mob." + e.getKey() + ".title_many", subject), text,
                    actions.stream().limit(5).toList(), first.entityId(), first.x(), first.y(), first.z()));
        }
    }

    /** Befunde für die ganze Gruppe. */
    private static void groupFindings(List<Snap> snaps, List<MobReport.Part> parts, List<MobReport.ModShare> mods, double vanillaShare,
                                      MobReport.Poi poi, List<MobReport.Finding> out, double avgUs) {
        if (snaps.isEmpty()) {
            return;
        }
        Snap first = snaps.get(0);
        // Mods, die im Mob-Code die Zeit verursachen
        for (MobReport.ModShare m : mods) {
            if (m.causedShare() < MIN_SHARE) {
                continue;
            }
            List<String> actions = new ArrayList<>();
            if (m.configAdvice() != null) {
                actions.add(m.configAdvice());
            }
            actions.add(L.tr("ticksleuth.mob.mod.send", m.mod()));
            out.add(new MobReport.Finding(m.causedShare() >= 0.4 ? HIGH : MEDIUM, L.tr("ticksleuth.mob.mod.title", m.mod(), L.pct(m.causedShare())),
                    L.tr("ticksleuth.mob.mod.text", m.causedShare() * 100, m.mod(),
                            m.topMethods().isEmpty() ? "" : L.tr("ticksleuth.chat.mainly", m.topMethods()), vanillaShare * 100,
                            avgUs * vanillaShare, avgUs), actions, -1, first.pos().getX(), first.pos().getY(), first.pos().getZ()));
        }
        // Viele Villager auf engem Raum: Sensoren skalieren mit der Anzahl
        double sensors = parts.stream().filter(p -> p.name().endsWith("Sensor")).mapToDouble(MobReport.Part::share).sum();
        int maxCrowd = snaps.stream().mapToInt(Snap::nearbyEntities).max().orElse(0);
        if (sensors >= MIN_SHARE && maxCrowd >= 20) {
            out.add(new MobReport.Finding(MEDIUM, L.tr("ticksleuth.mob.crowd.title"), L.tr("ticksleuth.mob.crowd.text", sensors * 100, maxCrowd),
                    List.of(L.tr("ticksleuth.mob.crowd.spread"), L.tr("ticksleuth.mob.crowd.clean")), -1, first.pos().getX(),
                    first.pos().getY(), first.pos().getZ()));
        }
        // Türen
        double doors = parts.stream().filter(p -> p.name().equals("InteractWithDoor")).mapToDouble(MobReport.Part::share).sum();
        if (doors >= MIN_SHARE) {
            out.add(new MobReport.Finding(MEDIUM, L.tr("ticksleuth.mob.doors.title"), L.tr("ticksleuth.mob.doors.text", label("InteractWithDoor"),
                    doors * 100), List.of(L.tr("ticksleuth.mob.doors.advice")), -1, first.pos().getX(), first.pos().getY(), first.pos().getZ()));
        }
        // Event-Handler
        double handlers = parts.stream().filter(p -> p.name().equals(HANDLERS)).mapToDouble(MobReport.Part::share).sum();
        if (handlers >= MIN_SHARE) {
            out.add(new MobReport.Finding(MEDIUM, L.tr("ticksleuth.mob.handlers.title"), L.tr("ticksleuth.mob.handlers.text", handlers * 100),
                    List.of(L.tr("ticksleuth.mob.handlers.advice")), -1, first.pos().getX(), first.pos().getY(), first.pos().getZ()));
        }
        // Zu viele freie Betten/Arbeitsblöcke ohne Suche → kein Problem; mit Suche siehe Einzelbefunde.
        if (out.isEmpty() && avgUs >= 100) {
            MobReport.Part top = parts.isEmpty() ? null : parts.get(0);
            out.add(new MobReport.Finding(LOW, L.tr("ticksleuth.mob.none.title"), L.tr("ticksleuth.mob.none.text",
                    top != null ? top.label() : "-", top != null ? top.share() * 100 : 0), List.of(L.tr("ticksleuth.advice.fewer_or_spread")),
                    -1, first.pos().getX(), first.pos().getY(), first.pos().getZ()));
        }
    }

    private static MobReport.MobEntry entry(Snap s, List<String> own) {
        Map<String, String> state = new LinkedHashMap<>();
        if (s.villager()) {
            state.put(L.tr("ticksleuth.mob.state.profession"), s.profession() + (s.baby() ? L.tr("ticksleuth.mob.state.child") : ""));
            state.put(L.tr("ticksleuth.mob.state.job"), s.job() != null ? fmt(s.job()) : s.potentialJob() != null
                    ? L.tr("ticksleuth.mob.state.potential", fmt(s.potentialJob())) : L.tr("ticksleuth.mob.state.none"));
            state.put(L.tr("ticksleuth.mob.state.bed"), s.home() != null ? fmt(s.home()) : L.tr("ticksleuth.mob.state.none"));
            state.put(L.tr("ticksleuth.mob.state.meeting"), s.meeting() != null ? fmt(s.meeting()) : L.tr("ticksleuth.mob.state.none"));
        }
        if (s.walkTarget() != null) {
            state.put(L.tr("ticksleuth.mob.state.walk_target"), fmt(s.walkTarget()));
        }
        if (s.cantReachSeconds() >= 0) {
            state.put(L.tr("ticksleuth.mob.state.unreachable_since"), s.cantReachSeconds() + " s");
        }
        state.put(L.tr("ticksleuth.mob.state.movement"), L.tr("ticksleuth.mob.state.movement_value", s.pathLength(), s.maxDistance()));
        state.put(L.tr("ticksleuth.mob.state.nearby"), s.nearbyEntities()
                + (s.villager() ? L.tr("ticksleuth.mob.state.nearby_villagers", s.nearbyVillagers()) : ""));
        if (s.sleeping()) {
            state.put(L.tr("ticksleuth.mob.state.sleeping"), L.tr("ticksleuth.mob.state.yes"));
        }
        if (s.panicking()) {
            state.put(L.tr("ticksleuth.mob.state.panic"), L.tr("ticksleuth.mob.state.yes") + (s.hostile() != null ? " – " + s.hostile() : ""));
        }
        if (s.vehicle() != null) {
            state.put(L.tr("ticksleuth.mob.state.vehicle"), s.vehicle());
        }
        if (s.trading()) {
            state.put(L.tr("ticksleuth.mob.state.trading"), L.tr("ticksleuth.mob.state.yes"));
        }
        if (!s.mixinMods().isEmpty()) {
            state.put(L.tr("ticksleuth.mob.state.mixins"), String.join(", ", s.mixinMods()));
        }
        double tot = Math.max(1, s.totalNanos());
        List<MobReport.Part> top = s.parts().stream().sorted(Comparator.comparingLong(RawPart::nanos).reversed()).limit(5)
                .map(p -> new MobReport.Part(p.name(), label(p.name()), p.mod(), p.nanos() / 1e6 / Math.max(1, s.ticks()),
                        p.nanos() / tot, p.calls(), p.starts())).toList();
        String fail = s.failTarget() == null ? null : s.failEnd() != null ? L.tr("ticksleuth.mob.state.fail_end", fmt(s.failTarget()), fmt(s.failEnd()))
                : L.tr("ticksleuth.mob.state.fail", fmt(s.failTarget()));
        return new MobReport.MobEntry(s.id(), s.uuid(), s.name(), s.type(), s.pos().getX(), s.pos().getY(), s.pos().getZ(),
                s.ticks() > 0 ? s.totalNanos() / 1e3 / s.ticks() : 0,
                s.ticks() > 0 ? Math.max(0, s.totalNanos() - s.vanillaNanos()) / 1e3 / s.ticks() : 0, top, s.pathCalls(),
                s.pathFails(), fail, state, own);
    }

    static String fmt(BlockPos p) {
        return p.getX() + " " + p.getY() + " " + p.getZ();
    }

    private static void save(MobReport r) {
        try {
            Path dir = FMLPaths.CONFIGDIR.get().resolve("ticksleuth").resolve("mobs");
            Files.createDirectories(dir);
            Gson gson = new GsonBuilder().setPrettyPrinting().serializeSpecialFloatingPointValues().create();
            Files.writeString(dir.resolve("mob_" + r.time() + ".json"), gson.toJson(r), StandardCharsets.UTF_8);
            // höchstens 30 Diagnosen aufheben
            try (var s = Files.list(dir)) {
                List<Path> files = s.filter(p -> p.getFileName().toString().startsWith("mob_")).sorted().toList();
                for (int i = 0; i < files.size() - 30; i++) {
                    Files.deleteIfExists(files.get(i));
                }
            }
        } catch (Exception e) {
            TickSleuth.LOGGER.warn("[TickSleuth] Mob diagnosis not saved: {}", e.toString());
        }
    }

    /** Für den Befehl: Name der Mob-Gruppe. */
    static String describeTypes(Map<String, Integer> types) {
        Set<String> parts = new LinkedHashSet<>();
        types.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed()).limit(3)
                .forEach(e -> parts.add(e.getValue() + "× " + e.getKey().replace("minecraft:", "")));
        return String.join(", ", parts) + (types.size() > 3 ? " …" : "");
    }
}
