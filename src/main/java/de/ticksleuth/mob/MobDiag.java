package de.ticksleuth.mob;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.sampler.SamplerSession;
import de.ticksleuth.sampler.StackSampler;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.pathfinder.Path;
import net.neoforged.neoforge.event.tick.EntityTickEvent;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;

/**
 * Phase 7c – genaue Mob-Diagnose für ausgewählte Mobs (/ticksleuth mob). Nur während einer Diagnose aktiv
 * (volatile Flag); misst ausschließlich, verändert nichts.
 * <p>
 * Pro Ziel-Mob wird die Tick-Zeit zerlegt (exklusive Zeiten, verschachtelt über einen Stapel):
 * Brain-Behaviors ({@code Behavior}, {@code OneShot}, {@code GateBehavior}), Sensoren ({@code Sensor#tick}),
 * Goals ({@code WrappedGoal}), Pfadfindung ({@code PathFinder#findPath}, mit Erfolg/Misserfolg und
 * Endpunkt), Pfad folgen ({@code PathNavigation#tick}), Rest von Brain und GoalSelector. Dazu
 * EntityTickEvent-Handler anderer Mods (vier Messpunkte wie bei den Dimensionen) und ein Sampler mit
 * Fokus auf die Mob-Klassen (welche Mod läuft in diesem Code, auch per Mixin).
 */
public final class MobDiag {

    /** Ein Diagnose-Lauf ist aktiv (von Mixins gelesen). */
    public static volatile boolean active;

    public static final Object BRAIN = "Brain";
    public static final Object GOALS = "GoalSelector";
    public static final Object NAVIGATION = "Navigation";
    public static final Object PATHFINDING = "Pathfinding";

    private static final int MAX_DEPTH = 64;
    private static final Object[] KEYS = new Object[MAX_DEPTH];
    private static final long[] STARTS = new long[MAX_DEPTH];
    private static final long[] CHILDREN = new long[MAX_DEPTH];
    private static int depth;

    private static Thread serverThread;
    private static IdentityHashMap<Entity, MobStats> targets;
    private static MobStats current;

    // Laufender Lauf (nur Server-Thread)
    private static int ticksLeft;
    private static int ticksDone;
    private static CommandSourceStack source;
    private static SamplerSession session;
    private static MobRequest request;

    private MobDiag() {
    }

    /** Anfrage: welche Mobs, wo, wie lange. */
    record MobRequest(String dimension, BlockPos center, de.ticksleuth.i18n.Txt description, int seconds, Entity focusEntity) {
    }

    /** @return true, solange eine Diagnose läuft */
    public static boolean running() {
        return active;
    }

    /** Startet die Diagnose (Server-Thread). */
    static void start(CommandSourceStack src, List<Mob> mobs, MobRequest req) {
        serverThread = Thread.currentThread();
        targets = new IdentityHashMap<>();
        Set<String> classes = new HashSet<>();
        for (Mob m : mobs) {
            targets.put(m, new MobStats(m));
            classes.add(m.getClass().getName());
        }
        depth = 0;
        current = null;
        ticksLeft = req.seconds() * 20;
        ticksDone = 0;
        source = src;
        request = req;
        session = StackSampler.start(SamplerSession.Scope.SERVER);
        if (session != null) {
            session.setFocus(classes);
        }
        active = true;
        de.ticksleuth.instrument.TickListeners.mobDiagnosis(true);
        de.ticksleuth.monitor.MonitorControl.refresh(); // Modus manual: Tick-Listener für die Diagnose anmelden
        TickSleuth.LOGGER.info("[TickSleuth] Mob diagnosis started: {} mobs ({}), {} s.", mobs.size(), req.description().get(de.ticksleuth.i18n.Lang.EN), req.seconds());
    }

    /** Am Ende jedes Server-Ticks (vom Tick-Monitor). */
    public static void onServerTick() {
        MobHighlight.tick();
        if (!active) {
            return;
        }
        ticksDone++;
        if (--ticksLeft > 0) {
            return;
        }
        active = false;
        de.ticksleuth.instrument.TickListeners.mobDiagnosis(false);
        current = null;
        IdentityHashMap<Entity, MobStats> stats = targets;
        targets = null;
        SamplerSession s = session;
        session = null;
        StackSampler.stop(s);
        MobAnalyzer.finish(source, request, stats, ticksDone, s);
        source = null;
        de.ticksleuth.monitor.MonitorControl.refresh();
    }

    /** Server-Stopp: Lauf verwerfen. */
    public static void abort() {
        active = false;
        de.ticksleuth.instrument.TickListeners.mobDiagnosis(false);
        current = null;
        targets = null;
        if (session != null) {
            StackSampler.stop(session);
            session = null;
        }
    }

    // ---------------------------------------------------------------- Entity-Tick

    /** EntityTickEvent.Pre, HIGHEST: Beginn inkl. Handler anderer Mods. */
    public static void onEntityPreFirst(EntityTickEvent.Pre event) {
        if (!active || Thread.currentThread() != serverThread) {
            return;
        }
        MobStats st = targets.get(event.getEntity());
        current = st;
        depth = 0;
        if (st != null) {
            st.tickStart = System.nanoTime();
            st.vanillaStart = 0;
        }
    }

    /** EntityTickEvent.Pre, LOWEST: ab hier läuft der eigentliche Tick. */
    public static void onEntityPreLast(EntityTickEvent.Pre event) {
        MobStats st = current;
        if (st != null && event.getEntity() == st.entity) {
            st.vanillaStart = System.nanoTime();
        }
    }

    /** EntityTickEvent.Post, HIGHEST: Ende des eigentlichen Ticks. */
    public static void onEntityPostFirst(EntityTickEvent.Post event) {
        MobStats st = current;
        if (st != null && event.getEntity() == st.entity && st.vanillaStart != 0) {
            st.vanillaNanos += System.nanoTime() - st.vanillaStart;
            st.vanillaStart = 0;
        }
    }

    /** EntityTickEvent.Post, LOWEST: Ende inkl. Handler anderer Mods. */
    public static void onEntityPostLast(EntityTickEvent.Post event) {
        MobStats st = current;
        if (st == null || event.getEntity() != st.entity) {
            return;
        }
        st.totalNanos += System.nanoTime() - st.tickStart;
        st.ticks++;
        st.track();
        current = null;
        depth = 0;
    }

    // ---------------------------------------------------------------- KI-Teile (Mixins)

    /** Beginn eines KI-Teils (Behavior, Sensor, Goal, Brain, Navigation, Pfadfindung). */
    public static void enter(Object key) {
        if (current == null || Thread.currentThread() != serverThread) {
            return;
        }
        if (depth < MAX_DEPTH) {
            KEYS[depth] = key;
            STARTS[depth] = System.nanoTime();
            CHILDREN[depth] = 0;
        }
        depth++;
    }

    /**
     * Ende eines KI-Teils.
     *
     * @param started bei Behaviors: tryStart lieferte true (wurde gestartet bzw. ausgelöst)
     */
    public static void exit(Object key, boolean started) {
        MobStats st = current;
        if (st == null || Thread.currentThread() != serverThread || depth <= 0) {
            return;
        }
        depth--;
        if (depth >= MAX_DEPTH || KEYS[depth] != key) {
            depth = 0; // Stapel durcheinander (Ausnahme in einem Teil) – neu beginnen
            return;
        }
        long elapsed = System.nanoTime() - STARTS[depth];
        st.add(key, elapsed - CHILDREN[depth], started);
        if (depth > 0) {
            CHILDREN[depth - 1] += elapsed;
        }
    }

    /** Ende einer Pfadsuche: Ergebnis auswerten (Erfolg, Endpunkt, Ziel). */
    public static void pathDone(Set<BlockPos> targetPositions, Path path) {
        MobStats st = current;
        if (st == null || Thread.currentThread() != serverThread || depth <= 0 || depth > MAX_DEPTH) {
            return;
        }
        long elapsed = System.nanoTime() - STARTS[depth - 1];
        Object parent = depth >= 2 ? KEYS[depth - 2] : null;
        boolean ok = path != null && path.canReach();
        st.path(parent, elapsed, ok, targetPositions, path);
    }
}
