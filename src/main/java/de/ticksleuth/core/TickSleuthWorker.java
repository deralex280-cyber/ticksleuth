package de.ticksleuth.core;

import de.ticksleuth.TickSleuth;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * Eigener Hintergrund-Thread für alles, was nicht auf dem Server-/Render-Thread laufen soll
 * (Umgebungserkennung, später Auswertung und Export). So erzeugt TickSleuth selbst keinen Lag.
 * <p>
 * Ein einzelner Daemon-Thread mit niedriger Priorität: Aufgaben laufen nacheinander, und der
 * Thread verhindert nie das Beenden der JVM.
 */
public final class TickSleuthWorker {

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "TickSleuth-Worker");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.setUncaughtExceptionHandler((t, e) -> TickSleuth.LOGGER.error("[TickSleuth] Error in the background thread", e));
        return thread;
    });

    private TickSleuthWorker() {
    }

    /**
     * Führt eine Aufgabe im Hintergrund aus. Fehler werden geloggt und nie an den Aufrufer
     * weitergereicht, damit ein Fehler in TickSleuth nie das Spiel beeinträchtigt.
     */
    public static Future<?> submit(String taskName, Runnable task) {
        return EXECUTOR.submit(() -> {
            try {
                task.run();
            } catch (Throwable t) {
                TickSleuth.LOGGER.error("[TickSleuth] Hintergrundaufgabe '{}' fehlgeschlagen", taskName, t);
            }
        });
    }
}
