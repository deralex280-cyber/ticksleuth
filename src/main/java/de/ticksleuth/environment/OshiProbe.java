package de.ticksleuth.environment;

import oshi.SystemInfo;
import oshi.hardware.CentralProcessor;
import oshi.hardware.GlobalMemory;
import oshi.hardware.HardwareAbstractionLayer;

/**
 * Kapselt alle Zugriffe auf OSHI (wird von Minecraft selbst mitgeliefert, Version 6.4.x).
 * <p>
 * Diese Klasse wird nur innerhalb von try/catch(Throwable) verwendet: Fehlt OSHI oder schlägt
 * die native Abfrage (JNA) fehl, fällt TickSleuth auf die Werte der JVM zurück.
 */
final class OshiProbe {

    /** Einmal ermittelter Speicher-Zugriff; OSHI cached die Werte intern kurzzeitig. */
    private static volatile GlobalMemory memory;

    private OshiProbe() {
    }

    /** Ergebnis der einmaligen Hardware-Abfrage. */
    record Hardware(String os, String cpuModel, int physicalCores, int logicalCores, long totalRam) {
    }

    /** Fragt Betriebssystem, CPU und RAM ab. Kann einige hundert Millisekunden dauern. */
    static Hardware detect() {
        SystemInfo systemInfo = new SystemInfo();
        HardwareAbstractionLayer hal = systemInfo.getHardware();
        CentralProcessor cpu = hal.getProcessor();
        memory = hal.getMemory();
        return new Hardware(
                systemInfo.getOperatingSystem().toString(),
                cpu.getProcessorIdentifier().getName().trim(),
                cpu.getPhysicalProcessorCount(),
                cpu.getLogicalProcessorCount(),
                memory.getTotal());
    }

    /** @return verfügbarer RAM laut OSHI oder -1, wenn OSHI nicht initialisiert ist. */
    static long availableRam() {
        GlobalMemory m = memory;
        return m == null ? -1 : m.getAvailable();
    }
}
