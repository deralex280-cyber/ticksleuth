package de.ticksleuth.sampler;

import de.ticksleuth.attribution.ModKey;

import java.util.List;

/**
 * Welche Mod ist für ein Sample verantwortlich? Gemeinsam für Arbeits-Samples, Wartegründe und die Worldgen-Sonde.
 * <p>
 * Grundregel (seit Phase 5): vom Blatt aus die innerste "echte" Mod. Durchreichende Mixin-Hüllen
 * ({@code wrapOperation$/wrapMethod$/redirect$}) zählen nur, wenn sie selbst gerade arbeiten; was sie umschließen, geht an
 * die nächste Mod bzw. das Vanilla-Teilsystem, die Hüllen-Mod bekommt "umhüllt".
 * <p>
 * <b>1.0.1 – Hüllen mit Hilfsklassen.</b> Viele Hüllen rufen den Originalcode nicht im Handler selbst auf, sondern über eigene
 * Klassen: {@code Screen#wrapMethod$…smoothgui → SmoothGui#wrap → Lambda → Operation#call → mixinextras$bridge$… →
 * Bildschirm-Rendern}. Die Hilfsklasse war bisher die innerste Mod und bekam das ganze umhüllte Rendern als "verursacht"
 * (Rückmeldung eines Nutzers: Create: Apparel "umhüllt das ganze Welt-Rendern", TaCZ "jedes Entity-Rendern"; im Test-Modpack
 * SmoothGui und ImmediatelyFast). Jetzt: Liegt zwischen dem Blatt und einer Mod-Frame eine MixinExtras-Brücke
 * ({@link FrameInfo#originalCall()}), ist alles über der Brücke bis einschließlich des nächsten Hüllen-Handlers Durchreiche –
 * auch Hilfsklassen und Lambdas. Arbeitet die Hilfsklasse selbst (Blatt in ihrem Code oder Aufrufe, die nicht über die Brücke
 * laufen), bleibt sie Verursacher.
 */
final class Culprits {

    /** Kein Verursacher unter den Mods. */
    static final int NONE = -1;

    private Culprits() {
    }

    /**
     * Sucht vom Blatt aus (Index {@code from}) bis vor Index {@code to} die verantwortliche Mod-Frame.
     *
     * @param selfIdx  Frame, der gerade selbst arbeitet (-1 bei Wartenden): eine Mod dort ist immer Verursacher
     * @param wrappers wenn nicht null: bekommt die Mods übersprungener Hüllen (Reihenfolge vom Blatt aus, ohne Duplikate)
     * @return Index der Verursacher-Frame oder {@link #NONE}
     */
    static int culprit(FrameInfo[] frames, int from, int to, int selfIdx, List<ModKey> wrappers) {
        int mark = wrappers != null ? wrappers.size() : 0;
        int open = 0;            // Brücke gesehen, zugehöriger Hüllen-Handler noch nicht
        boolean skippedInOpen = false;
        for (int i = from; i < to; i++) {
            FrameInfo f = frames[i];
            if (f.originalCall()) {
                open++; // ab hier rootwärts: Durchreiche der Hülle, bis ihr Handler kommt
                continue;
            }
            if (!f.isModFrame()) {
                continue;
            }
            if (i > selfIdx && (f.passThrough() || open > 0)) {
                if (!f.passThrough()) {
                    skippedInOpen = true;
                }
                if (!f.synthetic()) {
                    addOnce(wrappers, f.mod());
                }
                if (f.passThrough() && open > 0) {
                    open--;
                }
                continue;
            }
            return i;
        }
        if (open > 0 && skippedInOpen) {
            // Brücke ohne Handler darüber (z. B. eine gespeicherte Operation, die eine Mod später selbst aufruft): dann ruft
            // diese Mod den Code bewusst auf – wie vor 1.0.1 werten
            if (wrappers != null) {
                while (wrappers.size() > mark) {
                    wrappers.remove(wrappers.size() - 1);
                }
            }
            return plain(frames, from, to, selfIdx, wrappers);
        }
        return NONE;
    }

    /** Regel vor 1.0.1: nur die Hüllen-Handler selbst sind Durchreiche. */
    private static int plain(FrameInfo[] frames, int from, int to, int selfIdx, List<ModKey> wrappers) {
        for (int i = from; i < to; i++) {
            FrameInfo f = frames[i];
            if (!f.isModFrame()) {
                continue;
            }
            if (f.passThrough() && i > selfIdx) {
                addOnce(wrappers, f.mod());
                continue;
            }
            return i;
        }
        return NONE;
    }

    private static void addOnce(List<ModKey> list, ModKey mod) {
        if (list != null && !list.contains(mod)) {
            list.add(mod);
        }
    }

    /**
     * Eigene Zeit: erster Frame vom Blatt aus, der weder JDK noch Bibliothek ist (deren Zeit zählt zum Aufrufer).
     */
    static int selfIndex(FrameInfo[] frames, int count) {
        int i = 0;
        while (i < count - 1 && (frames[i].mod().equals(ModKey.JAVA) || frames[i].mod().equals(ModKey.LIBRARY))) {
            i++;
        }
        return i;
    }

    /** Index des wartenden Frames (erster, der weder JDK noch Warte-Infrastruktur ist) oder -1. */
    static int waiterIndex(FrameInfo[] frames, int count) {
        for (int i = 0; i < count; i++) {
            FrameInfo f = frames[i];
            if (!f.isJava() && !f.waitInfra()) {
                return i;
            }
        }
        return -1;
    }
}
