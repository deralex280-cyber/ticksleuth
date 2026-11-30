package de.ticksleuth.environment;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.RuntimeMXBean;
import java.util.ArrayList;
import java.util.List;

/**
 * Erkennt Java-Version, Hersteller, JVM-Argumente und den verwendeten Garbage Collector.
 */
final class JvmDetector {

    private JvmDetector() {
    }

    /** @return die JVM-Argumente (-Xmx, -XX:…) aus der RuntimeMXBean. */
    static List<String> jvmArguments() {
        RuntimeMXBean runtime = ManagementFactory.getRuntimeMXBean();
        return List.copyOf(runtime.getInputArguments());
    }

    /** @return die Namen aller aktiven GC-MXBeans, z. B. "G1 Young Generation". */
    static List<String> garbageCollectors() {
        List<String> names = new ArrayList<>();
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            names.add(gc.getName());
        }
        return List.copyOf(names);
    }

    /**
     * Leitet aus den GC-MXBean-Namen einen lesbaren Namen ab.
     * Beispiele: "G1 Young Generation" → G1, "ZGC Major Cycles" → ZGC (generational).
     */
    static String gcDisplayName(List<String> gcNames) {
        String all = String.join(" ", gcNames);
        if (all.contains("G1")) {
            return "G1";
        }
        if (all.contains("ZGC Major") || all.contains("ZGC Minor")) {
            return "ZGC (generational)";
        }
        if (all.contains("ZGC")) {
            return "ZGC";
        }
        if (all.contains("Shenandoah")) {
            return "Shenandoah";
        }
        if (all.contains("PS Scavenge") || all.contains("PS MarkSweep")) {
            return "Parallel";
        }
        if (all.contains("Copy") || all.contains("MarkSweepCompact")) {
            return "Serial";
        }
        if (all.contains("Epsilon") || gcNames.isEmpty()) {
            return "Epsilon/keiner";
        }
        return all;
    }

    /** @return Java-Version inkl. Build, z. B. "21.0.5+11-LTS". */
    static String javaVersion() {
        return System.getProperty("java.runtime.version", System.getProperty("java.version", "?"));
    }

    static String javaVendor() {
        return System.getProperty("java.vendor", "?");
    }

    static String jvmName() {
        return System.getProperty("java.vm.name", "?");
    }
}
