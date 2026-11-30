package de.ticksleuth.analysis;

import de.ticksleuth.i18n.Txt;

import java.util.List;

/**
 * Phase 9: Aufschlüsselung der Bildzeit einer Client-Analyse – was pro Bild am meisten kostet.
 *
 * @param frameMs          Ø Bildzeit
 * @param frames           Bilder im Fenster
 * @param parts            Teile der Bildzeit (Block-Entity-Renderer, Entity-Renderer, Partikel, Shader, Warten auf die
 *                         Grafikkarte, Rest), teuerste zuerst
 * @param types            teuerste Block-Entity-/Entity-Typen und Partikel-Klassen (ms pro Bild)
 * @param particles        Partikel pro Mod (Anzahl auf dem Bildschirm, geschätzte Zeit)
 * @param particlesOnScreen Ø Partikel gleichzeitig
 * @param chunkBuildCores  Chunk-Bau auf eigenen Threads (Sodium bzw. Vanilla-Worker): ausgelastete Kerne
 * @param chunkBuildThreads Name der Thread-Gruppe(n) des Chunk-Baus oder null
 * @param chunkBuildMods   Mods im Chunk-Bau (Kerne)
 * @param shaderPack       aktives Iris-/Oculus-Shaderpack oder null
 * @param shaderToggleKey  Taste "Shader umschalten" oder null
 * @param shaderMs         CPU-Zeit von Iris/Oculus auf dem Render-Thread (ms pro Bild)
 * @param gpuWaitMs        Render-Thread wartet auf die Grafikkarte/den Treiber bzw. VSync (ms pro Bild)
 */
public record RenderAnalysis(double frameMs, long frames, List<Part> parts, List<TypeCost> types, List<ParticleMod> particles,
                             double particlesOnScreen, double chunkBuildCores, Txt chunkBuildThreads, List<ModLoad> chunkBuildMods,
                             String shaderPack, String shaderToggleKey, double shaderMs, double gpuWaitMs) {

    /** Ein Teil der Bildzeit. */
    public record Part(String key, Txt name, double msPerFrame, double share, Txt detail) {
    }

    /** Partikel einer Mod. */
    public record ParticleMod(String modId, String modName, double count, double share, double msPerFrame) {
    }

    /** Auslastung durch eine Mod auf den Chunk-Bau-Threads. */
    public record ModLoad(String modId, String modName, double cores) {
    }

    /** @return den Teil mit diesem Schlüssel oder null */
    public Part part(String key) {
        for (Part p : parts) {
            if (p.key().equals(key)) {
                return p;
            }
        }
        return null;
    }
}
