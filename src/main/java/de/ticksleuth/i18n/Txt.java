package de.ticksleuth.i18n;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Ein Text, der erst bei der Anzeige übersetzt wird (Schlüssel + Argumente). Für Werte, die einmal berechnet und dann
 * Spielern mit verschiedenen Sprachen gezeigt werden (Auslöser einer Analyse, Wartegründe, Umgebungshinweise …).
 * {@link #toString()} übersetzt in die Sprache des aktuellen Threads – Verketten mit {@code +} funktioniert also.
 * <p>
 * Besondere Schlüssel (mit "@"): wörtlicher Text, Anzeigenamen interner Kennungen ({@link Labels}) und Listen.
 *
 * @param key  Übersetzungsschlüssel oder ein besonderer Schlüssel ("@literal", "@subsystem", "@wait", "@bucket", "@group", "@join")
 * @param args Argumente (dürfen selbst {@link Txt} oder {@link Localized} sein)
 */
public record Txt(String key, List<Object> args) implements Localized {

    public static Txt of(String key, Object... args) {
        return new Txt(key, args.length == 0 ? List.of() : Collections.unmodifiableList(new ArrayList<>(Arrays.asList(args))));
    }

    /** Unübersetzter Text (Namen, Koordinaten, schon fertige Sätze). */
    public static Txt literal(String text) {
        return new Txt("@literal", Collections.singletonList(text == null ? "" : text));
    }

    /** Vanilla-Teilsystem (Kennung wie "pathfinding"). */
    public static Txt subsystem(String id) {
        return new Txt("@subsystem", Collections.singletonList(id));
    }

    /** Wartegrund (Kennung wie "chunk_load" oder "in Klasse#methode"). */
    public static Txt wait(String id) {
        return new Txt("@wait", Collections.singletonList(id));
    }

    /** Verursacher-Topf des Samplers ("Vanilla: pathfinding" …). */
    public static Txt bucket(String id) {
        return new Txt("@bucket", Collections.singletonList(id));
    }

    /** Mod-Name aus einem Sampler-Topf (Anzeige über {@link Labels#modName}). */
    public static Txt modName(String name) {
        return new Txt("@modname", Collections.singletonList(name));
    }

    /** Thread-Gruppe ("Server thread" …). */
    public static Txt group(String id) {
        return new Txt("@group", Collections.singletonList(id));
    }

    /** Liste, deren Teile einzeln übersetzt und mit {@code separator} verbunden werden. */
    public static Txt join(String separator, List<?> parts) {
        List<Object> a = new ArrayList<>(parts.size() + 1);
        a.add(separator);
        a.addAll(parts);
        return new Txt("@join", Collections.unmodifiableList(a));
    }

    /** @return der Text in der aktuellen Sprache */
    public String get() {
        if (key == null) {
            return args.isEmpty() ? "" : String.valueOf(args.get(0));
        }
        if (key.startsWith("@")) {
            Object first = args.isEmpty() ? "" : args.get(0);
            String a0 = first == null ? "" : String.valueOf(first);
            return switch (key) {
                case "@literal" -> a0;
                case "@subsystem" -> Labels.subsystem(a0);
                case "@wait" -> Labels.waitReason(a0);
                case "@bucket" -> Labels.bucket(a0);
                case "@modname" -> Labels.modName(a0);
                case "@group" -> Labels.threadGroup(a0);
                case "@join" -> {
                    StringBuilder sb = new StringBuilder();
                    for (int i = 1; i < args.size(); i++) {
                        if (i > 1) {
                            sb.append(a0);
                        }
                        Object o = args.get(i);
                        sb.append(o instanceof Localized l ? l.localized() : String.valueOf(o));
                    }
                    yield sb.toString();
                }
                default -> key;
            };
        }
        return L.tr(key, args.toArray());
    }

    /** @return der Text in einer bestimmten Sprache */
    public String get(Lang lang) {
        return L.in(lang, this::get);
    }

    @Override
    public String localized() {
        return get();
    }

    @Override
    public String toString() {
        return get();
    }
}
