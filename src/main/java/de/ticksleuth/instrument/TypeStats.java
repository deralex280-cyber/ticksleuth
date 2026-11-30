package de.ticksleuth.instrument;

/**
 * Messwerte eines Typs (EntityType, BlockEntityType, Block oder Fluid) in einem Profiling-Fenster.
 * Wird nur vom Server-Thread beschrieben; einfache Felder, keine Allokation beim Aktualisieren.
 */
public final class TypeStats {

    /** Der Typ selbst (Registry-Objekt). */
    public final Object type;
    /** Eine beispielhafte Laufzeitklasse (für die Mixin-Erkennung). */
    public final Class<?> sampleClass;
    public long totalNanos;
    public long calls;
    public long maxNanos;

    TypeStats(Object type, Class<?> sampleClass) {
        this.type = type;
        this.sampleClass = sampleClass;
    }

    void add(long nanos) {
        totalNanos += nanos;
        calls++;
        if (nanos > maxNanos) {
            maxNanos = nanos;
        }
    }
}
