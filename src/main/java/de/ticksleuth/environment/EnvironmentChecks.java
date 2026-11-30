package de.ticksleuth.environment;

import de.ticksleuth.environment.EnvironmentWarning.Severity;
import de.ticksleuth.i18n.Txt;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Automatische Prüfungen der erkannten Umgebung. Liefert Warnungen mit Empfehlungen (Texte erst bei der Anzeige übersetzt).
 * <p>
 * Die Schwellwerte sind bewusst konservativ gewählt: lieber eine Warnung zu wenig als falscher Alarm.
 */
public final class EnvironmentChecks {

    private static final long GB = 1024L * 1024L * 1024L;

    private EnvironmentChecks() {
    }

    /**
     * Führt alle Prüfungen aus.
     *
     * @param env     statische Umgebung (nie null)
     * @param runtime aktuelle CPU-/RAM-Werte (nie null)
     * @param world   Serverdaten oder null (z. B. beim Start)
     * @param client  Clientdaten oder null (Dedicated Server)
     * @return Warnungen, kritische zuerst
     */
    public static List<EnvironmentWarning> run(StaticEnvironment env, RuntimeSnapshot runtime,
                                               WorldSnapshot world, ClientSnapshot client) {
        List<EnvironmentWarning> out = new ArrayList<>();
        checkMemory(env, runtime, out);
        checkJvmArguments(env, out);
        checkCpu(env, runtime, out);
        checkPerformanceMods(env, client != null || "Client".equals(env.physicalSide()), out);
        if (world != null) {
            checkWorld(env, world, out);
        }
        if (client != null) {
            checkClient(env, client, out);
        }
        out.sort(Comparator.comparing(EnvironmentWarning::severity));
        return out;
    }

    /** Empfohlener Heap in GB abhängig von der Modanzahl (Erfahrungswerte für 1.21.1). */
    public static int recommendedHeapGb(int modCount) {
        if (modCount <= 60) {
            return 4;
        }
        if (modCount <= 150) {
            return 6;
        }
        if (modCount <= 250) {
            return 8;
        }
        return 10;
    }

    // ------------------------------------------------------------------ RAM

    private static EnvironmentWarning w(Severity sev, String id, EnvironmentWarning.Topic topic, Txt message, Txt advice) {
        return new EnvironmentWarning(sev, id, topic, message, advice);
    }

    private static void checkMemory(StaticEnvironment env, RuntimeSnapshot rt, List<EnvironmentWarning> out) {
        int mods = env.mods().size();
        int recGb = recommendedHeapGb(mods);
        long heapMax = rt.heapMaxBytes();
        long totalRam = rt.totalRamBytes();
        EnvironmentWarning.Topic mem = EnvironmentWarning.Topic.MEMORY;

        if (heapMax < 2 * GB) {
            out.add(w(Severity.CRITICAL, "memory.heap_tiny", mem, Txt.of("ticksleuth.env.heap_tiny", gbTxt(heapMax)),
                    Txt.of("ticksleuth.env.heap_tiny.advice", recGb, VanillaSettings.heap(env))));
        } else if (heapMax < recGb * GB * 0.9) {
            out.add(w(Severity.WARNING, "memory.heap_low", mem, Txt.of("ticksleuth.env.heap_low", gbTxt(heapMax), mods),
                    Txt.of("ticksleuth.env.heap_low.advice", recGb, VanillaSettings.heap(env))));
        }

        if (heapMax > 16 * GB && mods <= 250) {
            out.add(w(Severity.WARNING, "memory.heap_huge", mem, Txt.of("ticksleuth.env.heap_huge", gbTxt(heapMax)),
                    Txt.of("ticksleuth.env.heap_huge.advice", recGb, recGb + 4, mods)));
        }

        if (totalRam > 0) {
            if (heapMax > totalRam * 0.8) {
                out.add(w(Severity.CRITICAL, "memory.heap_near_ram", mem, Txt.of("ticksleuth.env.heap_near_ram", gbTxt(heapMax), gbTxt(totalRam)),
                        Txt.of("ticksleuth.env.heap_near_ram.advice", Math.max(2, (int) (totalRam * 0.6 / GB)), VanillaSettings.heap(env))));
            } else if (totalRam - heapMax < 2 * GB) {
                out.add(w(Severity.WARNING, "memory.system_low", mem, Txt.of("ticksleuth.env.system_low"),
                        Txt.of("ticksleuth.env.system_low.advice", VanillaSettings.heap(env))));
            }
            if (recGb * GB > totalRam * 0.75) {
                out.add(w(Severity.WARNING, "memory.pc_small", mem, Txt.of("ticksleuth.env.pc_small", gbTxt(totalRam), mods),
                        Txt.of("ticksleuth.env.pc_small.advice")));
            }
        }

        if (totalRam > 0 && rt.availableRamBytes() >= 0) {
            long avail = rt.availableRamBytes();
            if (avail < GB || avail < totalRam * 0.08) {
                out.add(w(Severity.CRITICAL, "memory.ram_full", mem, Txt.of("ticksleuth.env.ram_full", gbTxt(avail)),
                        Txt.of("ticksleuth.env.ram_full.advice")));
            }
        }

        if (heapMax > 0 && rt.heapUsedBytes() > heapMax * 0.9) {
            out.add(w(Severity.WARNING, "memory.heap_used", mem, Txt.of("ticksleuth.env.heap_used", pctTxt(rt.heapUsedBytes() / (double) heapMax)),
                    Txt.of("ticksleuth.env.heap_used.advice")));
        }
    }

    // ------------------------------------------------------- JVM-Argumente

    private static void checkJvmArguments(StaticEnvironment env, List<EnvironmentWarning> out) {
        List<String> args = env.jvmArguments();
        String gc = env.gcDisplayName();
        boolean client = "Client".equals(env.physicalSide());
        EnvironmentWarning.Topic mem = EnvironmentWarning.Topic.MEMORY;

        if ("Serial".equals(gc)) {
            out.add(w(Severity.WARNING, "jvm.serial_gc", mem, Txt.of("ticksleuth.env.serial_gc"), Txt.of("ticksleuth.env.serial_gc.advice")));
        } else if ("Parallel".equals(gc)) {
            out.add(w(client ? Severity.WARNING : Severity.INFO, "jvm.parallel_gc", mem, Txt.of("ticksleuth.env.parallel_gc"),
                    Txt.of("ticksleuth.env.parallel_gc.advice")));
        }

        if (hasArg(args, "-XX:+UseZGC") && !hasArg(args, "-XX:+ZGenerational") && Runtime.version().feature() < 23
                && !"ZGC (generational)".equals(gc)) {
            out.add(w(Severity.WARNING, "jvm.zgc_single", mem, Txt.of("ticksleuth.env.zgc_single"), Txt.of("ticksleuth.env.zgc_single.advice")));
        }

        if ("G1".equals(gc) && args.stream().anyMatch(a -> a.startsWith("-Xmn") || a.startsWith("-XX:NewSize="))) {
            out.add(w(Severity.WARNING, "jvm.g1_young", mem, Txt.of("ticksleuth.env.g1_young"), Txt.of("ticksleuth.env.g1_young.advice")));
        }

        for (String obsolete : List.of("-XX:+UseConcMarkSweepGC", "-XX:+CMSIncrementalMode", "-XX:+UseParNewGC",
                "-XX:+AggressiveOpts", "-XX:+UseFastAccessorMethods")) {
            if (hasArg(args, obsolete)) {
                out.add(w(Severity.INFO, "jvm.obsolete" + obsolete, EnvironmentWarning.Topic.JVM, Txt.of("ticksleuth.env.obsolete", obsolete),
                        Txt.of("ticksleuth.env.obsolete.advice", VanillaSettings.jvmArguments(env))));
            }
        }

        int xmxCount = 0;
        for (String a : args) {
            if (a.startsWith("-Xmx")) {
                xmxCount++;
            }
        }
        if (xmxCount > 1) {
            out.add(w(Severity.INFO, "jvm.xmx_twice", mem, Txt.of("ticksleuth.env.xmx_twice", xmxCount),
                    Txt.of("ticksleuth.env.xmx_twice.advice", VanillaSettings.jvmArguments(env))));
        }
    }

    // ----------------------------------------------------------------- CPU

    private static void checkCpu(StaticEnvironment env, RuntimeSnapshot rt, List<EnvironmentWarning> out) {
        if (env.usableThreads() < 4) {
            out.add(w(Severity.WARNING, "cpu.threads", EnvironmentWarning.Topic.CPU, env.usableThreads() < env.logicalCores()
                            ? Txt.of("ticksleuth.env.threads_limited", env.usableThreads(), env.logicalCores())
                            : Txt.of("ticksleuth.env.threads", env.usableThreads()),
                    Txt.of("ticksleuth.env.threads.advice")));
        }
        if (rt.systemCpuLoad() > 0.9) {
            boolean mostlyOthers = rt.processCpuLoad() >= 0 && rt.processCpuLoad() < rt.systemCpuLoad() * 0.5;
            out.add(w(Severity.WARNING, "cpu.load", EnvironmentWarning.Topic.CPU,
                    Txt.of(mostlyOthers ? "ticksleuth.env.cpu_load_others" : "ticksleuth.env.cpu_load", pctTxt(rt.systemCpuLoad())),
                    Txt.of(mostlyOthers ? "ticksleuth.env.cpu_load_others.advice" : "ticksleuth.env.cpu_load.advice")));
        }
    }

    // ---------------------------------------------------- Performance-Mods

    private static void checkPerformanceMods(StaticEnvironment env, boolean isClient, List<EnvironmentWarning> out) {
        int modCount = env.mods().size();
        for (KnownMods.Group group : KnownMods.GROUPS) {
            if (group.side() == KnownMods.Side.CLIENT && !isClient) {
                continue;
            }
            List<String> installed = new ArrayList<>();
            for (String id : group.modIds()) {
                ModEntry mod = env.mod(id);
                if (mod != null) {
                    installed.add(mod.displayName());
                }
            }
            if (group.exclusive() && installed.size() > 1) {
                out.add(w(Severity.CRITICAL, "mods.duplicate." + group.key(), EnvironmentWarning.Topic.MODS,
                        Txt.of("ticksleuth.env.mods_duplicate", group.purpose(), String.join(", ", installed)),
                        Txt.of("ticksleuth.env.mods_duplicate.advice")));
            }
            if (installed.isEmpty() && group.recommendation() != null && modCount >= group.recommendFromMods()) {
                out.add(w(Severity.INFO, "mods.missing." + group.key(), EnvironmentWarning.Topic.MODS,
                        Txt.of("ticksleuth.env.mods_missing", group.purpose()), group.recommendation()));
            }
        }
    }

    /** @return die Anzeigenamen aller installierten bekannten Performance-Mods. */
    public static List<String> installedPerformanceMods(StaticEnvironment env) {
        List<String> names = new ArrayList<>();
        for (KnownMods.Group group : KnownMods.GROUPS) {
            for (String id : group.modIds()) {
                ModEntry mod = env.mod(id);
                if (mod != null) {
                    names.add(mod.displayName());
                }
            }
        }
        return names;
    }

    // --------------------------------------------------------------- Welt

    private static void checkWorld(StaticEnvironment env, WorldSnapshot world, List<EnvironmentWarning> out) {
        EnvironmentWarning.Topic topic = EnvironmentWarning.Topic.WORLD;
        // Bei einem integrierten Server entspricht die Sichtweite der Client-Renderdistanz – die prüft checkClient.
        if (world.dedicated()) {
            if (world.viewDistance() > 16) {
                out.add(w(world.viewDistance() > 24 ? Severity.CRITICAL : Severity.WARNING, EnvironmentWarning.ID_VIEW_DISTANCE, topic,
                        Txt.of("ticksleuth.env.view_distance", world.viewDistance()), Txt.of("ticksleuth.env.view_distance.advice")));
            }
        }
        // Erst über dem Vanilla-Standard des Clients (12; Dedicated Server 10) – frische Instanz 1.0.0: Standardwert 12 wurde
        // bei 7 ms MSPT zum "wichtigsten Hinweis".
        if (world.simulationDistance() > 12) {
            out.add(w(world.simulationDistance() > 16 ? Severity.CRITICAL : Severity.WARNING, EnvironmentWarning.ID_SIMULATION_DISTANCE, topic,
                    Txt.of("ticksleuth.env.simulation_distance", world.simulationDistance()),
                    Txt.of("ticksleuth.env.simulation_distance.advice", world.dedicated() ? Txt.of("ticksleuth.mc.sim_dedicated_short")
                            : VanillaSettings.simulationDistance(env))));
        }
        for (WorldSnapshot.DimensionStats d : world.dimensions()) {
            if (d.entities() > 5000) {
                out.add(w(Severity.WARNING, "world.entities." + d.dimensionId(), topic, Txt.of("ticksleuth.env.entities", d.entities(), d.dimensionId()),
                        Txt.of("ticksleuth.env.entities.advice")));
            }
            if (d.tickingBlockEntities() > 10000) {
                out.add(w(Severity.WARNING, "world.block_entities." + d.dimensionId(), topic,
                        Txt.of("ticksleuth.env.block_entities", d.tickingBlockEntities(), d.dimensionId()), Txt.of("ticksleuth.env.block_entities.advice")));
            }
            if (d.forcedChunks() > 100) {
                out.add(w(Severity.WARNING, "world.forced." + d.dimensionId(), topic, Txt.of("ticksleuth.env.forced", d.forcedChunks(), d.dimensionId()),
                        Txt.of("ticksleuth.env.forced.advice")));
            }
        }
    }

    // -------------------------------------------------------------- Client

    private static void checkClient(StaticEnvironment env, ClientSnapshot c, List<EnvironmentWarning> out) {
        EnvironmentWarning.Topic topic = EnvironmentWarning.Topic.RENDER;
        String gpu = c.gpuRenderer().toLowerCase(Locale.ROOT);
        if (gpu.contains("gdi generic") || gpu.contains("microsoft basic render") || gpu.contains("llvmpipe")
                || gpu.contains("softpipe")) {
            out.add(w(Severity.CRITICAL, "render.software", topic, Txt.of("ticksleuth.env.software_render", c.gpuRenderer()),
                    Txt.of("ticksleuth.env.software_render.advice")));
        } else if (gpu.contains("intel") && !gpu.contains("arc")) {
            out.add(w(Severity.INFO, "render.intel", topic, Txt.of("ticksleuth.env.intel", c.gpuRenderer()), Txt.of("ticksleuth.env.intel.advice")));
        }

        if (c.renderDistance() > 16) {
            out.add(w(c.renderDistance() > 24 ? Severity.CRITICAL : Severity.WARNING, EnvironmentWarning.ID_RENDER_DISTANCE, topic,
                    Txt.of("ticksleuth.env.render_distance", c.renderDistance()),
                    Txt.of("ticksleuth.env.render_distance.advice", VanillaSettings.renderDistance(env))));
        }
        if ("fabulous".equals(c.graphicsMode())) {
            out.add(w(Severity.WARNING, "render.fabulous", topic, Txt.of("ticksleuth.env.fabulous", Txt.of("ticksleuth.mc.graphics.fabulous")),
                    Txt.of("ticksleuth.env.fabulous.advice", Txt.of("ticksleuth.mc.graphics.fancy"), VanillaSettings.graphicsMode(env),
                            Txt.of("ticksleuth.mc.graphics.fabulous"))));
        }
        if (c.framerateLimit() >= ClientSnapshot.UNLIMITED_FRAMERATE && !c.vsync()) {
            out.add(w(Severity.INFO, "render.unlimited_fps", topic, Txt.of("ticksleuth.env.unlimited_fps"),
                    Txt.of("ticksleuth.env.unlimited_fps.advice", c.monitorRefreshRate() > 0 ? c.monitorRefreshRate() : 144,
                            VanillaSettings.framerateLimit(env))));
        }
        if (c.entityDistance() > 1.5) {
            out.add(w(Severity.INFO, "render.entity_distance", topic, Txt.of("ticksleuth.env.entity_distance", pctTxt(c.entityDistance())),
                    Txt.of("ticksleuth.env.entity_distance.advice", VanillaSettings.entityDistance(env))));
        }
    }

    // ------------------------------------------------------------- Helfer

    private static boolean hasArg(List<String> args, String arg) {
        for (String a : args) {
            if (a.equals(arg)) {
                return true;
            }
        }
        return false;
    }

    /** Formatiert Bytes als GB mit einer Nachkommastelle (Zahlenformat der aktuellen Sprache). */
    public static String gb(long bytes) {
        return gbTxt(bytes).get();
    }

    /** Wie {@link #gb}, aber erst bei der Anzeige formatiert. */
    public static Txt gbTxt(long bytes) {
        return Txt.of("ticksleuth.fmt.gb", bytes / (double) GB);
    }

    /** Formatiert einen Anteil 0..1 als ganze Prozentzahl. */
    public static String pct(double fraction) {
        return pctTxt(fraction).get();
    }

    private static Txt pctTxt(double fraction) {
        return Txt.of("ticksleuth.fmt.percent", Math.round(fraction * 100));
    }
}
