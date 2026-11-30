package de.ticksleuth.core;

/**
 * Ringpuffer für primitive int-Werte, ohne Allokationen im Hot Path.
 * <p>
 * Thread-Modell: genau EIN schreibender Thread (z. B. Server-Thread). Lesende Threads sehen
 * über das volatile {@link #count} alle Werte, die vor dem Erhöhen geschrieben wurden.
 * Werte, die während des Lesens überschrieben werden, können "zu neu" sein – für Statistiken
 * unkritisch. int-Schreibzugriffe sind in Java immer atomar (kein Zerreißen wie bei long).
 */
public final class IntRingBuffer {

    private final int[] data;
    /** Anzahl jemals geschriebener Werte; Index des nächsten Werts = count % capacity. */
    private volatile long count;

    public IntRingBuffer(int capacity) {
        this.data = new int[capacity];
    }

    /** Hängt einen Wert an (nur vom schreibenden Thread aufrufen). */
    public void add(int value) {
        long c = count;
        data[(int) (c % data.length)] = value;
        count = c + 1;
    }

    /** @return Anzahl jemals geschriebener Werte. */
    public long count() {
        return count;
    }

    /** @return Anzahl aktuell gespeicherter Werte (höchstens die Kapazität). */
    public int size() {
        return (int) Math.min(count, data.length);
    }

    public int capacity() {
        return data.length;
    }

    /**
     * @param back 0 = neuester Wert, 1 = davor, …
     * @return der Wert oder 0, wenn es ihn (noch) nicht gibt
     */
    public int get(int back) {
        long c = count;
        if (back < 0 || back >= Math.min(c, data.length)) {
            return 0;
        }
        return data[(int) ((c - 1 - back) % data.length)];
    }

    /** Mittelwert der letzten n Werte (0, wenn leer). Keine Allokation. */
    public double mean(int n) {
        int size = Math.min(n, size());
        if (size == 0) {
            return 0;
        }
        long sum = 0;
        for (int i = 0; i < size; i++) {
            sum += get(i);
        }
        return sum / (double) size;
    }

    /** Summe der letzten n Werte. Keine Allokation. */
    public long sum(int n) {
        int size = Math.min(n, size());
        long sum = 0;
        for (int i = 0; i < size; i++) {
            sum += get(i);
        }
        return sum;
    }

    /** Maximum der letzten n Werte (0, wenn leer). Keine Allokation. */
    public int max(int n) {
        int size = Math.min(n, size());
        int max = 0;
        for (int i = 0; i < size; i++) {
            max = Math.max(max, get(i));
        }
        return max;
    }

    /**
     * Kopiert die letzten n Werte in ein neues Array, älteste zuerst.
     * Für Berichte gedacht (alloziert, daher nicht pro Tick aufrufen).
     */
    public int[] copyLast(int n) {
        int size = Math.min(n, size());
        int[] out = new int[size];
        for (int i = 0; i < size; i++) {
            out[size - 1 - i] = get(i);
        }
        return out;
    }

    /** Leert den Puffer (nur vom schreibenden Thread aufrufen). */
    public void clear() {
        count = 0;
    }
}
