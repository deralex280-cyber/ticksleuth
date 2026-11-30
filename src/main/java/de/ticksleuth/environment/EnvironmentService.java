package de.ticksleuth.environment;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.core.TickSleuthWorker;
import net.neoforged.fml.loading.FMLLoader;

import java.time.Instant;
import java.util.List;

/**
 * Zentrale Stelle für die automatische Umgebungserkennung.
 * <p>
 * Die statischen Daten (Versionen, Hardware, Mod-Liste) werden einmal beim Start im
 * Hintergrund-Thread ermittelt – die OSHI-Abfrage kann mehrere hundert Millisekunden dauern
 * und darf deshalb weder den Ladevorgang noch den Server-Thread blockieren.
 * Dynamische Werte (CPU-Last, RAM, Heap) werden bei jeder Anfrage frisch gelesen.
 */
public final class EnvironmentService {

    /** Ergebnis der Erkennung; null, solange sie noch läuft. */
    private static volatile StaticEnvironment staticEnvironment;

    private EnvironmentService() {
    }

    /** Startet die Erkennung im Hintergrund. Wird in FMLCommonSetupEvent aufgerufen. */
    public static void startDetection() {
        // Mod-Liste und Versionen hier (auf dem aufrufenden Thread) sichern – ModList ist ab jetzt vollständig.
        List<ModEntry> mods = ModDetector.detect();
        TickSleuthWorker.submit("Environment detection", () -> {
            long start = System.nanoTime();
            StaticEnvironment env = detect(mods);
            staticEnvironment = env;
            logSummary(env, (System.nanoTime() - start) / 1_000_000L);
        });
    }

    private static StaticEnvironment detect(List<ModEntry> mods) {
        OshiProbe.Hardware hw = HardwareDetector.detect();
        List<String> gcNames = JvmDetector.garbageCollectors();
        return new StaticEnvironment(
                FMLLoader.versionInfo().mcVersion(),
                FMLLoader.versionInfo().neoForgeVersion(),
                TickSleuth.version(),
                FMLLoader.getDist().isClient() ? "Client" : "Dedicated Server",
                JvmDetector.javaVersion(),
                JvmDetector.javaVendor(),
                JvmDetector.jvmName(),
                JvmDetector.jvmArguments(),
                gcNames,
                JvmDetector.gcDisplayName(gcNames),
                hw.os(),
                hw.cpuModel(),
                hw.physicalCores(),
                hw.logicalCores(),
                hw.totalRam(),
                HardwareDetector.oshiAvailable() ? "OSHI" : "JVM",
                mods,
                Instant.now());
    }

    /** @return die statischen Umgebungsdaten oder null, wenn die Erkennung noch läuft. */
    public static StaticEnvironment staticEnvironment() {
        return staticEnvironment;
    }

    /** @return aktuelle CPU-, RAM- und Heap-Werte. */
    public static RuntimeSnapshot runtime() {
        StaticEnvironment env = staticEnvironment;
        return HardwareDetector.runtime(env != null ? env.totalRamBytes() : 0);
    }

    /** Schreibt die erkannte Umgebung und erste Warnungen in logs/latest.log. */
    private static void logSummary(StaticEnvironment env, long durationMs) {
        RuntimeSnapshot rt = runtime();
        StringBuilder sb = new StringBuilder(2048);
        sb.append("[TickSleuth] Environment detected (").append(durationMs).append(" ms, hardware source: ")
                .append(env.hardwareSource()).append(")\n");
        sb.append("  Minecraft ").append(env.minecraftVersion()).append(", NeoForge ").append(env.neoForgeVersion())
                .append(", ").append(env.physicalSide()).append('\n');
        sb.append("  Java ").append(env.javaVersion()).append(" (").append(env.javaVendor()).append(", ")
                .append(env.jvmName()).append("), GC: ").append(env.gcDisplayName()).append('\n');
        List<String> relevantArgs = env.relevantJvmArguments();
        sb.append("  JVM arguments: ").append(relevantArgs.isEmpty() ? "(no -X/-XX)" : String.join(" ", relevantArgs))
                .append(" (+").append(env.jvmArguments().size() - relevantArgs.size())
                .append(" technical launcher arguments)\n");
        sb.append("  OS: ").append(env.osName()).append('\n');
        sb.append("  CPU: ").append(env.cpuModel()).append(" (").append(env.cpuThreadsText()).append(")\n");
        sb.append("  RAM: ").append(EnvironmentChecks.gb(env.totalRamBytes())).append(" total, ")
                .append(EnvironmentChecks.gb(Math.max(0, rt.availableRamBytes()))).append(" free; heap max ")
                .append(EnvironmentChecks.gb(rt.heapMaxBytes())).append('\n');
        // Die vollständige Mod-Liste nur im Debug-Log (NeoForge listet die Mods ohnehin; im großen Modpack > 700 Zeilen)
        sb.append("  Mods: ").append(env.mods().size()).append(" (list in the debug log)\n");
        if (TickSleuth.LOGGER.isDebugEnabled()) {
            StringBuilder list = new StringBuilder("[TickSleuth] Mods:");
            for (ModEntry mod : env.mods()) {
                list.append("\n    ").append(mod.modId()).append(' ').append(mod.version()).append(" (").append(mod.fileName()).append(')');
            }
            TickSleuth.LOGGER.debug(list.toString());
        }
        List<EnvironmentWarning> warnings = EnvironmentChecks.run(env, rt, null, null);
        sb.append("  Checks: ").append(warnings.isEmpty() ? "nothing notable" : warnings.size() + " note(s)");
        for (EnvironmentWarning w : warnings) {
            sb.append("\n    [").append(w.severity().label()).append("] ").append(w.message())
                    .append(" -> ").append(w.advice());
        }
        TickSleuth.LOGGER.info(sb.toString());
    }
}
