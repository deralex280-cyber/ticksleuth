package de.ticksleuth.monitor;

/**
 * Aktuelle Client-Leistungswerte, vom Client-Monitor einmal pro Sekunde veröffentlicht.
 * Liegt im gemeinsamen Paket (nur primitive Werte), damit /ticksleuth status im Einzelspieler
 * auch die FPS anzeigen kann, ohne dass der Server Client-Klassen lädt.
 */
public final class ClientPerformance {

    /** false auf dem Dedicated Server bzw. solange keine Welt geöffnet ist. */
    public static volatile boolean available;
    public static volatile double fps;
    public static volatile double avgFrameMs;
    public static volatile int maxFrameMs;
    public static volatile double baselineFps;
    public static volatile boolean baselineLearned;
    public static volatile boolean profiling;

    private ClientPerformance() {
    }
}
