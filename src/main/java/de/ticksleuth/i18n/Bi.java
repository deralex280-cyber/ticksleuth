package de.ticksleuth.i18n;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Ein Ergebnis in allen Sprachen von TickSleuth (z. B. die Bewertung einer Analyse: Titel, Erklärungen und Empfehlungen sind
 * fertige Sätze). Wird einmal pro verfügbarer Sprache ({@link Lang#available()}) erzeugt; {@link #get()} liefert die Fassung der
 * aktuellen Thread-Sprache, fehlt sie, die englische.
 */
public final class Bi<V> {

    private final Map<Lang, V> values;

    private Bi(Map<Lang, V> values) {
        this.values = values;
    }

    /** Erzeugt den Wert einmal je Sprache. */
    public static <V> Bi<V> of(Supplier<V> producer) {
        Map<Lang, V> m = new LinkedHashMap<>();
        for (Lang l : Lang.available()) {
            m.put(l, L.in(l, producer));
        }
        return new Bi<>(m);
    }

    /** Derselbe Wert für alle Sprachen (sprachunabhängig oder nur in einer Sprache vorhanden, z. B. aus einem alten Bericht). */
    public static <V> Bi<V> same(V value) {
        Map<Lang, V> m = new LinkedHashMap<>();
        m.put(Lang.EN, value);
        return new Bi<>(m);
    }

    public V get() {
        return get(L.lang());
    }

    public V get(Lang lang) {
        V v = values.get(lang);
        return v != null ? v : values.get(Lang.EN);
    }

    /** Englische Fassung (z. B. für das Log). */
    public V en() {
        return values.get(Lang.EN);
    }
}
