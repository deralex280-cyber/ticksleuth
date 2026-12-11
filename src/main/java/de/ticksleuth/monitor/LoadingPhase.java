package de.ticksleuth.monitor;

import de.ticksleuth.TickSleuth;

/**
 * Ladephase nach dem Weltbeitritt (1.0.1).
 * <p>
 * In den ersten Minuten nach dem Betreten einer Welt baut das Spiel Chunks, Rezepte, Kreativ-Tabs, Suchbäume und Caches
 * auf. Ticks und Bilder von 50–300 ms sind dann normal und sagen nichts über einzelne Mods – im Spielerbericht stammten die
 * meisten großen Zahlen aus dieser Phase. Die Aufwärmzeit (warmupSeconds) allein reicht nicht: Große Modpacks laden oft
 * deutlich länger.
 * <p>
 * Regel: Die Phase beginnt beim Serverstart bzw. Weltbeitritt und endet, sobald nach der Aufwärmzeit {@value #CALM_SECONDS}
 * ruhige Sekunden am Stück vergangen sind (keine Spitze, keine lange GC-Pause, nicht unter halber Ziel-TPS bzw. 5 FPS) –
 * spätestens nach {@value #MAX_SECONDS} s. Analysen, die in dieser Phase beginnen, werden als Ladephase gekennzeichnet:
 * Werte und Mods werden angezeigt, aber nicht bewertet (keine Ampel, keine Hauptursache, kein Gesundheitswert). Höchstens
 * eine automatische Analyse je Phase; Basislinie und Normal-Stichproben lernen in der Phase nichts.
 * <p>
 * Je eine Instanz für Server ({@link #SERVER}, Server-Thread) und Client ({@link #CLIENT}, Render-Thread); jede wird nur
 * von ihrem Thread verändert.
 */
public final class LoadingPhase {

    public static final LoadingPhase SERVER = new LoadingPhase("Server");
    public static final LoadingPhase CLIENT = new LoadingPhase("Client");

    /** Ruhige Sekunden am Stück, nach denen die Ladephase endet. */
    public static final int CALM_SECONDS = 20;
    /** Längste Ladephase in Sekunden. */
    public static final int MAX_SECONDS = 300;
    private static final long SECOND_NANOS = 1_000_000_000L;

    private final String side;
    private volatile boolean active;
    private long beganNanos;
    private int calmStreak;
    private boolean autoAnalysed;

    private LoadingPhase(String side) {
        this.side = side;
    }

    /** Welt betreten bzw. Server gestartet: Ladephase beginnt (neu). */
    public void begin(long now) {
        active = true;
        beganNanos = now;
        calmStreak = 0;
        autoAnalysed = false;
    }

    /** Welt verlassen / Server beendet. */
    public void reset() {
        active = false;
        calmStreak = 0;
        autoAnalysed = false;
    }

    /**
     * Eine abgeschlossene Sekunde.
     *
     * @param calm       true = ruhige Sekunde, false = Spitze/Einbruch, null = nicht beurteilbar (Menü offen, Spiel im
     *                   Hintergrund) – zählt nur für die Höchstdauer
     * @param minSeconds frühestes Ende (Aufwärmzeit)
     * @return true, wenn die Ladephase mit dieser Sekunde endet
     */
    public boolean onSecond(long now, Boolean calm, int minSeconds) {
        if (!active) {
            return false;
        }
        if (calm != null) {
            calmStreak = calm ? calmStreak + 1 : 0;
        }
        long secs = (now - beganNanos) / SECOND_NANOS;
        boolean done = secs >= MAX_SECONDS || (secs >= minSeconds && calmStreak >= CALM_SECONDS);
        if (done) {
            active = false;
            TickSleuth.LOGGER.info("[TickSleuth] {}: loading phase after joining the world ended after {} s{}.", side, secs,
                    secs >= MAX_SECONDS ? " (time limit)" : "");
        }
        return done;
    }

    /** @return true während der Ladephase */
    public boolean active() {
        return active;
    }

    /** @return Sekunden seit Beginn der Ladephase oder -1 außerhalb */
    public int seconds(long now) {
        return active ? (int) Math.max(0, (now - beganNanos) / SECOND_NANOS) : -1;
    }

    /** @return true, wenn in dieser Phase schon eine automatische Analyse lief */
    public boolean autoAnalysed() {
        return autoAnalysed;
    }

    /** Merkt, dass eine automatische Analyse in dieser Phase gestartet wurde. */
    public void markAutoAnalysed() {
        autoAnalysed = true;
    }
}
