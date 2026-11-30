package de.ticksleuth.sampler;

import java.util.Locale;

/**
 * Ordnet Threads anhand ihres Namens (und notfalls ihres Stack-Inhalts) einer Gruppe zu.
 * Nicht zugeordnete Threads werden nicht ausgewertet.
 * <p>
 * Erkannt werden: Server-Thread, Render-Thread, Vanilla-Worker (Worker-Main-N: Weltgenerierung und
 * Chunk-Aufgaben), Vanilla-IO-Pool (IO-Worker-N), C2ME-Threads (Name enthält "c2me" oder der Stack
 * enthält C2ME-Klassen), Client-Threads mit "render" im Namen (Client-Analyse) sowie sonstige Threads
 * mit "chunk"/"worldgen"/"light" im Namen. Zähler im Namen werden zu "#" zusammengefasst, damit
 * z. B. alle C2ME-Worker eine Gruppe bilden.
 */
public final class ThreadGroups {

    /** Gruppen-Kennungen (sprachunabhängig, auch im JSON-Bericht; Anzeige über {@link de.ticksleuth.i18n.Labels#threadGroup}). */
    public static final String SERVER = "Server thread";
    public static final String RENDER = "Render thread";
    public static final String VANILLA_WORKERS = "Vanilla workers";
    public static final String VANILLA_IO = "Vanilla IO pool";

    private ThreadGroups() {
    }

    /**
     * @return Gruppenname oder null (Thread wird ignoriert)
     */
    public static String classify(String name, long threadId, long serverThreadId) {
        if (name == null) {
            return null;
        }
        if (threadId == serverThreadId || name.equals("Server thread")) {
            return SERVER;
        }
        if (name.equals("Render thread")) {
            return RENDER;
        }
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("c2me")) {
            return "C2ME: " + normalize(name);
        }
        if (name.startsWith("Worker-Main-")) {
            return VANILLA_WORKERS;
        }
        if (name.startsWith("IO-Worker-")) {
            // Util.ioPool(): Vanilla nutzt ihn für Festplatten-Zugriffe, Mods auch für eigene Aufgaben
            return VANILLA_IO;
        }
        // Client-Threads (z. B. Sodium "Chunk Render Task Executor"): gehören zur Client-Analyse
        if (lower.contains("render")) {
            return CLIENT_PREFIX + normalize(name);
        }
        if (lower.contains("chunk") || lower.contains("worldgen") || lower.contains("light")) {
            return normalize(name);
        }
        return null;
    }

    /** Präfix für Thread-Gruppen, die zur Client-Analyse gehören (neben dem Render-Thread). */
    public static final String CLIENT_PREFIX = "Client: ";

    /**
     * Inhaltsbasierte Erkennung für Threads mit unbekanntem Namen (z. B. Thread-Pools von C2ME):
     * enthält der Stack C2ME- oder Weltgenerierungs-Klassen, wird der Thread aufgenommen.
     */
    /** Zwischenspeicher Thread-ID → {Name, Gruppe}; die Gruppe hängt nur vom Namen ab (Regex in normalize() nicht pro Sample). */
    private static final java.util.concurrent.ConcurrentHashMap<Long, String[]> BY_THREAD = new java.util.concurrent.ConcurrentHashMap<>();
    private static final String NONE = "\u0000";

    /** Wie {@link #classify}, aber pro Thread zwischengespeichert (Phase 10: im großen Modpack tausende Samples pro Sekunde). */
    public static String classifyCached(String name, long threadId, long serverThreadId) {
        if (name == null) {
            return null;
        }
        if (threadId == serverThreadId) {
            return SERVER;
        }
        String[] c = BY_THREAD.get(threadId);
        if (c != null && c[0].equals(name)) {
            return c[1] == NONE ? null : c[1];
        }
        String group = classify(name, threadId, serverThreadId);
        if (BY_THREAD.size() > 10_000) {
            BY_THREAD.clear();
        }
        BY_THREAD.put(threadId, new String[]{name, group == null ? NONE : group});
        return group;
    }

    public static String classifyByStack(String name, FrameInfo[] frames, int count) {
        for (int i = 0; i < count; i++) {
            String cls = frames[i].className();
            if (cls.startsWith("com.ishland.c2me.") || cls.startsWith("com.ishland.flowsched.")) {
                return "C2ME: " + normalize(name);
            }
            if (cls.startsWith("net.minecraft.world.level.levelgen.") || cls.startsWith("net.minecraft.world.level.chunk.status.")) {
                return normalize(name) + de.ticksleuth.i18n.Labels.WORLDGEN_SUFFIX;
            }
        }
        return null;
    }

    /**
     * Fasst Zähler im Namen zusammen: "C2ME worker 12" → "C2ME worker #", "c2me-worker-3" →
     * "c2me-worker-#". Ziffern innerhalb eines Wortes (das "2" in "c2me") bleiben erhalten.
     */
    static String normalize(String name) {
        return name.replaceAll("(?<![A-Za-z])[0-9]+(?![A-Za-z])", "#").trim();
    }

    /** @return true, wenn die Gruppe für eine Client-Analyse relevant ist */
    public static boolean isClientGroup(String group) {
        return group.equals(RENDER) || group.startsWith(CLIENT_PREFIX);
    }
}
