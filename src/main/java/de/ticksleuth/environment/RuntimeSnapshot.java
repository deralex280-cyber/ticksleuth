package de.ticksleuth.environment;

/**
 * Momentaufnahme veränderlicher System-Werte (CPU-Last, RAM, Heap).
 * Alle Werte sind billig abzufragen und werden bei Bedarf neu erzeugt.
 *
 * @param processCpuLoad  CPU-Last des Minecraft-Prozesses 0..1 (negativ = unbekannt)
 * @param systemCpuLoad   CPU-Last des gesamten Systems 0..1 (negativ = unbekannt)
 * @param totalRamBytes   Gesamt-RAM des PCs (0 = unbekannt)
 * @param availableRamBytes verfügbarer RAM des PCs (negativ = unbekannt)
 * @param heapUsedBytes   aktuell belegter Heap
 * @param heapCommittedBytes vom Betriebssystem reservierter Heap
 * @param heapMaxBytes    maximaler Heap (-Xmx)
 */
public record RuntimeSnapshot(
        double processCpuLoad,
        double systemCpuLoad,
        long totalRamBytes,
        long availableRamBytes,
        long heapUsedBytes,
        long heapCommittedBytes,
        long heapMaxBytes) {
}
