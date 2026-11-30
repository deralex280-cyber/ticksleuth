package de.ticksleuth.environment;

import java.time.Instant;
import java.util.List;

/**
 * Unveränderliche Umgebungsdaten, die sich während der Laufzeit nicht ändern.
 * Werden einmal beim Start im Hintergrund-Thread ermittelt (siehe {@link EnvironmentService}).
 *
 * @param minecraftVersion Minecraft-Version
 * @param neoForgeVersion  NeoForge-Version
 * @param ticksleuthVersion   TickSleuth-Version
 * @param physicalSide     "Client" oder "Dedicated Server" (physische Seite)
 * @param javaVersion      Java-Laufzeitversion (z. B. 21.0.5+11-LTS)
 * @param javaVendor       Java-Hersteller (z. B. Azul Systems, Inc.)
 * @param jvmName          Name der JVM (z. B. OpenJDK 64-Bit Server VM)
 * @param jvmArguments     JVM-Argumente aus der RuntimeMXBean
 * @param garbageCollectors Namen der aktiven Garbage Collectors
 * @param gcDisplayName    lesbarer Name des GC-Verfahrens (G1, ZGC, …)
 * @param osName           Betriebssystem inkl. Version
 * @param cpuModel         CPU-Modell
 * @param physicalCores    physische Kerne (0 = unbekannt)
 * @param logicalCores     logische Prozessoren / Threads
 * @param totalRamBytes    Gesamt-RAM des PCs in Bytes (0 = unbekannt)
 * @param hardwareSource   Quelle der Hardware-Daten ("OSHI" oder "JVM")
 * @param mods             alle installierten Mods, sortiert nach Mod-ID
 * @param detectedAt       Zeitpunkt der Erkennung
 */
public record StaticEnvironment(
        String minecraftVersion,
        String neoForgeVersion,
        String ticksleuthVersion,
        String physicalSide,
        String javaVersion,
        String javaVendor,
        String jvmName,
        List<String> jvmArguments,
        List<String> garbageCollectors,
        String gcDisplayName,
        String osName,
        String cpuModel,
        int physicalCores,
        int logicalCores,
        long totalRamBytes,
        String hardwareSource,
        List<ModEntry> mods,
        Instant detectedAt) {

    /**
     * @return nur die für die Performance relevanten JVM-Argumente (-X…, -XX:…, Java-Agents).
     * Technische Start-Argumente des Launchers (Modulpfade, --add-opens, -D…) werden ausgeblendet.
     */
    public List<String> relevantJvmArguments() {
        List<String> relevant = new java.util.ArrayList<>();
        for (String arg : jvmArguments) {
            if (arg.startsWith("-X") || arg.startsWith("-javaagent") || arg.startsWith("-agent")) {
                relevant.add(arg);
            }
        }
        return relevant;
    }

    /** @return die Mod mit dieser ID oder {@code null}. */
    /**
     * Phase 10: CPU-Threads, die Minecraft wirklich nutzen kann – der kleinere Wert aus Hardware (OSHI) und JVM-Grenze
     * (-XX:ActiveProcessorCount, CPU-Limit eines Containers bzw. Server-Hosters). OSHI sieht nur die echte Hardware.
     */
    public int usableThreads() {
        int jvm = Runtime.getRuntime().availableProcessors();
        return logicalCores > 0 ? Math.min(logicalCores, jvm) : jvm;
    }

    /** CPU-Beschreibung in der aktuellen Sprache, z. B. "12 cores / 24 threads, usable for Minecraft: 4". */
    public String cpuThreadsText() {
        String base = physicalCores > 0 ? de.ticksleuth.i18n.L.tr("ticksleuth.env.cores_threads", physicalCores, logicalCores)
                : de.ticksleuth.i18n.L.tr("ticksleuth.env.threads_only", logicalCores);
        int usable = usableThreads();
        return usable < logicalCores ? base + de.ticksleuth.i18n.L.tr("ticksleuth.env.usable", usable) : base;
    }

    public ModEntry mod(String modId) {
        for (ModEntry mod : mods) {
            if (mod.modId().equals(modId)) {
                return mod;
            }
        }
        return null;
    }
}
