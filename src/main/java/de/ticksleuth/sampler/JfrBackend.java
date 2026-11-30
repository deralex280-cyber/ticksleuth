package de.ticksleuth.sampler;

import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedMethod;
import jdk.jfr.consumer.RecordedStackTrace;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingStream;

import java.time.Duration;
import java.util.List;

/**
 * Sampling über Java Flight Recorder (Standard-Backend).
 * <p>
 * {@code jdk.ExecutionSample} erfasst Threads, die gerade Java-Code ausführen (ohne Safepoint-Bias);
 * {@code jdk.NativeMethodSample} zusätzlich Threads in nativem Code – ausgewertet nur für den
 * Render-Thread (OpenGL-Treiber, VSync). Wartende Threads sieht JFR hier nicht; dafür gibt es die
 * Warte-Sonde in {@link StackSampler}.
 * <p>
 * Diese Klasse wird nur innerhalb von try/catch(Throwable) erzeugt: Fehlt das Modul jdk.jfr oder
 * ist JFR abgeschaltet, fällt TickSleuth auf ThreadMXBean zurück.
 */
final class JfrBackend {

    private RecordingStream stream;
    private int periodMs;
    private boolean nativeSamples;

    /**
     * @param periodMs      JFR-Sampling-Periode; jedes Sample zählt mit diesem Gewicht (ms)
     * @param nativeSamples auch jdk.NativeMethodSample (nur für den Render-Thread nötig – auf dem Server
     *                      wäre es reiner Zusatzaufwand: JFR hält dafür zusätzlich Threads an)
     */
    void start(int periodMs, boolean nativeSamples) {
        this.periodMs = periodMs;
        this.nativeSamples = nativeSamples;
        RecordingStream rs = new RecordingStream();
        rs.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(periodMs));
        rs.onEvent("jdk.ExecutionSample", e -> handle(e, false, periodMs));
        if (nativeSamples) {
            rs.enable("jdk.NativeMethodSample").withPeriod(Duration.ofMillis(periodMs));
            rs.onEvent("jdk.NativeMethodSample", e -> handle(e, true, periodMs));
        }
        rs.startAsync();
        stream = rs;
    }

    int periodMs() {
        return periodMs;
    }

    boolean nativeSamples() {
        return nativeSamples;
    }

    /** Stoppt den Stream; {@link RecordingStream#stop()} verarbeitet vorher alle ausstehenden Events. */
    void stop() {
        RecordingStream rs = stream;
        stream = null;
        if (rs == null) {
            return;
        }
        try {
            rs.stop();
        } catch (RuntimeException ignored) {
            // bereits beendet
        } finally {
            rs.close();
        }
    }

    private static void handle(RecordedEvent event, boolean nativeSample, int weightMs) {
        if (!StackSampler.hasSessions()) {
            return;
        }
        RecordedThread thread = event.getThread("sampledThread");
        if (thread == null) {
            return;
        }
        String name = thread.getJavaName();
        long id = thread.getJavaThreadId();
        // Phase 10: erst über den Namen zuordnen und unnötige Samples verwerfen, BEVOR der Stack aufgelöst wird
        String group = ThreadGroups.classifyCached(name, id, de.ticksleuth.instrument.Instrumentation.serverThreadId());
        if (group != null && !StackSampler.anyAccepts(group, nativeSample)) {
            return;
        }
        RecordedStackTrace stack = event.getStackTrace();
        if (stack == null) {
            return;
        }
        FrameInfo[] resolved = resolve(stack);
        StackSampler.dispatch(name, id, resolved, resolved.length, stack.isTruncated(),
                false, event.getStartTime().toEpochMilli(), true, nativeSample, weightMs);
    }

    /**
     * Phase 10: JFR verwendet gleiche Stacks als dasselbe Objekt wieder (geprüft: 368 Samples einer Schleife → 2 Objekte) –
     * aufgelöste Frames pro Stack-Objekt merken. Wird bei vielen Einträgen geleert (JFR erzeugt pro Datenblock neue Objekte).
     */
    private static final java.util.concurrent.ConcurrentHashMap<RecordedStackTrace, FrameInfo[]> STACKS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static FrameInfo[] resolve(RecordedStackTrace stack) {
        FrameInfo[] cached = STACKS.get(stack);
        if (cached != null) {
            return cached;
        }
        List<RecordedFrame> frames = stack.getFrames();
        FrameInfo[] resolved = new FrameInfo[frames.size()];
        int n = 0;
        for (RecordedFrame f : frames) {
            if (!f.isJavaFrame()) {
                continue;
            }
            RecordedMethod m = f.getMethod();
            if (m == null || m.getType() == null) {
                continue;
            }
            resolved[n++] = FrameResolver.resolve(m.getType().getName(), m.getName(), m.getDescriptor());
        }
        FrameInfo[] out = n == resolved.length ? resolved : java.util.Arrays.copyOf(resolved, n);
        if (STACKS.size() > 20_000) {
            STACKS.clear();
        }
        STACKS.put(stack, out);
        return out;
    }

    /** Beim Ende aller Sitzungen: zwischengespeicherte JFR-Objekte freigeben. */
    static void clearCache() {
        STACKS.clear();
    }
}
