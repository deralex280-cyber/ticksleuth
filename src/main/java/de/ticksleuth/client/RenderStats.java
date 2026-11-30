package de.ticksleuth.client;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.instrument.RenderSample;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Queue;

/**
 * Phase 9: Render-Zeiten pro Block-Entity-Typ, Entity-Typ und für Partikel (Render-Thread).
 * <p>
 * Nur während einer Client-Analyse aktiv ({@link #active}, volatile). Verschachtelte Aufrufe (ein Block-Entity-Renderer,
 * der eine Entity zeichnet) werden exklusiv gezählt: die Zeit des inneren Aufrufs wird dem äußeren abgezogen. Pro
 * Aufruf nur zwei {@code System.nanoTime()} und ein Map-Zugriff, keine Allokation (außer beim ersten Auftreten eines
 * Typs).
 */
public final class RenderStats {

    public static final int BE = 0;
    public static final int ENTITY = 1;
    public static final int PARTICLES = 2;

    /** Messung läuft (gesetzt vom Client-Monitor beim Start/Ende einer Client-Analyse). */
    public static volatile boolean active;

    private static final int MAX_DEPTH = 32;
    private static final long[] START = new long[MAX_DEPTH];
    private static final long[] CHILD = new long[MAX_DEPTH];
    private static final Object[] KEY = new Object[MAX_DEPTH];
    private static final byte[] CAT = new byte[MAX_DEPTH];
    private static int depth;

    private static final IdentityHashMap<Object, long[]> BE_TYPES = new IdentityHashMap<>();
    private static final IdentityHashMap<Object, long[]> ENTITY_TYPES = new IdentityHashMap<>();
    private static long particleNanos;
    private static final IdentityHashMap<Class<?>, long[]> PARTICLE_COUNTS = new IdentityHashMap<>();
    private static int particleCountSamples;
    private static long frames;
    private static Thread renderThread;

    private RenderStats() {
    }

    /** Render-Thread: neues Fenster beginnen. */
    public static void begin() {
        BE_TYPES.clear();
        ENTITY_TYPES.clear();
        PARTICLE_COUNTS.clear();
        particleNanos = 0;
        particleCountSamples = 0;
        frames = 0;
        depth = 0;
        renderThread = Thread.currentThread();
        active = true;
    }

    /** Render-Thread: Anfang eines Bildes (hält den Stapel sauber, falls ein Aufruf per Ausnahme abbrach). */
    public static void onFrame() {
        if (active) {
            frames++;
            depth = 0;
        }
    }

    /** Mixin HEAD. */
    public static void enter(int category, Object key) {
        if (!active || Thread.currentThread() != renderThread) {
            return;
        }
        if (depth >= MAX_DEPTH) {
            depth = 0; // sollte nie passieren – lieber neu anfangen als falsch zählen
            return;
        }
        START[depth] = System.nanoTime();
        CHILD[depth] = 0;
        KEY[depth] = key;
        CAT[depth] = (byte) category;
        depth++;
    }

    /** Mixin RETURN. */
    public static void exit(int category) {
        if (!active || Thread.currentThread() != renderThread || depth == 0) {
            return;
        }
        int d = --depth;
        if (CAT[d] != category) {
            depth = 0; // unpassendes Ende (Ausnahme dazwischen) → Stapel verwerfen
            return;
        }
        long elapsed = System.nanoTime() - START[d];
        long exclusive = elapsed - CHILD[d];
        if (d > 0) {
            CHILD[d - 1] += elapsed;
        }
        Object key = KEY[d];
        KEY[d] = null;
        switch (category) {
            case BE -> add(BE_TYPES, key, exclusive);
            case ENTITY -> add(ENTITY_TYPES, key, exclusive);
            default -> particleNanos += exclusive;
        }
    }

    private static void add(IdentityHashMap<Object, long[]> map, Object key, long nanos) {
        if (key == null) {
            return;
        }
        long[] v = map.get(key);
        if (v == null) {
            v = new long[3];
            map.put(key, v);
        }
        v[0] += nanos;
        v[1]++;
        if (nanos > v[2]) {
            v[2] = nanos;
        }
    }

    /** Render-Thread, einmal pro Sekunde während der Analyse: Partikel pro Klasse zählen. */
    public static void countParticles() {
        if (!active) {
            return;
        }
        try {
            Minecraft mc = Minecraft.getInstance();
            for (Queue<Particle> q : mc.particleEngine.particles.values()) {
                for (Particle p : q) {
                    long[] c = PARTICLE_COUNTS.get(p.getClass());
                    if (c == null) {
                        c = new long[1];
                        PARTICLE_COUNTS.put(p.getClass(), c);
                    }
                    c[0]++;
                }
            }
            particleCountSamples++;
        } catch (RuntimeException e) {
            TickSleuth.LOGGER.debug("[TickSleuth] Cannot count particles: {}", e.toString());
        }
    }

    /** Render-Thread: Fenster beenden und Kopie liefern. */
    public static RenderSample end() {
        active = false;
        Map<Object, long[]> be = copy(BE_TYPES);
        Map<Object, long[]> en = copy(ENTITY_TYPES);
        Map<Class<?>, Long> counts = new HashMap<>();
        PARTICLE_COUNTS.forEach((k, v) -> counts.put(k, v[0]));
        return new RenderSample(be, en, particleNanos, counts, particleCountSamples, frames, shaderPack(), shaderToggleKey());
    }

    private static Map<Object, long[]> copy(IdentityHashMap<Object, long[]> m) {
        IdentityHashMap<Object, long[]> out = new IdentityHashMap<>();
        m.forEach((k, v) -> out.put(k, v.clone()));
        return out;
    }

    /** Aktives Shaderpack über die öffentliche Iris-API (auch Oculus), per Reflection – ohne Iris einfach null. */
    static String shaderPack() {
        try {
            Class<?> api = Class.forName("net.irisshaders.iris.api.v0.IrisApi");
            Object inst = api.getMethod("getInstance").invoke(null);
            boolean inUse = (boolean) api.getMethod("isShaderPackInUse").invoke(inst);
            if (!inUse) {
                return null;
            }
            try {
                Object name = Class.forName("net.irisshaders.iris.Iris").getMethod("getCurrentPackName").invoke(null);
                return name != null ? name.toString() : "unbekannt";
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                return "unbekannt";
            }
        } catch (ClassNotFoundException e) {
            return null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /** Aktuelle Taste von Iris' "Shader umschalten" (Name aus der echten Tastenbelegung). */
    private static String shaderToggleKey() {
        try {
            for (KeyMapping k : Minecraft.getInstance().options.keyMappings) {
                if (k.getName().equals("iris.keybind.toggleShaders")) {
                    return k.isUnbound() ? null : k.getTranslatedKeyMessage().getString();
                }
            }
        } catch (RuntimeException ignored) {
            // ohne Tastenbelegung kein Hinweis
        }
        return null;
    }
}
