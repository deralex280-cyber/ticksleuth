package de.ticksleuth.sampler;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.attribution.ModKey;
import de.ticksleuth.attribution.ModResolver;
import de.ticksleuth.instrument.WorldgenStats;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 1.0.1: Worldgen-Sonde – wer verlängert eine Feature- oder Struktur-Platzierung?
 * <p>
 * Die Instrumentierung misst Platzierungen als Wanduhrzeit und ordnet sie der Mod des Features zu. Ruft dabei eine andere Mod
 * per Mixin Code auf, der lange arbeitet oder wartet, stand das bisher beim Feature. Fall eines Nutzers: "Through Mud: 181 ms
 * Spitzen" – tatsächlich lädt Sable an Chunk-Rändern sofort den Nachbar-Chunk, und die Platzierung wartet darauf. JFR sieht
 * wartende Worker-Threads nicht (es sampelt nur laufenden Java-Code), deshalb eine eigene, sparsame Sonde:
 * <ul>
 *   <li>Jeder Thread veröffentlicht seine laufende äußere Platzierung ({@link WorldgenStats.ThreadState}).</li>
 *   <li>Läuft eine schon {@link #STALL_NANOS} oder länger, holt die Sonde (Sampler-Thread, alle 10 ms) den Stack dieses einen
 *       Threads – höchstens {@link #MAX_STACKS_PER_TICK} pro Durchgang.</li>
 *   <li>Im Teil des Stacks unterhalb der Platzierung wird wie im Sampler die verantwortliche Mod bestimmt (bei Arbeit die
 *       innerste Mod, beim Warten die auslösende; Hüllen sind Durchreiche). Fremd ist sie nur, wenn sie nicht zur Platzierung
 *       gehört (weder Namensraum der Registry-ID noch Mod der Feature-/Strukturklasse) und auf dem Weg von der Platzierung zu
 *       ihr ein Mixin einer solchen fremden Mod liegt. Dann wird die Zeit seit der letzten Beobachtung (beim ersten Mal seit
 *       Beginn) als fremd gebucht.</li>
 * </ul>
 * Bibliotheken, die das Feature selbst aufruft (Feature-Typen, Strukturprozessoren, APIs), bleiben so Arbeit des Features –
 * fremd ist nur, was eine andere Mod per Mixin in die Platzierung hineinträgt.
 * Kurze Platzierungen (fast alle) kosten nur zwei Feld-Lesezugriffe pro Durchgang.
 */
public final class WorldgenProbe {

    /** Ab dieser Dauer wird eine laufende Platzierung untersucht. */
    static final long STALL_NANOS = 20_000_000L;
    private static final int MAX_STACKS_PER_TICK = 4;
    private static final int[] KINDS = {WorldgenStats.FEATURE, WorldgenStats.STRUCTURE_PLACE, WorldgenStats.STRUCTURE_START};

    /** Feature/Struktur → eigene Mods (Namensraum der Registry-ID, Mod der umsetzenden Klasse); Registry-Objekte sind langlebig. */
    private static final ConcurrentHashMap<Object, ModKey[]> OWN = new ConcurrentHashMap<>();
    private static final ModKey[] UNKNOWN = new ModKey[0];
    private static final AtomicInteger LOGGED = new AtomicInteger();

    private WorldgenProbe() {
    }

    /**
     * Ein Durchgang (Sampler-Thread).
     *
     * @return ns, die die Stack-Abrufe gekostet haben (Messaufwand)
     */
    static long tick(ThreadMXBean mx, int maxDepth) {
        if (!WorldgenStats.active()) {
            return 0;
        }
        long now = System.nanoTime();
        long spent = 0;
        int stacks = 0;
        for (WorldgenStats.ThreadState st : WorldgenStats.threads()) {
            if (!st.thread.isAlive()) {
                WorldgenStats.forget(st);
                continue;
            }
            // innerste laufende Platzierung dieses Threads (Arten sind normalerweise nicht verschachtelt)
            int kind = -1;
            long start = 0;
            Object key = null;
            for (int k : KINDS) {
                Object c = st.current(k);
                if (c != null) {
                    long s = st.currentStart(k);
                    if (kind < 0 || s > start) {
                        kind = k;
                        start = s;
                        key = c;
                    }
                }
            }
            if (kind < 0 || now - start < STALL_NANOS) {
                continue;
            }
            if (stacks >= MAX_STACKS_PER_TICK) {
                break;
            }
            stacks++;
            long t0 = System.nanoTime();
            ThreadInfo info = mx.getThreadInfo(st.thread.threadId(), maxDepth);
            spent += System.nanoTime() - t0;
            // noch dieselbe Platzierung? (sonst passt der Stack nicht zu ihr)
            if (info == null || st.current(kind) != key || st.currentStart(kind) != start) {
                continue;
            }
            long from = Math.max(start, st.probedUntil[kind]);
            st.probedUntil[kind] = now;
            long weight = now - from;
            ModKey[] own = own(key);
            ModKey responsible = own.length > 0 ? foreignMod(info, kind, own) : null;
            if (responsible == null) {
                continue;
            }
            WorldgenStats.addForeign(st, kind, key, start, responsible, weight);
            if (LOGGED.get() < 20 && LOGGED.incrementAndGet() <= 20) {
                TickSleuth.LOGGER.debug("[TickSleuth] Worldgen: placement of {} ({}) has run {} ms, now in code of {} ({})",
                        name(key), own[0].id(), (now - start) / 1_000_000, responsible.id(), info.getThreadState());
            }
        }
        return spent;
    }

    /**
     * @return fremde Mod, in deren Code die Platzierung gerade läuft oder wartet, oder null (Vanilla, eigene Mods, oder eine
     * andere Mod, die die Platzierung selbst aufruft – ohne fremdes Mixin auf dem Weg dorthin)
     */
    private static ModKey foreignMod(ThreadInfo info, int kind, ModKey[] own) {
        StackTraceElement[] st = info.getStackTrace();
        FrameInfo[] frames = new FrameInfo[st.length];
        for (int i = 0; i < st.length; i++) {
            frames[i] = FrameResolver.resolve(st[i].getClassName(), st[i].getMethodName(), null);
        }
        int marker = -1;
        for (int i = frames.length - 1; i >= 0; i--) { // äußerste Platzierung (Wurzel liegt hinten) – sie wird gemessen
            if (isMarker(frames[i], kind)) {
                marker = i;
                break;
            }
        }
        if (marker <= 0) {
            return null;
        }
        boolean waiting = info.getThreadState() != Thread.State.RUNNABLE || frames[0].waitPrimitive();
        int idx;
        if (waiting) {
            int w = Culprits.waiterIndex(frames, marker);
            idx = Culprits.culprit(frames, Math.max(w, 0), marker, -1, null);
        } else {
            idx = Culprits.culprit(frames, 0, marker, Culprits.selfIndex(frames, marker), null);
        }
        if (idx < 0) {
            return null;
        }
        ModKey responsible = frames[idx].mod();
        if (contains(own, responsible)) {
            return null;
        }
        // Weg von der Platzierung (marker) bis zum verantwortlichen Frame: kam die Mod über ein fremdes Mixin hinein?
        for (int j = idx; j < marker; j++) {
            ModKey m = frames[j].mixinMod();
            if (m != null && !contains(own, m)) {
                return responsible;
            }
        }
        return null;
    }

    private static boolean contains(ModKey[] mods, ModKey mod) {
        for (ModKey m : mods) {
            if (m.equals(mod)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isMarker(FrameInfo f, int kind) {
        String c = f.className();
        String m = f.display().substring(f.display().indexOf('#') + 1);
        return switch (kind) {
            case WorldgenStats.FEATURE -> m.equals("placeWithBiomeCheck")
                    && c.equals("net.minecraft.world.level.levelgen.placement.PlacedFeature");
            case WorldgenStats.STRUCTURE_PLACE -> m.equals("placeInChunk")
                    && c.equals("net.minecraft.world.level.levelgen.structure.StructureStart");
            default -> m.equals("generate") && c.equals("net.minecraft.world.level.levelgen.structure.Structure");
        };
    }

    /**
     * Eigene Mods eines Features bzw. einer Struktur: [0] Namensraum der Registry-ID (ohne ID: Mod der Klasse), dazu die Mod der
     * umsetzenden Klasse (Feature- bzw. Strukturtyp), wenn sie anders ist – z. B. ein Datapack-Feature mit dem Feature-Typ einer
     * Bibliothek.
     */
    private static ModKey[] own(Object key) {
        return OWN.computeIfAbsent(key, k -> {
            try {
                Class<?> impl = k instanceof PlacedFeature pf ? pf.feature().value().feature().getClass() : k.getClass();
                ModKey byClass = ModResolver.byClassName(impl.getName());
                ResourceLocation id = registryId(k);
                ModKey byId = id != null ? ModResolver.byNamespace(id.getNamespace()) : byClass;
                return byId.equals(byClass) ? new ModKey[]{byId} : new ModKey[]{byId, byClass};
            } catch (RuntimeException e) {
                return UNKNOWN;
            }
        });
    }

    private static ResourceLocation registryId(Object key) {
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) {
            return null;
        }
        if (key instanceof PlacedFeature pf) {
            return server.registryAccess().registryOrThrow(Registries.PLACED_FEATURE).getKey(pf);
        }
        if (key instanceof Structure s) {
            return server.registryAccess().registryOrThrow(Registries.STRUCTURE).getKey(s);
        }
        return null;
    }

    private static String name(Object key) {
        try {
            ResourceLocation id = registryId(key);
            return id != null ? id.toString() : key.getClass().getSimpleName();
        } catch (RuntimeException e) {
            return "?";
        }
    }
}
