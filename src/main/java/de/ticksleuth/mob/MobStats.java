package de.ticksleuth.mob;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.Vec3;

import java.util.IdentityHashMap;
import java.util.Set;

/** Messwerte eines Mobs während einer Diagnose (nur Server-Thread). */
final class MobStats {

    final Mob entity;
    final Vec3 startPos;
    double maxDistance;
    double pathLength;
    private Vec3 lastPos;

    long tickStart;
    long vanillaStart;
    long totalNanos;
    long vanillaNanos;
    int ticks;

    /** KI-Teil → {exklusive ns, Aufrufe, Starts}. */
    final IdentityHashMap<Object, long[]> parts = new IdentityHashMap<>();
    /** Auslöser der Pfadsuche (Behavior/Goal, null = direkt) → {ns, Aufrufe, Fehlschläge}. */
    final IdentityHashMap<Object, long[]> pathByParent = new IdentityHashMap<>();
    int pathCalls;
    int pathFails;
    long pathNanos;
    BlockPos lastFailTarget;
    BlockPos lastFailEnd;
    float lastFailDistance = -1;
    Object lastFailParent;

    MobStats(Mob entity) {
        this.entity = entity;
        this.startPos = entity.position();
        this.lastPos = startPos;
    }

    void add(Object key, long exclusiveNanos, boolean started) {
        long[] v = parts.get(key);
        if (v == null) {
            v = new long[3];
            parts.put(key, v);
        }
        v[0] += exclusiveNanos;
        v[1]++;
        if (started) {
            v[2]++;
        }
    }

    void path(Object parent, long nanos, boolean ok, Set<BlockPos> targets, Path path) {
        pathCalls++;
        pathNanos += nanos;
        Object k = parent != null ? parent : MobDiag.PATHFINDING;
        long[] v = pathByParent.get(k);
        if (v == null) {
            v = new long[3];
            pathByParent.put(k, v);
        }
        v[0] += nanos;
        v[1]++;
        if (!ok) {
            pathFails++;
            v[2]++;
            lastFailParent = parent;
            lastFailTarget = path != null ? path.getTarget() : targets.isEmpty() ? null : targets.iterator().next();
            Node end = path != null ? path.getEndNode() : null;
            lastFailEnd = end != null ? end.asBlockPos() : null;
            lastFailDistance = path != null ? path.getDistToTarget() : -1;
        }
    }

    /** Einmal pro Tick: zurückgelegter Weg (eingesperrt? läuft hin und her?). */
    void track() {
        Vec3 p = entity.position();
        pathLength += p.distanceTo(lastPos);
        lastPos = p;
        maxDistance = Math.max(maxDistance, p.distanceTo(startPos));
    }
}
