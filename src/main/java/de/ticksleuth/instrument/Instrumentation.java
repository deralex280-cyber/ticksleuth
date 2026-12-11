package de.ticksleuth.instrument;

import de.ticksleuth.core.Profiling;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

/**
 * Einstiegspunkte der Instrumentierung (NeoForge-Events und Mixins).
 * <p>
 * <b>Overhead außerhalb eines Profiling-Fensters:</b> ein Lesen von {@link Profiling#active}
 * (volatile) und Rücksprung. <b>Im Fenster:</b> zwei {@code System.nanoTime()}, ein Vergleich des
 * Threads, ein IdentityHashMap-Lookup – keine Allokation, kein Boxing, keine Lambdas.
 * <p>
 * Gemessen wird nur auf dem Server-Thread ({@link #serverThread}); Client-Ticks und Ticks aus
 * anderen Threads (z. B. Async-Mods) werden ignoriert, damit die Daten konsistent bleiben.
 * Die Kategorien sind nicht verschachtelt: Pro Kategorie gibt es genau eine laufende Messung.
 * Fehlt einmal das Ende (Exception, abgebrochenes Event), überschreibt der nächste Start sie.
 */
public final class Instrumentation {

    /** Der aktuelle Server-Thread; wird bei jedem Server-Tick gesetzt. */
    private static volatile Thread serverThread;
    /** Daten des laufenden Fensters; nur vom Server-Thread geschrieben. */
    private static volatile ProfileData data;

    private static Entity entityRef;
    private static long entityStart;
    private static BlockEntity blockEntityRef;
    private static long blockEntityStart;
    private static Object randomTickRef;
    private static long randomTickStart;
    private static Object scheduledTickRef;
    private static long scheduledTickStart;
    private static Object fluidTickRef;
    private static long fluidTickStart;
    private static Level levelRef;
    private static long levelStart;
    private static long levelPreEnd;
    private static long levelPostStart;

    /**
     * Wird beim ersten Aufruf des jeweiligen Hooks gesetzt – Beleg, dass Event bzw. Mixin wirklich
     * greift (Mixins mit require = 0 könnten sonst unbemerkt fehlen). Nur Lesen + einmaliges Schreiben.
     */
    public static volatile boolean entityHookSeen;
    public static volatile boolean blockEntityHookSeen;
    public static volatile boolean randomTickHookSeen;
    public static volatile boolean scheduledTickHookSeen;
    public static volatile boolean fluidTickHookSeen;

    private Instrumentation() {
    }

    /** Geschätzte Kosten eines Messpunkts (Start + Ende) in ns; siehe {@link #calibrate()}. */
    private static volatile double nanosPerMeasurement = 60;

    /** @return die Thread-ID des Server-Threads oder -1 */
    public static long serverThreadId() {
        Thread t = serverThread;
        return t != null ? t.threadId() : -1;
    }

    /** @return geschätzte Kosten eines Messpunkts in ns */
    public static double nanosPerMeasurement() {
        return nanosPerMeasurement;
    }

    /**
     * Misst einmalig (im Hintergrund-Thread), was ein Messpunkt kostet: zwei nanoTime-Aufrufe,
     * Map-Lookup und Aktualisierung. Dazu kommt ein fester Zuschlag für Hook-Aufruf, Flag- und
     * Thread-Prüfung. Ergebnis dient der Overhead-Schätzung im Bericht.
     */
    public static void calibrate() {
        ProfileData d = new ProfileData(ProfileData.Kind.NORMAL_SAMPLE, 0);
        Object key = new Object();
        for (int i = 0; i < 200_000; i++) {
            long s = System.nanoTime();
            long e = System.nanoTime();
            d.add(Category.ENTITY, key, Object.class, e - s, e);
        }
        int n = 1_000_000;
        long start = System.nanoTime();
        for (int i = 0; i < n; i++) {
            long s = System.nanoTime();
            long e = System.nanoTime();
            d.add(Category.ENTITY, key, Object.class, e - s, e);
        }
        double perCall = (System.nanoTime() - start) / (double) n;
        nanosPerMeasurement = perCall + 15; // Zuschlag: Hook-Aufruf, volatile-Flag, Thread-Vergleich
    }

    // ------------------------------------------------------- Fenster-Verwaltung

    /** Startet ein neues Fenster (Server-Thread). Danach {@link Profiling#active} setzen. */
    public static void begin(ProfileData.Kind kind) {
        data = new ProfileData(kind, System.nanoTime());
        TickListeners.instrumentation(true);
        if (kind != ProfileData.Kind.CLIENT) {
            try {
                var server = net.neoforged.neoforge.server.ServerLifecycleHooks.getCurrentServer();
                if (server != null) {
                    data.dayTimeStart = server.overworld().getDayTime();
                }
            } catch (RuntimeException ignored) {
                // Spielzeit ist nur ein Zusatz
            }
        }
        WorldgenStats.begin();
        entityRef = null;
        blockEntityRef = null;
        randomTickRef = null;
        scheduledTickRef = null;
        fluidTickRef = null;
        levelRef = null;
    }

    /** Beendet das Fenster (Server-Thread, nachdem {@link Profiling#active} false ist). */
    public static ProfileData end() {
        ProfileData d = data;
        data = null;
        TickListeners.instrumentation(false);
        WorldgenStats.Window w = WorldgenStats.end();
        if (d != null) {
            d.endNanos = System.nanoTime();
            d.worldgen = w;
        }
        return d;
    }

    /**
     * true zwischen ServerTickEvent.Pre und Post. Gemessen wird nur innerhalb eines Ticks – Arbeit
     * zwischen den Ticks (z. B. Chunk-Aufgaben während eines Befehls) erfasst der Stack-Sampler.
     * Geschrieben nur vom Server-Thread (2× pro Tick); volatile, weil die Sampler-Sonde mitliest.
     */
    private static volatile boolean inServerTick;

    /** @return true, solange der Server-Thread gerade einen Tick ausführt (für die Sampler-Sonde) */
    public static boolean inServerTick() {
        return inServerTick;
    }

    /** Beginn des letzten Server-Ticks (System.nanoTime) – für die Sampler-Sonde. */
    private static volatile long tickStartNanos;
    /** Planmäßiger Abstand zweier Ticks in ns (50 ms bei 20 TPS; /tick rate wird berücksichtigt). */
    private static volatile long tickBudgetNanos = 50_000_000L;

    /**
     * Phase 10: true, solange der Server-Thread zwischen zwei Ticks noch innerhalb seines Zeitfensters ist (planmäßiges
     * Warten auf den nächsten Tick). Wartet er dort, kostet das keine TPS – die Sampler-Sonde holt dann keinen Stack (jeder
     * Stack-Abruf hält die JVM kurz an).
     */
    public static boolean idleWithinBudget(long nowNanos) {
        long start = tickStartNanos;
        return !inServerTick && start != 0 && nowNanos - start < tickBudgetNanos;
    }

    /** Einmal pro Sekunde vom Tick-Monitor: Ziel-TPS → Tick-Budget. */
    public static void setTickBudget(double targetTps) {
        tickBudgetNanos = (long) (1_000_000_000L / Math.max(1.0, targetTps));
    }

    /** Vom Server-Tick-Monitor zu Beginn jedes Ticks aufgerufen. */
    public static void onServerTickStart(long nowNanos) {
        serverThread = Thread.currentThread();
        tickStartNanos = nowNanos;
        inServerTick = true;
        ProfileData d = data;
        if (d != null) {
            d.spatialTick = d.serverTicks % ProfileData.SPATIAL_STRIDE == 0;
            if (d.spatialTick) {
                d.spatialTicks++;
            }
        }
    }

    /** Vom Server-Tick-Monitor am Ende jedes Ticks aufgerufen. */
    public static void onServerTick(long tickNanos) {
        serverThread = Thread.currentThread();
        inServerTick = false;
        ProfileData d = data;
        if (d != null && Profiling.active) {
            d.serverTicks++;
            d.serverTickNanos += tickNanos;
        }
    }

    private static boolean measuring() {
        return Profiling.active && Thread.currentThread() == serverThread && inServerTick && data != null;
    }

    // ------------------------------------------------------------- Entities

    /** EntityTickEvent.Pre, Priorität LOWEST: abgebrochene Ticks erreichen uns nicht. */
    public static void onEntityTickPre(EntityTickEvent.Pre event) {
        if (!entityHookSeen) {
            entityHookSeen = true;
        }
        if (!measuring()) {
            return;
        }
        entityRef = event.getEntity();
        entityStart = System.nanoTime();
    }

    /** EntityTickEvent.Post, Priorität HIGHEST: möglichst direkt nach entity.tick(). */
    public static void onEntityTickPost(EntityTickEvent.Post event) {
        Entity ref = entityRef;
        if (ref == null || Thread.currentThread() != serverThread) {
            return;
        }
        long end = System.nanoTime();
        long nanos = end - entityStart;
        entityRef = null;
        Entity entity = event.getEntity();
        ProfileData d = data;
        if (entity == ref && d != null) {
            d.add(Category.ENTITY, entity.getType(), entity.getClass(), nanos, end);
            var dim = entity.level().dimension();
            d.addChunk(dim, entity.chunkPosition().toLong(), entity.getBlockY(), Category.ENTITY, entity.getType(), nanos);
            d.addEntity(entity, dim, nanos, end);
        }
    }

    // --------------------------------------------------------- Dimensionen

    /*
     * Dimensionen: vier Messpunkte pro Dimension und Tick, damit die Zeit der Event-Handler anderer
     * Mods sichtbar wird (laufen auch in leeren Dimensionen):
     *   Pre HIGHEST → Pre LOWEST   = LevelTickEvent.Pre-Handler anderer Mods
     *   Pre LOWEST  → Post HIGHEST = Vanilla-Tick der Dimension (ServerLevel#tick)
     *   Post HIGHEST → Post LOWEST = LevelTickEvent.Post-Handler anderer Mods
     */

    /** LevelTickEvent.Pre, Priorität HIGHEST: Beginn. */
    public static void onLevelTickPre(LevelTickEvent.Pre event) {
        if (!measuring() || event.getLevel().isClientSide()) {
            return;
        }
        levelRef = event.getLevel();
        levelStart = System.nanoTime();
        levelPreEnd = 0;
        levelPostStart = 0;
    }

    /** LevelTickEvent.Pre, Priorität LOWEST: Ende der Pre-Handler. */
    public static void onLevelTickPreLast(LevelTickEvent.Pre event) {
        if (levelRef == event.getLevel() && Thread.currentThread() == serverThread) {
            levelPreEnd = System.nanoTime();
        }
    }

    /** LevelTickEvent.Post, Priorität HIGHEST: Beginn der Post-Handler. */
    public static void onLevelTickPostFirst(LevelTickEvent.Post event) {
        if (levelRef == event.getLevel() && Thread.currentThread() == serverThread) {
            levelPostStart = System.nanoTime();
        }
    }

    /** LevelTickEvent.Post, Priorität LOWEST: Ende. */
    public static void onLevelTickPost(LevelTickEvent.Post event) {
        Level ref = levelRef;
        if (ref == null || Thread.currentThread() != serverThread) {
            return;
        }
        long now = System.nanoTime();
        long nanos = now - levelStart;
        levelRef = null;
        ProfileData d = data;
        if (event.getLevel() == ref && d != null) {
            long pre = levelPreEnd > 0 ? levelPreEnd - levelStart : 0;
            long post = levelPostStart > 0 ? now - levelPostStart : 0;
            d.addLevel(ref.dimension(), nanos, pre, post);
        }
    }

    // ------------------------------------------------- Block Entities (Mixin)

    public static void blockEntityStart(BlockEntity blockEntity) {
        if (!blockEntityHookSeen) {
            blockEntityHookSeen = true;
        }
        if (!measuring()) {
            return;
        }
        blockEntityRef = blockEntity;
        blockEntityStart = System.nanoTime();
    }

    public static void blockEntityEnd(BlockEntity blockEntity) {
        BlockEntity ref = blockEntityRef;
        if (ref == null || Thread.currentThread() != serverThread) {
            return;
        }
        long end = System.nanoTime();
        long nanos = end - blockEntityStart;
        blockEntityRef = null;
        ProfileData d = data;
        if (ref == blockEntity && d != null) {
            d.add(Category.BLOCK_ENTITY, blockEntity.getType(), blockEntity.getClass(), nanos, end);
            Level level = blockEntity.getLevel();
            if (level != null) {
                BlockPos pos = blockEntity.getBlockPos();
                d.addChunk(level.dimension(), ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4), pos.getY(), Category.BLOCK_ENTITY,
                        blockEntity.getType(), nanos);
            }
        }
    }

    // ------------------------------------------------ Block-Ticks (Mixin)

    public static void randomTickStart(Block block) {
        if (!randomTickHookSeen) {
            randomTickHookSeen = true;
        }
        if (!measuring()) {
            return;
        }
        randomTickRef = block;
        randomTickStart = System.nanoTime();
    }

    public static void randomTickEnd(Block block, Level level, BlockPos pos) {
        Object ref = randomTickRef;
        if (ref == null || Thread.currentThread() != serverThread) {
            return;
        }
        long end = System.nanoTime();
        long nanos = end - randomTickStart;
        randomTickRef = null;
        ProfileData d = data;
        if (ref == block && d != null) {
            d.add(Category.BLOCK_RANDOM_TICK, block, block.getClass(), nanos, end);
            d.addChunk(level.dimension(), ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4), pos.getY(), Category.BLOCK_RANDOM_TICK, block, nanos);
        }
    }

    public static void scheduledTickStart(Block block) {
        if (!scheduledTickHookSeen) {
            scheduledTickHookSeen = true;
        }
        if (!measuring()) {
            return;
        }
        scheduledTickRef = block;
        scheduledTickStart = System.nanoTime();
    }

    public static void scheduledTickEnd(Block block, Level level, BlockPos pos) {
        Object ref = scheduledTickRef;
        if (ref == null || Thread.currentThread() != serverThread) {
            return;
        }
        long end = System.nanoTime();
        long nanos = end - scheduledTickStart;
        scheduledTickRef = null;
        ProfileData d = data;
        if (ref == block && d != null) {
            d.add(Category.BLOCK_SCHEDULED_TICK, block, block.getClass(), nanos, end);
            d.addChunk(level.dimension(), ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4), pos.getY(), Category.BLOCK_SCHEDULED_TICK, block, nanos);
        }
    }

    // ---------------------------------------------- Flüssigkeiten (Mixin)

    public static void fluidTickStart(Fluid fluid) {
        if (!fluidTickHookSeen) {
            fluidTickHookSeen = true;
        }
        if (!measuring()) {
            return;
        }
        fluidTickRef = fluid;
        fluidTickStart = System.nanoTime();
    }

    public static void fluidTickEnd(Fluid fluid, Level level, BlockPos pos) {
        Object ref = fluidTickRef;
        if (ref == null || Thread.currentThread() != serverThread) {
            return;
        }
        long end = System.nanoTime();
        long nanos = end - fluidTickStart;
        fluidTickRef = null;
        ProfileData d = data;
        if (ref == fluid && d != null) {
            d.add(Category.FLUID_TICK, fluid, fluid.getClass(), nanos, end);
            d.addChunk(level.dimension(), ChunkPos.asLong(pos.getX() >> 4, pos.getZ() >> 4), pos.getY(), Category.FLUID_TICK, fluid, nanos);
        }
    }
}
