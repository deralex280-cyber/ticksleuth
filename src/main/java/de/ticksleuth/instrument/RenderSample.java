package de.ticksleuth.instrument;

import java.util.Map;

/**
 * Phase 9: Render-Messung eines Client-Analysefensters (vom Render-Thread am Ende kopiert, danach unveränderlich).
 * Nur einfache Typen bzw. gemeinsame Minecraft-Klassen (BlockEntityType/EntityType als Schlüssel), damit die
 * Auswertung im gemeinsamen Code laufen kann.
 *
 * @param blockEntities  BlockEntityType → {exklusive ns, Aufrufe, längster Aufruf ns}
 * @param entities       EntityType → {exklusive ns, Aufrufe, längster Aufruf ns}
 * @param particleNanos  Zeit in ParticleEngine#render (exklusiv)
 * @param particleCounts Partikel-Klasse → Summe der gezählten Partikel über alle Zählungen
 * @param particleCountSamples Anzahl der Zählungen (eine pro Sekunde)
 * @param frames         Bilder im Fenster
 * @param shaderPack     Name des aktiven Iris-/Oculus-Shaderpacks oder null (keins aktiv bzw. kein Iris)
 * @param shaderToggleKey aktuelle Taste "Shader umschalten" (Iris) oder null
 */
public record RenderSample(Map<Object, long[]> blockEntities, Map<Object, long[]> entities, long particleNanos,
                           Map<Class<?>, Long> particleCounts, int particleCountSamples, long frames, String shaderPack,
                           String shaderToggleKey) {
}
