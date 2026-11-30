package de.ticksleuth.gui;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import de.ticksleuth.analysis.Assessment;

import java.util.List;

/**
 * Phase 9: Baukasten für eine Seite des TickSleuth-Fensters. Eine Seite ist eine Liste einfacher Blöcke (Überschrift, Text,
 * Schlüssel/Wert, Knöpfe, Tabelle, Diagramm, Einstellung, Problem) als JSON. Der Server baut so seine Seiten und schickt
 * sie über das optionale Paket; der Client baut seine eigenen (FPS, Render-Kosten) genauso. Gezeichnet wird alles vom
 * selben Client-Code – so sehen Einzelspieler und Server gleich aus, und der Server lädt nie Client-Klassen.
 * <p>
 * Kurzschlüssel halten die Pakete klein: t = Typ, x = Text, c = Farbe (0xRRGGBB).
 */
public final class View {

    public static final int WHITE = 0xFFFFFF;
    public static final int GRAY = 0xAAAAAA;
    public static final int GREEN = 0x55FF55;
    public static final int YELLOW = 0xFFFF55;
    public static final int GOLD = 0xFFAA00;
    public static final int RED = 0xFF5555;
    public static final int AQUA = 0x55FFFF;

    private final JsonObject root = new JsonObject();
    private final JsonArray blocks = new JsonArray();

    public View(String tab, String title) {
        root.addProperty("tab", tab);
        root.addProperty("title", title);
        root.add("blocks", blocks);
    }

    /** Server schlägt vor, wie oft der Client die Seite neu anfragt (Sekunden, 0 = nur beim Öffnen/Klicken). */
    public View refresh(int seconds) {
        root.addProperty("refresh", seconds);
        return this;
    }

    public View flag(String key, boolean value) {
        root.addProperty(key, value);
        return this;
    }

    public View h(String text) {
        return h(text, AQUA);
    }

    public View h(String text, int color) {
        JsonObject b = block("h");
        b.addProperty("x", text);
        b.addProperty("c", color);
        return this;
    }

    public View p(String text) {
        return p(text, WHITE);
    }

    public View note(String text) {
        return p(text, GRAY);
    }

    public View p(String text, int color) {
        if (text == null || text.isBlank()) {
            return this;
        }
        JsonObject b = block("p");
        b.addProperty("x", text);
        b.addProperty("c", color);
        return this;
    }

    /** Aufzählungspunkt (eingerückt). */
    public View bullet(String text, int color) {
        JsonObject b = block("p");
        b.addProperty("x", "• " + text);
        b.addProperty("c", color);
        b.addProperty("i", 8);
        return this;
    }

    /** Schlüssel/Wert-Zeilen: {Schlüssel, Wert} oder {Schlüssel, Wert, Farbe als Text}. */
    public View kv(List<String[]> rows) {
        JsonObject b = block("kv");
        JsonArray r = new JsonArray();
        for (String[] row : rows) {
            JsonArray a = new JsonArray();
            for (String s : row) {
                a.add(s);
            }
            r.add(a);
        }
        b.add("r", r);
        return this;
    }

    public View buttons(JsonObject... items) {
        JsonObject b = block("btn");
        JsonArray a = new JsonArray();
        for (JsonObject o : items) {
            if (o != null) {
                a.add(o);
            }
        }
        if (a.isEmpty()) {
            blocks.remove(blocks.size() - 1);
            return this;
        }
        b.add("b", a);
        return this;
    }

    public View sep() {
        block("sep");
        return this;
    }

    public View add(JsonObject block) {
        blocks.add(block);
        return this;
    }

    public JsonObject build() {
        return root;
    }

    private JsonObject block(String type) {
        JsonObject b = new JsonObject();
        b.addProperty("t", type);
        blocks.add(b);
        return b;
    }

    // ------------------------------------------------------------------ Knöpfe

    /** Knopf, der einen Befehl ausführt (ohne "/"; Rechte prüft der Server wie bei jedem Befehl). */
    public static JsonObject cmd(String label, String command) {
        JsonObject o = new JsonObject();
        o.addProperty("l", label);
        o.addProperty("cmd", command);
        return o;
    }

    /** Knopf, der eine andere Seite öffnet (z. B. Mod-Details). */
    public static JsonObject open(String label, String tab, String arg) {
        JsonObject o = new JsonObject();
        o.addProperty("l", label);
        o.addProperty("open", tab);
        if (arg != null) {
            o.addProperty("arg", arg);
        }
        return o;
    }

    /** Knopf für eine Client-Aktion (z. B. "highlight", "back", "clientAnalysis", "compareSel"). */
    public static JsonObject act(String label, String action, String arg) {
        JsonObject o = new JsonObject();
        o.addProperty("l", label);
        o.addProperty("act", action);
        if (arg != null) {
            o.addProperty("arg", arg);
        }
        return o;
    }

    /** [Hervorheben]: Markierung nur im eigenen Client (Partikel an dieser Stelle). */
    public static JsonObject highlight(String dimension, int x, int y, int z) {
        return act(de.ticksleuth.i18n.L.tr("ticksleuth.gui.btn.highlight"), "highlight", dimension + " " + x + " " + y + " " + z);
    }

    /** [Hinteleportieren] – nur in Seiten für Admins verwenden. */
    public static JsonObject teleport(String dimension, int x, int y, int z) {
        return cmd(de.ticksleuth.i18n.L.tr("ticksleuth.gui.btn.teleport"), "execute in " + dimension + " run tp @s " + x + " " + (y + 1) + " " + z);
    }

    public static JsonObject tooltip(JsonObject button, String text) {
        button.addProperty("tip", text);
        return button;
    }

    // ------------------------------------------------------------------ Tabellen

    /** Tabelle: Spalten mit Name, Gewicht (Breite), Priorität (niedrig = wird bei schmalem Fenster zuerst ausgeblendet). */
    public static final class Table {
        private final JsonObject b = new JsonObject();
        private final JsonArray cols = new JsonArray();
        private final JsonArray rows = new JsonArray();

        public Table(String id) {
            b.addProperty("t", "table");
            b.addProperty("id", id);
            b.add("cols", cols);
            b.add("rows", rows);
        }

        /** @param numeric true = rechtsbündig und numerisch sortieren */
        public Table col(String name, int weight, int priority, boolean numeric) {
            JsonObject c = new JsonObject();
            c.addProperty("n", name);
            c.addProperty("w", weight);
            c.addProperty("p", priority);
            c.addProperty("num", numeric);
            cols.add(c);
            return this;
        }

        public Table search(boolean on) {
            b.addProperty("search", on);
            return this;
        }

        public Table sort(int column, boolean descending) {
            b.addProperty("sort", column);
            b.addProperty("desc", descending);
            return this;
        }

        /**
         * @param cells   angezeigte Texte
         * @param sortKey Sortierwerte (Zahlen als Text; null = Anzeigetext)
         * @param color   Farbe der Zeile
         * @param open    Klick öffnet {tab, arg} oder null
         * @param tip     Tooltip oder null
         */
        public Table row(List<String> cells, List<String> sortKey, int color, String[] open, String tip) {
            JsonObject r = new JsonObject();
            JsonArray c = new JsonArray();
            cells.forEach(c::add);
            r.add("c", c);
            if (sortKey != null) {
                JsonArray s = new JsonArray();
                sortKey.forEach(s::add);
                r.add("s", s);
            }
            r.addProperty("col", color);
            if (open != null) {
                r.addProperty("open", open[0]);
                r.addProperty("arg", open[1]);
            }
            if (tip != null) {
                r.addProperty("tip", tip);
            }
            rows.add(r);
            return this;
        }

        /** Knöpfe am Zeilenende (z. B. Vorher/Nachher im Vergleich). */
        public Table rowButtons(JsonObject... items) {
            if (rows.isEmpty()) {
                return this;
            }
            JsonArray a = new JsonArray();
            for (JsonObject o : items) {
                a.add(o);
            }
            rows.get(rows.size() - 1).getAsJsonObject().add("b", a);
            return this;
        }

        public int size() {
            return rows.size();
        }

        public JsonObject build() {
            return b;
        }
    }

    // ------------------------------------------------------------------ Diagramm

    /**
     * Balkendiagramm pro Sekunde (älteste zuerst).
     *
     * @param values    Werte
     * @param unit      Einheit ("ms", "FPS")
     * @param limit     Referenzlinie (z. B. 50 ms) oder 0
     * @param higherIsBetter true für FPS (Farben umgekehrt)
     * @param marks     Markierungen: {Startindex, Länge, Farbe, Text}
     */
    public static JsonObject graph(String title, int[] values, String unit, double limit, boolean higherIsBetter, double warn,
                                   double bad, List<Object[]> marks) {
        JsonObject g = new JsonObject();
        g.addProperty("t", "graph");
        g.addProperty("x", title);
        JsonArray v = new JsonArray();
        for (int i : values) {
            v.add(i);
        }
        g.add("v", v);
        g.addProperty("unit", unit);
        g.addProperty("limit", limit);
        g.addProperty("hib", higherIsBetter);
        g.addProperty("warn", warn);
        g.addProperty("bad", bad);
        JsonArray m = new JsonArray();
        for (Object[] mk : marks) {
            JsonObject o = new JsonObject();
            o.addProperty("i", ((Number) mk[0]).intValue());
            o.addProperty("w", ((Number) mk[1]).intValue());
            o.addProperty("c", ((Number) mk[2]).intValue());
            o.addProperty("l", (String) mk[3]);
            m.add(o);
        }
        g.add("m", m);
        return g;
    }

    // ------------------------------------------------------------------ Einstellungen

    /**
     * Eine Einstellung.
     *
     * @param scope "server" (Paket an den Server, nur Admins) oder "client" (lokale Client-Config)
     * @param type  "bool", "int", "double" oder "enum"
     * @param step  Schrittweite für [−]/[+]
     * @param options bei "enum": mögliche Werte; bei bool/int/double null
     * @param labels  bei "enum": Anzeigenamen der Werte
     */
    public static JsonObject setting(String scope, String key, String label, String type, String value, double min, double max,
                                     double step, List<String> options, List<String> labels, String help) {
        JsonObject s = new JsonObject();
        s.addProperty("t", "set");
        s.addProperty("scope", scope);
        s.addProperty("k", key);
        s.addProperty("x", label);
        s.addProperty("type", type);
        s.addProperty("v", value);
        s.addProperty("min", min);
        s.addProperty("max", max);
        s.addProperty("step", step);
        if (options != null) {
            JsonArray o = new JsonArray();
            options.forEach(o::add);
            s.add("opts", o);
            JsonArray l = new JsonArray();
            (labels != null ? labels : options).forEach(l::add);
            s.add("labels", l);
        }
        if (help != null) {
            s.addProperty("help", help);
        }
        return s;
    }

    // ------------------------------------------------------------------ Probleme

    public static int lightColor(Assessment.Light l) {
        return switch (l) {
            case CRITICAL -> RED;
            case WARN -> GOLD;
            case OK -> GREEN;
        };
    }

    /**
     * Ein Problem mit WAS / WER / WO / WAS TUN.
     *
     * @param admin true = [Hinteleportieren] anbieten
     */
    public View problem(Assessment.Problem p, int n, boolean admin, String percentText) {
        JsonObject b = block("prob");
        b.addProperty("n", n);
        b.addProperty("light", p.light().displayName());
        b.addProperty("c", lightColor(p.light()));
        b.addProperty("title", p.title() + (percentText != null ? " (" + percentText + ")" : ""));
        b.addProperty("what", p.what());
        if (p.who() != null) {
            b.addProperty("who", p.who());
        }
        b.addProperty("conf", p.confidence().displayName() + " – " + p.confidence().explanation());
        boolean where = p.dimension() != null && (p.x() != 0 || p.z() != 0);
        if (where) {
            b.addProperty("where", p.x() + " " + p.y() + " " + p.z() + (p.dimension().equals("minecraft:overworld") ? ""
                    : " " + de.ticksleuth.i18n.L.tr("ticksleuth.gui.in_dim", p.dimension())));
        }
        JsonArray acts = new JsonArray();
        p.actions().forEach(acts::add);
        b.add("acts", acts);
        if (p.removalWarning() != null) {
            b.addProperty("warn", p.removalWarning());
        }
        if (!"TickSleuth".equals(p.source())) {
            b.addProperty("src", p.source());
        }
        JsonArray btn = new JsonArray();
        if (where) {
            if (admin) {
                btn.add(teleport(p.dimension(), p.x(), p.y(), p.z()));
            }
            btn.add(highlight(p.dimension(), p.x(), p.y(), p.z()));
        }
        b.add("b", btn);
        return this;
    }
}
