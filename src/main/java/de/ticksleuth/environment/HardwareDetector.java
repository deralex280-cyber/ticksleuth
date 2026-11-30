package de.ticksleuth.environment;

import de.ticksleuth.TickSleuth;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.lang.management.OperatingSystemMXBean;

/**
 * Erkennt Betriebssystem, CPU und RAM.
 * <p>
 * Primär über OSHI (genaues CPU-Modell, physische Kerne, verfügbarer RAM). Falls OSHI nicht
 * nutzbar ist, über die {@code com.sun.management.OperatingSystemMXBean} der JVM.
 */
final class HardwareDetector {

    /** true, sobald OSHI einmal erfolgreich abgefragt wurde. */
    private static volatile boolean oshiAvailable;

    private HardwareDetector() {
    }

    /** Statische Hardware-Daten; läuft im Hintergrund-Thread. */
    static OshiProbe.Hardware detect() {
        try {
            OshiProbe.Hardware hw = OshiProbe.detect();
            oshiAvailable = true;
            return hw;
        } catch (Throwable t) {
            TickSleuth.LOGGER.warn("[TickSleuth] OSHI not available ({}), using JVM values for hardware detection.", t.toString());
        }
        String os = System.getProperty("os.name", "?") + " " + System.getProperty("os.version", "")
                + " (" + System.getProperty("os.arch", "?") + ")";
        String cpu = System.getenv().getOrDefault("PROCESSOR_IDENTIFIER", "unbekannt");
        int threads = Runtime.getRuntime().availableProcessors();
        long totalRam = 0;
        if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean sun) {
            totalRam = sun.getTotalMemorySize();
        }
        return new OshiProbe.Hardware(os, cpu, 0, threads, totalRam);
    }

    /** @return true, wenn die Hardware-Daten von OSHI stammen. */
    static boolean oshiAvailable() {
        return oshiAvailable;
    }

    /**
     * Aktuelle CPU-Last, RAM- und Heap-Werte. Billig genug für einen Befehlsaufruf
     * (keine Allokationen außer dem Ergebnis-Record).
     */
    static RuntimeSnapshot runtime(long knownTotalRam) {
        double processCpu = -1;
        double systemCpu = -1;
        long totalRam = knownTotalRam;
        long availableRam = -1;

        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof com.sun.management.OperatingSystemMXBean sun) {
            processCpu = sun.getProcessCpuLoad();
            systemCpu = sun.getCpuLoad();
            if (totalRam <= 0) {
                totalRam = sun.getTotalMemorySize();
            }
            availableRam = sun.getFreeMemorySize();
        }
        if (oshiAvailable) {
            try {
                long oshiAvailableRam = OshiProbe.availableRam();
                if (oshiAvailableRam >= 0) {
                    availableRam = oshiAvailableRam;
                }
            } catch (Throwable ignored) {
                // Fallback auf JVM-Wert bleibt bestehen.
            }
        }

        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long heapMax = heap.getMax() > 0 ? heap.getMax() : Runtime.getRuntime().maxMemory();
        return new RuntimeSnapshot(processCpu, systemCpu, totalRam, availableRam,
                heap.getUsed(), heap.getCommitted(), heapMax);
    }
}
