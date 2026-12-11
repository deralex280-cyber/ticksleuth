package de.ticksleuth.sampler;

import de.ticksleuth.attribution.ModKey;

/**
 * Aufgelöster Stack-Frame (einmal pro Klasse#Methode berechnet und gecacht).
 *
 * @param display     Anzeige "EinfacherKlassenname#methode"
 * @param className   voll qualifizierter Klassenname
 * @param ownMod      Mod der Klasse (bzw. JAVA/LIBRARY)
 * @param mixinMod    bei durch Mixin eingefügten Methoden: die Mod, die das Mixin liefert; sonst null
 * @param waitPrimitive Frame ist ein Warte-Baustein (park, yield, sleep, wait, join, waitForTasks …)
 * @param waitInfra   Frame gehört zur Warte-Infrastruktur (managedBlock, Executor) – wird bei der
 *                    Suche nach "worauf wird gewartet" übersprungen
 * @param idleMarker  normales Warten zwischen zwei Ticks bzw. Bildern (waitUntilNextTick, FPS-Limit)
 * @param taskMarker  Ausführen einer eingereihten Aufgabe (doRunTask) – ab hier ist es Arbeit
 * @param tickMarker  innerhalb von MinecraftServer#tickServer
 * @param subsystem   Vanilla-/NeoForge-Teilsystem (z. B. "Chunk-Laden/-Verwaltung") oder null
 * @param genericSubsystem true = allgemeine Auffangregel (z. B. "Kollision/Geometrie"); zählt nur,
 *                    wenn im ganzen Stack keine spezifische Regel greift
 * @param waitLabel   lesbarer Grund, falls dieser Frame der Wartende ist, oder null
 * @param passThrough durchreichende Mixin-Hülle (wrapOperation$/wrapMethod$/redirect$, MixinExtras-Brücken):
 *                    ruft meist nur den ursprünglichen Code auf. Was darunter läuft, zählt nicht als
 *                    "verursacht" von dieser Mod, sondern als "umhüllt".
 * @param levelTickHook {@code EventHooks#fireLevelTickPre/Post}: darunter laufen die LevelTickEvent-Handler
 *                    aller Mods (Phase 6: Kosten der Dimensionen ohne Spieler)
 * @param originalCall 1.0.1: MixinExtras-Brücke {@code mixinextras$bridge$…} – hier ruft eine Hülle
 *                    ({@code @WrapOperation}/{@code @WrapMethod}) über {@code Operation#call} den ursprünglichen Code
 *                    auf. Was darunter läuft, ist der umhüllte Originalcode; die Frames darüber bis zum Hüllen-Handler
 *                    (Hilfsklassen der Mod, Lambdas) sind nur Durchreiche.
 * @param synthetic   Lambda-Trampolin ({@code Klasse$$Lambda#call/run}) – der eigentliche Code steht im Frame darunter
 */
public record FrameInfo(String display, String className, ModKey ownMod, ModKey mixinMod,
                        boolean waitPrimitive, boolean waitInfra, boolean idleMarker, boolean taskMarker,
                        boolean tickMarker, String subsystem, boolean genericSubsystem, String waitLabel,
                        boolean passThrough, boolean levelTickHook, boolean originalCall, boolean synthetic) {

    /** @return die verantwortliche Mod: bei Mixin-Code die Mixin-Mod, sonst die Mod der Klasse */
    public ModKey mod() {
        return mixinMod != null ? mixinMod : ownMod;
    }

    /** @return true, wenn dieser Frame einer "echten" Mod gehört (nicht Vanilla/NeoForge/JDK/Bibliothek) */
    public boolean isModFrame() {
        return !mod().isInfrastructure();
    }

    public boolean isJava() {
        return ownMod.equals(ModKey.JAVA);
    }
}
