package de.ticksleuth.core;

/**
 * Lernt eine "Normal-Basislinie" eines Messwerts (z. B. MSPT oder FPS).
 * <p>
 * Verfahren: exponentiell gleitender Mittelwert und gleitende Varianz. In der Anlaufphase
 * (weniger als {@link #window} Werte) wird der echte Mittelwert verwendet, danach reagiert die
 * Basislinie mit einer "Halbwertszeit" von etwa {@code window} Werten auf langsame Änderungen.
 * <p>
 * Der Aufrufer füttert nur Werte aus normalen Phasen (keine Lags, kein Aufwärmen), damit ein
 * Lag die Basislinie nicht verschiebt. Nur von einem Thread schreiben; Lesen von anderen Threads
 * liefert über die volatile-Felder einen konsistent genug Wert für Anzeigen.
 */
public final class Baseline {

    private final int window;
    private final int minSamples;
    private volatile double mean;
    private volatile double variance;
    private volatile long samples;

    /**
     * @param window     Anzahl Werte, über die die Basislinie hauptsächlich mittelt
     * @param minSamples ab so vielen Werten gilt die Basislinie als gelernt
     */
    public Baseline(int window, int minSamples) {
        this.window = window;
        this.minSamples = minSamples;
    }

    /** Fügt einen Wert aus einer Normalphase hinzu. */
    public void add(double value) {
        long n = samples + 1;
        double alpha = n < window ? 1.0 / n : 1.0 / window;
        double delta = value - mean;
        double newMean = mean + alpha * delta;
        variance = (1 - alpha) * (variance + alpha * delta * delta);
        mean = newMean;
        samples = n;
    }

    /** @return true, sobald genug Normal-Werte gesammelt wurden. */
    public boolean isLearned() {
        return samples >= minSamples;
    }

    public double mean() {
        return mean;
    }

    public double stdDev() {
        return Math.sqrt(Math.max(0, variance));
    }

    public long samples() {
        return samples;
    }

    public double variance() {
        return variance;
    }

    public int minSamples() {
        return minSamples;
    }

    /**
     * Stellt einen gespeicherten Zustand wieder her (siehe {@link BaselineStore}).
     *
     * @param samples Anzahl Werte; ein kleiner Wert lässt die Basislinie schneller nachlernen
     */
    public void restore(double mean, double variance, long samples) {
        this.mean = mean;
        this.variance = Math.max(0, variance);
        this.samples = Math.max(0, samples);
    }

    public void reset() {
        mean = 0;
        variance = 0;
        samples = 0;
    }
}
