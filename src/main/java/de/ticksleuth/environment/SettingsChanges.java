package de.ticksleuth.environment;

import de.ticksleuth.i18n.Txt;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Phase 9b: Merkt sich Änderungen leistungsrelevanter Einstellungen während des Spiels (Sichtweite, Simulationsweite,
 * Grafikmodus, Partikel, Objektweite, Shader). Hintergrund: Im Modpack-Test brach die Leistung 4 s nach dem Erhöhen der
 * Sichtweite von 12 auf 42 ein; die Analyse prüfte die Einstellungen aber erst am Ende – da war schon zurückgestellt.
 * <p>
 * Geschrieben wird selten (nur bei einer echten Änderung, höchstens einmal pro Sekunde und Wert), daher genügt ein
 * synchronisierter kleiner Puffer. Nur einfache Werte – der Server lädt hierüber keine Client-Klassen.
 */
public final class SettingsChanges {

    /** Seite, auf der die Einstellung gilt. */
    public enum Side { SERVER, CLIENT }

    /**
     * Eine Änderung.
     *
     * @param epochMillis Zeitpunkt (Wanduhr), vergleichbar mit {@code LagEvent.start()}
     * @param key         technischer Schlüssel, z. B. "renderDistance"
     * @param label       Name, z. B. "Sichtweite" (Text erst bei der Anzeige übersetzt)
     * @param from        alter Wert als Text
     * @param to          neuer Wert als Text (gleiche Werte ergeben gleiche {@link Txt} – Vergleich mit equals möglich)
     * @param heavier     true, wenn die Änderung mehr Last erzeugt (höhere Weite, schönere Grafik, Shader an …)
     * @param factor      grobe Laständerung (z. B. Fläche (2·42+1)² / (2·12+1)²), 0 = unbekannt
     */
    public record Change(long epochMillis, Side side, String key, Txt label, Txt from, Txt to, boolean heavier,
                         double factor) {
    }

    private static final int CAPACITY = 64;
    private static final ArrayDeque<Change> CHANGES = new ArrayDeque<>();

    private SettingsChanges() {
    }

    /** Neue Änderung merken (beliebiger Thread). */
    public static void record(Side side, String key, Txt label, Txt from, Txt to, boolean heavier, double factor) {
        synchronized (CHANGES) {
            if (CHANGES.size() >= CAPACITY) {
                CHANGES.removeFirst();
            }
            CHANGES.addLast(new Change(System.currentTimeMillis(), side, key, label, from, to, heavier, factor));
        }
    }

    /** Änderungen einer Seite im Zeitraum [fromMillis, toMillis], älteste zuerst. */
    public static List<Change> between(Side side, long fromMillis, long toMillis) {
        List<Change> out = new ArrayList<>();
        synchronized (CHANGES) {
            for (Change c : CHANGES) {
                if (c.side() == side && c.epochMillis() >= fromMillis && c.epochMillis() <= toMillis) {
                    out.add(c);
                }
            }
        }
        return out;
    }

    /** Weite in Chunks als Text ("8 Chunks"). */
    public static Txt chunks(int value) {
        return Txt.of("ticksleuth.settings.chunks", value);
    }

    /** Fläche eines quadratischen Chunk-Bereichs mit Radius r (für den Lastfaktor einer Weite). */
    public static double areaFactor(int fromRadius, int toRadius) {
        double a = (2.0 * fromRadius + 1) * (2.0 * fromRadius + 1);
        double b = (2.0 * toRadius + 1) * (2.0 * toRadius + 1);
        return a > 0 ? b / a : 0;
    }

    // ------------------------------------------------------------------ Server (Server-Thread, 1×/s)

    private static int lastView = -1;
    private static int lastSim = -1;

    /** Beim Serverstart: Ausgangswerte vergessen (die erste Beobachtung ist keine Änderung). */
    public static void resetServer() {
        lastView = -1;
        lastSim = -1;
    }

    /** Liest Sicht- und Simulationsweite des Servers (zwei int-Felder, keine Allokation ohne Änderung). */
    public static void pollServer(net.minecraft.server.MinecraftServer server) {
        var players = server.getPlayerList();
        int view = players.getViewDistance();
        int sim = players.getSimulationDistance();
        // Phase 10: Der integrierte Server setzt die Weiten erst beim ersten Tick mit Spieler – vorher steht dort 0
        // (Vanilla-Log "Changing simulation distance to 8, from 0"). Das ist kein Erhöhen, nur der Ausgangswert.
        if (view <= 0 || sim <= 0) {
            return;
        }
        if (lastView > 0 && view != lastView) {
            record(Side.SERVER, "viewDistance", Txt.of("ticksleuth.settings.server_view_distance"), chunks(lastView), chunks(view), view > lastView,
                    areaFactor(lastView, view));
        }
        if (lastSim > 0 && sim != lastSim) {
            record(Side.SERVER, "simulationDistance", Txt.of("ticksleuth.mc.simulation_distance"), chunks(lastSim), chunks(sim), sim > lastSim,
                    areaFactor(lastSim, sim));
        }
        lastView = view;
        lastSim = sim;
    }
}
