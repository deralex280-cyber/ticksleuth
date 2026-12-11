package de.ticksleuth.sampler;

import de.ticksleuth.attribution.ModKey;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Eine laufende Sampler-Sitzung (Analysefenster des Servers oder des Clients).
 * <p>
 * Nimmt Samples vom JFR-Stream-Thread und vom Sonden-Thread entgegen (synchronisiert – es sind nur
 * einige hundert Samples pro Sekunde) und verdichtet sie sofort, damit kein Stack gespeichert
 * werden muss. Läuft nie auf dem Server- oder Render-Thread.
 * <p>
 * <b>Arbeit und Warten werden getrennt gezählt.</b> Im JFR-Modus stammen Arbeits-Samples von JFR,
 * Warte-Samples von der Sonde. JFR sampelt einen einzelnen Thread aber nicht in jedem Intervall
 * (es wählt pro Periode nur einige Threads aus – in großen Modpacks mit vielen beschäftigten Threads
 * kommt der Server-Thread teils nur in jedem zehnten Durchgang dran). Die Arbeits-Samples des
 * Server-Threads werden deshalb hochgerechnet:
 * <ol>
 *   <li>Maßstab: wie oft die Sonde den Server-Thread <i>innerhalb eines Ticks</i> laufen sah
 *       (zwischen den Ticks ist das unbrauchbar: dort wartet er teils aktiv per Thread.yield).</li>
 *   <li>Obergrenze: die gemessene Tick-Zeit (Arbeit + Warten im Tick kann nicht länger sein).</li>
 * </ol>
 * Derselbe Faktor gilt für die Arbeit zwischen den Ticks (gleicher Thread, gleiche JFR-Abdeckung).
 */
public final class SamplerSession {

    /** Höchstzahl der Knoten pro Aufrufbaum im Bericht. */
    private static final int MAX_TREE_NODES = 400;
    /** Erst ab so vielen Sonden-Beobachtungen im Tick wird hochgerechnet. */
    private static final int MIN_RUNNABLE_OBSERVATIONS = 10;

    /** Welche Threads diese Sitzung auswertet. */
    public enum Scope { SERVER, CLIENT }

    final Scope scope;
    final long startMillis;
    private volatile long endMillis = Long.MAX_VALUE;
    private final Map<String, Group> groups = new LinkedHashMap<>();
    private volatile SamplerResult result;
    double cpuStartMs;
    long probeCallsStart;
    long probeNanosStart;
    /** Sonde: wie oft der Server-Thread innerhalb eines Ticks lief (Basis der Hochrechnung). */
    private long serverRunnableInTick;
    /** Sonde: wie oft er außerhalb eines Ticks als laufend erschien (nur Information). */
    private long serverRunnableBetween;
    /** Ob Arbeits-Samples des Server-Threads von JFR kamen (dann Hochrechnung nötig). */
    private boolean serverBusyFromJfr;
    /** Ab wann tatsächlich gesampelt wurde (Start des Backends im Worker; JFR braucht etwas). */
    volatile long samplingStartMillis;
    /** Gemessene Tick-Zeit des Analysefensters (ms, Instrumentierung) oder NaN. */
    private volatile double measuredTickMs = Double.NaN;

    SamplerSession(Scope scope, long startMillis) {
        this.scope = scope;
        this.startMillis = startMillis;
    }

    void markEnd(long millis) {
        endMillis = millis;
    }

    /** @return true, wenn die Sitzung Samples dieser Gruppe auswertet */
    boolean accepts(String group) {
        boolean client = ThreadGroups.isClientGroup(group);
        // Phase 9: ohne Sodium baut Vanilla die Chunk-Geometrie auf den Worker-Main-Threads → auch für die Client-Analyse
        return scope == Scope.CLIENT ? client || group.equals(ThreadGroups.VANILLA_WORKERS) : !client;
    }

    /** @return das Ergebnis, sobald die Sitzung beendet und ausgewertet ist (sonst null) */
    public SamplerResult result() {
        return result;
    }

    void setResult(SamplerResult r) {
        result = r;
    }

    /** Sonde (JFR-Modus): Server-Thread lief gerade. */
    synchronized void noteServerRunnable(long timeMillis, boolean inTick) {
        if (timeMillis >= startMillis && timeMillis <= endMillis) {
            if (inTick) {
                serverRunnableInTick++;
            } else {
                serverRunnableBetween++;
            }
        }
    }

    /**
     * Gemessene Tick-Zeit des Analysefensters (Summe der Tick-Dauern, ms) – Obergrenze für die
     * Hochrechnung. Vor {@link StackSampler#stop} aufrufen.
     */
    public void setMeasuredTickMs(double totalTickMs) {
        measuredTickMs = totalTickMs;
    }

    // ----------------------------------------------------------- Fokus (Mob-Diagnose)

    /**
     * Fokus-Auswertung (Phase 7c): nur Server-Samples, in denen Code einer der Fokus-Klassen läuft (z. B.
     * {@code Villager#customServerAiStep}). Für alles darunter: Verursacher, beteiligte Mods (auch
     * Mixins in Vanilla-Klassen) mit ihren Methoden und das KI-Teil (Behavior, Sensor, Goal, Pfadfindung).
     * Gewichte sind Roh-Samples – nur Anteile sind aussagekräftig.
     */
    public static final class Focus {
        final Set<String> classes;
        public double totalMs;
        public final Map<String, Double> culprits = new HashMap<>();
        public final Map<ModKey, Double> involved = new HashMap<>();
        public final Map<String, Double> modMethods = new HashMap<>();
        public final Map<String, Double> aiParts = new HashMap<>();

        Focus(Set<String> classes) {
            this.classes = classes;
        }
    }

    private volatile Focus focus;

    /** Setzt den Fokus (vollqualifizierte Klassennamen); vor dem ersten Sample aufrufen. */
    public void setFocus(Set<String> classNames) {
        focus = new Focus(Set.copyOf(classNames));
    }

    /** @return Fokus-Auswertung oder null (nach {@link #result()} vollständig) */
    public synchronized Focus focus() {
        return focus;
    }

    private void recordFocus(FrameInfo[] frames, int count, String bucket, double weightMs) {
        Focus f = focus;
        int fi = -1;
        for (int i = count - 1; i >= 0; i--) { // äußerstes Vorkommen (Wurzel liegt hinten)
            if (f.classes.contains(frames[i].className())) {
                fi = i;
                break;
            }
        }
        if (fi < 0) {
            return;
        }
        f.totalMs += weightMs;
        f.culprits.merge(bucket, weightMs, Double::sum);
        Set<ModKey> seen = new HashSet<>();
        for (int i = 0; i <= fi; i++) {
            FrameInfo fr = frames[i];
            if (fr.isModFrame() && seen.add(fr.mod())) {
                f.involved.merge(fr.mod(), weightMs, Double::sum);
                f.modMethods.merge(fr.mod().name() + "|" + fr.display() + (fr.mixinMod() != null ? " (Mixin)" : ""),
                        weightMs, Double::sum);
            }
        }
        String part = AI_PART_OTHER;
        for (int i = 0; i <= fi; i++) {
            String c = frames[i].className();
            if (isAiClass(c)) {
                String simple = c.substring(c.lastIndexOf('.') + 1);
                int inner = simple.indexOf('$');
                part = inner > 0 ? simple.substring(0, inner) : simple;
                break;
            }
        }
        f.aiParts.merge(part, weightMs, Double::sum);
    }

    private static boolean isAiClass(String c) {
        if (c.startsWith("net.minecraft.world.entity.ai.behavior.declarative.") || c.endsWith(".GoalSelector")
                || c.endsWith(".WrappedGoal") || c.endsWith(".Brain")) {
            return false;
        }
        return c.startsWith("net.minecraft.world.entity.ai.behavior.") || c.startsWith("net.minecraft.world.entity.ai.sensing.")
                || c.startsWith("net.minecraft.world.entity.ai.goal.") || c.startsWith("net.minecraft.world.level.pathfinder.")
                || c.startsWith("net.minecraft.world.entity.ai.navigation.") || c.startsWith("net.minecraft.world.entity.ai.village.");
    }

    // ------------------------------------------------------------- Aufnahme

    /**
     * Verarbeitet ein Sample.
     *
     * @param frames   Frames, oberster (Blatt) zuerst
     * @param waiting  laut Thread-Zustand wartend (nur von der Sonde gesetzt)
     * @param fromJfr  Sample stammt von JFR
     * @param weightMs Gewicht des Samples in ms (= Intervall)
     */
    synchronized void add(String groupName, long threadId, FrameInfo[] frames, int count, boolean truncated,
                          boolean waiting, boolean fromJfr, long timeMillis, double weightMs) {
        if (timeMillis < startMillis || timeMillis > endMillis || count == 0) {
            return;
        }
        Group g = groups.computeIfAbsent(groupName, Group::new);
        g.threads.add(threadId);
        boolean server = g.name.equals(ThreadGroups.SERVER);

        // 1) Wartet der Thread? (Warte-Baustein über dem ersten "echten" Frame oder Zustand laut Sonde)
        boolean waits = waiting;
        for (int i = 0; i < count && !waits; i++) {
            if (frames[i].waitPrimitive()) {
                waits = true;
            } else if (!frames[i].isJava() && !frames[i].waitInfra()) {
                break;
            }
        }
        boolean inTick = false;
        for (int i = 0; i < count; i++) {
            if (frames[i].tickMarker()) {
                inTick = true;
                break;
            }
        }
        if (waits) {
            if (!server && !g.name.equals(ThreadGroups.RENDER)) {
                g.idleMs += weightMs; // Worker ohne Arbeit
                return;
            }
            // Normales Warten zwischen Ticks/Bildern? (idleMarker vor einem taskMarker)
            for (int i = 0; i < count; i++) {
                if (frames[i].taskMarker()) {
                    break;
                }
                if (frames[i].idleMarker()) {
                    g.idleMs += weightMs;
                    return;
                }
            }
            recordWait(g, frames, count, inTick, weightMs);
            addToTree(g, frames, count, truncated, weightMs, false);
        } else {
            if (server && fromJfr) {
                serverBusyFromJfr = true;
            }
            g.busySamples++;
            recordBusy(g, frames, count, inTick, weightMs);
            addToTree(g, frames, count, truncated, weightMs, true);
        }
        g.samples++;
    }

    private void recordWait(Group g, FrameInfo[] frames, int count, boolean inTick, double weightMs) {
        g.waitMs += weightMs;
        if (inTick) {
            g.inTickWaitMs += weightMs;
        } else {
            g.betweenWaitMs += weightMs;
        }
        int waiterIdx = -1;
        for (int i = 0; i < count; i++) {
            FrameInfo f = frames[i];
            if (!f.isJava() && !f.waitInfra()) {
                waiterIdx = i;
                break;
            }
        }
        FrameInfo waiter = waiterIdx >= 0 ? frames[waiterIdx] : frames[0];
        String label = null;
        for (int i = Math.max(waiterIdx, 0); i < count && label == null; i++) {
            label = frames[i].waitLabel();
        }
        for (int i = 0; i < count && label == null; i++) {
            if (frames[i].waitPrimitive()) {
                label = frames[i].waitLabel();
            }
        }
        if (label == null) {
            label = "in " + waiter.display();
        }
        // Auslösende Mod: wie beim Verursacher, Hüllen samt ihren Hilfsklassen sind Durchreiche (1.0.1)
        int ii = Culprits.culprit(frames, Math.max(waiterIdx, 0), count, -1, null);
        ModKey initiator = ii >= 0 ? frames[ii].mod() : ModKey.MINECRAFT;
        String key = label + '|' + waiter.display() + '|' + initiator.id();
        WaitAgg w = g.waits.computeIfAbsent(key, k -> new WaitAgg());
        w.label = label;
        w.waiter = waiter.display();
        w.initiator = initiator;
        w.ms += weightMs;
        if (inTick) {
            w.inTickMs += weightMs;
        }
        g.waitBuckets.merge(de.ticksleuth.i18n.Labels.WAIT + label, weightMs, Double::sum);
        ModAgg m = g.mod(initiator);
        m.culpritWait += weightMs;
        m.totalWait += weightMs;
    }

    private void recordBusy(Group g, FrameInfo[] frames, int count, boolean inTick, double weightMs) {
        if (inTick) {
            g.inTickBusyMs += weightMs;
        } else {
            g.betweenBusyMs += weightMs;
        }
        // Eigene Zeit: erster Frame, der weder JDK noch Bibliothek ist (deren Zeit zählt zum Aufrufer)
        int selfIdx = Culprits.selfIndex(frames, count);
        g.mod(frames[selfIdx].mod()).self += weightMs;

        // Gesamtzeit je beteiligter Mod (inklusive aufgerufener Mods). Die teuersten Methoden zählen dagegen nur die
        // Zeit, in der die Mod selbst Verursacher ist (culpritBucket) – sonst stand eine Hülle oder ein Event-Verteiler
        // (wrapOperation-Mixin, EventFactory#invoke …) mit der Zeit aller darunter laufenden Mods in der Liste (1.0.1).
        Set<ModKey> seen = new HashSet<>();
        for (int i = 0; i < count; i++) {
            ModKey mod = frames[i].mod();
            if (mod.equals(ModKey.JAVA) || !seen.add(mod)) {
                continue;
            }
            g.mod(mod).total += weightMs;
        }

        // Verursacher: innerste echte Mod (vom Blatt aus gesucht); sonst Vanilla-/NeoForge-Teilsystem;
        // sonst nicht zugeordnet. Durchreichende Mixin-Hüllen (wrapOperation/redirect …) zählen nur,
        // wenn sie selbst gerade arbeiten (selfIdx) – den umhüllten Code merken wir als "umhüllt".
        String bucket = culpritBucket(g, frames, count, selfIdx, weightMs);
        g.busyBuckets.merge(bucket, weightMs, Double::sum);
        if (focus != null && g.name.equals(ThreadGroups.SERVER)) {
            recordFocus(frames, count, bucket, weightMs);
        }
        if (bucket.equals(de.ticksleuth.i18n.Labels.UNATTRIBUTED) && inTick) {
            g.unattributedInTickMs += weightMs;
        }
        // Phase 6: läuft das unter einem LevelTickEvent-Handler? Dann diesem Handler (Mod) zurechnen
        for (int i = 0; i < count; i++) {
            if (frames[i].levelTickHook()) {
                g.levelTickBuckets.merge(bucket, weightMs, Double::sum);
                break;
            }
        }
    }

    /** Hüllen-Mods des gerade verarbeiteten Samples (nur unter dem Sitzungs-Lock benutzt). */
    private final List<ModKey> wrapperScratch = new ArrayList<>(4);

    /** Bestimmt den Verursacher-Topf eines Arbeits-Samples und bucht die Zeit auf die Mod. */
    private String culpritBucket(Group g, FrameInfo[] frames, int count, int selfIdx, double weightMs) {
        wrapperScratch.clear();
        int c = Culprits.culprit(frames, 0, count, selfIdx, wrapperScratch);
        for (int k = 0; k < wrapperScratch.size(); k++) {
            g.mod(wrapperScratch.get(k)).wrapped += weightMs;
        }
        if (c >= 0) {
            FrameInfo f = frames[c];
            ModAgg m = g.mod(f.mod());
            m.culprit += weightMs;
            if (f.mixinMod() != null) {
                m.viaMixin += weightMs;
            }
            m.methods.merge(f.mixinMod() != null ? f.display() + "|" + f.mixinMod().displayName() : f.display(), weightMs, Double::sum);
            return de.ticksleuth.i18n.Labels.MOD + f.mod().name(); // sprachneutral (Schlüssel), Anzeige über Labels.bucket
        }
        int hit = -1;
        for (int i = 0; i < count && hit < 0; i++) {
            if (frames[i].subsystem() != null && !frames[i].genericSubsystem()) {
                hit = i;
            }
        }
        for (int i = 0; i < count && hit < 0; i++) {
            if (frames[i].subsystem() != null) {
                hit = i;
            }
        }
        if (hit >= 0) {
            ModKey owner = frames[hit].ownMod().equals(ModKey.NEOFORGE) ? ModKey.NEOFORGE : ModKey.MINECRAFT;
            g.mod(owner).culprit += weightMs;
            return (owner == ModKey.NEOFORGE ? de.ticksleuth.i18n.Labels.NEOFORGE : de.ticksleuth.i18n.Labels.VANILLA) + frames[hit].subsystem();
        }
        return de.ticksleuth.i18n.Labels.UNATTRIBUTED;
    }

    private void addToTree(Group g, FrameInfo[] frames, int count, boolean truncated, double weightMs, boolean busy) {
        Node node = g.root;
        node.add(weightMs, busy);
        if (truncated) {
            node = node.child(TRUNCATED, TRUNCATED, null);
            node.add(weightMs, busy);
        }
        for (int i = count - 1; i >= 0; i--) {
            node = node.child(frames[i].className() + "#" + frames[i].display(), frames[i].display(), frames[i]);
            node.add(weightMs, busy);
        }
        if (busy) {
            node.selfBusy += weightMs;
        } else {
            node.selfWait += weightMs;
        }
    }

    // ---------------------------------------------------------- Auswertung

    /** Erzeugt das unveränderliche Ergebnis (im Worker-Thread, nach Ende der Sitzung). */
    synchronized SamplerResult build(de.ticksleuth.i18n.Txt backend, int intervalMs, long probeCalls, long probeNanos,
                                     double samplerCpuMs, double treeMinShare) {
        List<SamplerResult.GroupResult> out = new ArrayList<>();
        List<Group> sorted = new ArrayList<>(groups.values());
        sorted.sort(Comparator.comparing((Group g) -> !g.name.equals(ThreadGroups.SERVER))
                .thenComparing(g -> -(g.busyMs() + g.waitMs)));
        de.ticksleuth.i18n.Txt backendInfo = backend;
        for (Group g : sorted) {
            double scale = 1;
            if (g.name.equals(ThreadGroups.SERVER) && serverBusyFromJfr && g.busyMs() > 0) {
                scale = serverScale(g, intervalMs);
                backendInfo = de.ticksleuth.i18n.Txt.of("ticksleuth.fmt.join", backend, scaleNote);
            } else if (g.name.equals(ThreadGroups.SERVER) && g.busyMs() > 0) {
                // Phase 10: ThreadMXBean-Modus – keine Hochrechnung, aber dieselbe Obergrenze (Arbeit + Warten im Tick ≤
                // gemessene Tick-Zeit); sonst konnte ein Anteil über 100 % entstehen (Sonde läuft mit festem Takt nach)
                scale = Math.min(1, tickCap(g));
            }
            final double s = scale;
            List<SamplerResult.ModSample> mods = new ArrayList<>();
            for (Map.Entry<ModKey, ModAgg> e : g.mods.entrySet()) {
                ModAgg a = e.getValue();
                List<SamplerResult.MethodCost> methods = a.methods.entrySet().stream()
                        .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                        .limit(5)
                        .map(me -> {
                            String[] parts = me.getKey().split("\\|", 2);
                            return new SamplerResult.MethodCost(parts[0], me.getValue() * s, parts.length > 1 ? parts[1] : null);
                        })
                        .toList();
                mods.add(new SamplerResult.ModSample(e.getKey(), a.self * s, a.total * s + a.totalWait,
                        a.culprit * s + a.culpritWait, a.viaMixin * s, a.wrapped * s, methods));
            }
            mods.sort(Comparator.comparingDouble(SamplerResult.ModSample::selfMs).reversed());
            List<SamplerResult.WaitCost> waits = g.waits.values().stream()
                    .map(w -> new SamplerResult.WaitCost(w.label, w.waiter, w.initiator, w.ms, w.inTickMs))
                    .sorted(Comparator.comparingDouble(SamplerResult.WaitCost::ms).reversed())
                    .limit(20)
                    .toList();
            Map<String, Double> merged = new HashMap<>();
            g.busyBuckets.forEach((k, v) -> merged.merge(k, v * s, Double::sum));
            g.waitBuckets.forEach((k, v) -> merged.merge(k, v, Double::sum));
            Map<String, Double> buckets = new LinkedHashMap<>();
            merged.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                    .forEach(e -> buckets.put(e.getKey(), e.getValue()));
            double rootTotal = g.root.totalBusy * s + g.root.totalWait;
            // Äste unter dem Mindestanteil oder unter 2 Samples fallen weg; das Knotenbudget wird nach
            // Gewicht vergeben (die teuersten Knoten zuerst, quer über alle Äste)
            double minMs = Math.max(rootTotal * treeMinShare, 2.0 * g.sampleWeightMs() * s);
            // Auflösung: Gewicht eines einzelnen Arbeits-Samples nach Hochrechnung
            double resolution = g.busySamples > 0 ? g.busyMs() * s / g.busySamples : intervalMs;
            out.add(new SamplerResult.GroupResult(g.name, g.threads.size(), g.samples, g.busyMs() * s, g.waitMs, g.idleMs,
                    g.inTickBusyMs * s + g.inTickWaitMs, g.betweenBusyMs * s + g.betweenWaitMs, List.copyOf(mods), buckets,
                    g.unattributedInTickMs * s, waits, prune(g.root, minMs, s), resolution, scaled(g.levelTickBuckets, s)));
        }
        return new SamplerResult(backendInfo, intervalMs, (endMillisOrNow() - startMillis) / 1000.0, List.copyOf(out),
                probeCalls, probeNanos, samplerCpuMs);
    }

    /** Teil der Mob-KI für Code außerhalb der KI-Klassen (Anzeige in der Mob-Diagnose übersetzt). */
    public static final String AI_PART_OTHER = "other";
    /** Knotennamen des Aufrufbaums (sprachunabhängig, auch im JSON-Bericht). */
    public static final String TRUNCATED = "[stack truncated]";
    public static final String ROOT = "[root]";

    private de.ticksleuth.i18n.Txt scaleNote;

    private static Map<String, Double> scaled(Map<String, Double> in, double s) {
        Map<String, Double> out = new LinkedHashMap<>();
        in.entrySet().stream().sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .forEach(e -> out.put(e.getKey(), e.getValue() * s));
        return out;
    }

    /**
     * Hochrechnungsfaktor für die JFR-Arbeits-Samples des Server-Threads (siehe Klassenkommentar).
     * Setzt {@link #scaleNote} für die Backend-Beschreibung im Bericht.
     */
    private double serverScale(Group g, int probeIntervalMs) {
        double rawInTick = g.inTickBusyMs;
        double scale;
        boolean probeBased;
        if (rawInTick > 0 && serverRunnableInTick >= MIN_RUNNABLE_OBSERVATIONS) {
            scale = serverRunnableInTick * (double) probeIntervalMs / rawInTick;
            probeBased = true;
        } else {
            scale = 1;
            probeBased = false;
        }
        // Obergrenze: Arbeit + Warten im Tick ≤ gemessene Tick-Zeit (anteilig für die Zeit, in der
        // wirklich gesampelt wurde – JFR startet erst nach einigen hundert Millisekunden)
        boolean capped = false;
        double measured = measuredTickMs;
        long end = endMillisOrNow();
        long sampleStart = samplingStartMillis > 0 ? Math.max(startMillis, samplingStartMillis) : startMillis;
        if (!Double.isNaN(measured) && rawInTick > 0 && end > startMillis) {
            double share = Math.min(1, (end - sampleStart) / (double) (end - startMillis));
            double target = measured * share - g.inTickWaitMs;
            double max = target / rawInTick;
            if (max > 0 && scale > max * 1.02) {
                scale = max;
                capped = true;
            }
        }
        scale = Math.max(0.1, Math.min(50, scale));
        // Abdeckung: Anteil der Laufzeit, in der JFR den Thread erfasst hat
        scaleNote = de.ticksleuth.i18n.Txt.of("ticksleuth.sampler.scale_note", Math.min(100, 100 / scale), scale,
                de.ticksleuth.i18n.Txt.of(probeBased ? "ticksleuth.sampler.scale_probe" : "ticksleuth.sampler.scale_none"),
                capped ? de.ticksleuth.i18n.Txt.of("ticksleuth.sampler.scale_capped") : "", g.busySamples);
        return scale;
    }

    /** Faktor, der Arbeit im Tick auf die gemessene Tick-Zeit begrenzt (abzüglich Warten im Tick); 1 = keine Grenze bekannt. */
    private double tickCap(Group g) {
        double rawInTick = g.inTickBusyMs;
        long end = endMillisOrNow();
        if (Double.isNaN(measuredTickMs) || rawInTick <= 0 || end <= startMillis) {
            return 1;
        }
        long sampleStart = samplingStartMillis > 0 ? Math.max(startMillis, samplingStartMillis) : startMillis;
        double share = Math.min(1, (end - sampleStart) / (double) (end - startMillis));
        double max = (measuredTickMs * share - g.inTickWaitMs) / rawInTick;
        return max > 0 ? max : 1;
    }

    private long endMillisOrNow() {
        return endMillis == Long.MAX_VALUE ? System.currentTimeMillis() : endMillis;
    }

    /** Veränderlicher Zwischenknoten für die gewichtete Kürzung. */
    private static final class Out {
        final Node node;
        final List<Out> children = new ArrayList<>();

        Out(Node node) {
            this.node = node;
        }
    }

    /**
     * Kürzt den Baum best-first: Aus allen noch offenen Knoten wird immer der teuerste übernommen,
     * bis das Budget erschöpft ist. So bleiben auch kleinere Äste (z. B. Event-Handler) mehrere
     * Ebenen tief sichtbar, statt dass der größte Ast das ganze Budget verbraucht.
     */
    private static SamplerResult.TreeNode prune(Node root, double minMs, double scale) {
        java.util.function.ToDoubleFunction<Node> weight = n -> n.totalBusy * scale + n.totalWait;
        Out rootOut = new Out(root);
        record Pending(Node node, Out parent) {
        }
        java.util.PriorityQueue<Pending> queue = new java.util.PriorityQueue<>(
                Comparator.comparingDouble((Pending p) -> weight.applyAsDouble(p.node())).reversed());
        root.children.values().forEach(c -> queue.add(new Pending(c, rootOut)));
        int budget = MAX_TREE_NODES - 1;
        while (!queue.isEmpty() && budget > 0) {
            Pending p = queue.poll();
            if (weight.applyAsDouble(p.node()) < minMs) {
                break; // alle übrigen sind noch leichter
            }
            Out o = new Out(p.node());
            p.parent().children.add(o);
            budget--;
            p.node().children.values().forEach(c -> queue.add(new Pending(c, o)));
        }
        return toResult(rootOut, scale);
    }

    private static SamplerResult.TreeNode toResult(Out o, double scale) {
        Node n = o.node;
        List<SamplerResult.TreeNode> children = new ArrayList<>(o.children.size());
        o.children.sort(Comparator.comparingDouble((Out c) -> c.node.totalBusy * scale + c.node.totalWait).reversed());
        for (Out c : o.children) {
            children.add(toResult(c, scale));
        }
        String mod = n.frame != null ? n.frame.mod().id() : null;
        String mixin = n.frame != null && n.frame.mixinMod() != null ? n.frame.mixinMod().id() : null;
        return new SamplerResult.TreeNode(n.name, mod, mixin, n.totalBusy * scale + n.totalWait,
                n.selfBusy * scale + n.selfWait, List.copyOf(children));
    }

    // ------------------------------------------------------------- Interna

    private static final class Group {
        final String name;
        final Set<Long> threads = new HashSet<>();
        final Map<ModKey, ModAgg> mods = new HashMap<>();
        final Map<String, Double> busyBuckets = new HashMap<>();
        final Map<String, Double> waitBuckets = new HashMap<>();
        /** Arbeit unter LevelTickEvent-Handlern, nach Verursacher-Topf */
        final Map<String, Double> levelTickBuckets = new HashMap<>();
        final Map<String, WaitAgg> waits = new HashMap<>();
        final Node root = new Node(ROOT, null);
        long samples;
        long busySamples;
        double idleMs;
        double waitMs;
        double inTickBusyMs;
        double inTickWaitMs;
        double betweenBusyMs;
        double betweenWaitMs;
        double unattributedInTickMs;

        Group(String name) {
            this.name = name;
        }

        ModAgg mod(ModKey key) {
            return mods.computeIfAbsent(key, k -> new ModAgg());
        }

        double busyMs() {
            return inTickBusyMs + betweenBusyMs;
        }

        /** Mittleres Gewicht eines Arbeits-Samples (JFR-Periode kann sich während der Sitzung ändern). */
        double sampleWeightMs() {
            return busySamples > 0 ? busyMs() / busySamples : 10;
        }
    }

    private static final class ModAgg {
        double self;
        double total;
        double culprit;
        double viaMixin;
        /** Zeit in Code, den eine durchreichende Mixin-Hülle dieser Mod umschließt (nicht "verursacht") */
        double wrapped;
        double totalWait;
        double culpritWait;
        final Map<String, Double> methods = new HashMap<>();
    }

    private static final class WaitAgg {
        String label;
        String waiter;
        ModKey initiator;
        double ms;
        double inTickMs;
    }

    private static final class Node {
        final String name;
        final FrameInfo frame;
        final Map<String, Node> children = new HashMap<>();
        double totalBusy;
        double totalWait;
        double selfBusy;
        double selfWait;

        Node(String name, FrameInfo frame) {
            this.name = name;
            this.frame = frame;
        }

        void add(double ms, boolean busy) {
            if (busy) {
                totalBusy += ms;
            } else {
                totalWait += ms;
            }
        }

        Node child(String key, String display, FrameInfo frame) {
            Node c = children.get(key);
            if (c == null) {
                c = new Node(display, frame);
                children.put(key, c);
            }
            return c;
        }
    }
}
