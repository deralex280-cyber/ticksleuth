package de.ticksleuth.report;

import de.ticksleuth.i18n.L;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Vergleich zweier gespeicherter Berichte (Phase 8): Gesundheitswert, MSPT (normal und im Fenster), Änderungen
 * pro Mod und pro Hotspot, hinzugefügte/entfernte/aktualisierte Mods – und Warnungen, wenn die Berichte nicht
 * fair vergleichbar sind (andere Position der Spieler, andere Chunk-/Spielerzahl, Weltgenerierung nur in einem,
 * Lag gegen Normal-Stichprobe). Arbeitet nur auf den JSON-Dateien (Worker-Thread).
 */
public final class ReportCompare {

    private ReportCompare() {
    }

    /**
     * @param before älterer Bericht ("vorher")
     * @param after  neuerer Bericht ("nachher")
     */
    public static JsonObject compare(Path beforeFile, JsonObject before, Path afterFile, JsonObject after) {
        JsonObject out = new JsonObject();
        out.addProperty("language", L.lang().code());
        JsonObject a = summary(beforeFile, before);
        JsonObject b = summary(afterFile, after);
        out.add("a", a);
        out.add("b", b);
        out.add("warnings", warnings(a, b, before, after));
        out.add("mods", modChanges(before, after));
        out.add("hotspots", hotspotChanges(before, after));
        installedChanges(before, after, out);
        out.addProperty("verdict", verdict(a, b));
        return out;
    }

    // ------------------------------------------------------------------ Zusammenfassung

    private static JsonObject summary(Path file, JsonObject r) {
        JsonObject s = new JsonObject();
        JsonObject ev = obj(r, "event");
        JsonObject prof = obj(r, "profile");
        JsonObject as = obj(r, "assessment");
        JsonObject world = prof != null ? obj(prof, "world") : null;
        String name = file.getFileName().toString();
        s.addProperty("file", name.substring(0, name.length() - 5));
        s.addProperty("start", str(ev, "start"));
        String kind = str(ev, "kind");
        if (kind == null) {
            kind = prof != null ? str(prof, "kind") : null;
        }
        if (name.startsWith("normal_")) {
            kind = "NORMAL_SAMPLE";
        }
        s.addProperty("kind", kind);
        s.addProperty("kindName", kindName(kind));
        s.addProperty("side", str(ev, "side"));
        s.addProperty("durationSeconds", num(ev, "durationSeconds"));
        s.addProperty("avgMspt", num(ev, "avgMspt"));
        s.addProperty("baselineMspt", num(ev, "baselineMspt"));
        s.addProperty("maxTickMs", num(ev, "maxTickMs"));
        s.addProperty("minTps", num(ev, "minTps"));
        s.addProperty("avgFps", num(ev, "avgFps"));
        s.addProperty("baselineFps", num(ev, "baselineFps"));
        s.addProperty("typeName", str(ev, "typeName"));
        s.addProperty("ticksleuthVersion", version(r));
        if (ev != null && ev.has("loadingPhaseSeconds")) {
            s.addProperty("loadingPhaseSeconds", num(ev, "loadingPhaseSeconds"));
        }
        if (as != null && as.has("health")) {
            if (as.get("health").getAsInt() >= 0) { // -1 = nicht bewertet (Ladephase)
                s.addProperty("health", as.get("health").getAsInt());
            }
            s.add("healthNotes", as.get("healthNotes"));
            JsonArray types = new JsonArray();
            for (JsonElement e : arr(as, "lagTypes")) {
                JsonObject l = e.getAsJsonObject();
                types.add(str(l, "type").equals("SPIKE") ? lagTypeName(l) + " (" + str(l, "reason") + ")"
                        : lagTypeName(l) + " " + L.pct(num(l, "share")));
            }
            s.add("lagTypes", types);
        }
        int loaded = 0;
        int ticking = 0;
        int entities = 0;
        if (world != null) {
            for (JsonElement e : arr(world, "dimensions")) {
                JsonObject d = e.getAsJsonObject();
                loaded += (int) num(d, "loadedChunks");
                ticking += (int) num(d, "tickingChunks");
                entities += (int) num(d, "entities");
            }
            s.add("players", world.has("players") ? world.get("players") : new JsonArray());
            s.addProperty("hasWorld", true);
            // 8c: Spielzeit (Overworld) – Villager, Mobs und Farmen verhalten sich je nach Tageszeit anders
            if (world.has("dayTimeEnd") && num(world, "dayTimeEnd") >= 0) {
                long end = (long) num(world, "dayTimeEnd");
                long start = world.has("dayTimeStart") && num(world, "dayTimeStart") >= 0 ? (long) num(world, "dayTimeStart") : end;
                s.addProperty("dayTimeStart", start);
                s.addProperty("dayTimeEnd", end);
                s.addProperty("dayPhase", dayPhase(start, end));
                s.addProperty("dayPhaseLabel", phaseLabel(dayPhase(start, end)));
                s.addProperty("clock", clock(start) + "–" + clock(end));
            }
        } else {
            s.add("players", new JsonArray());
            s.addProperty("hasWorld", false);
        }
        s.addProperty("loadedChunks", loaded);
        s.addProperty("tickingChunks", ticking);
        s.addProperty("entities", entities);
        s.addProperty("worldgen", hadWorldgen(as, world));
        return s;
    }

    /** Name einer Lag-Art in der aktuellen Sprache (aus der Kennung; die Berichte können verschiedene Sprachen haben). */
    private static String lagTypeName(JsonObject l) {
        try {
            return de.ticksleuth.monitor.LagType.valueOf(str(l, "type")).displayName();
        } catch (RuntimeException e) {
            return str(l, "displayName");
        }
    }

    private static boolean hadWorldgen(JsonObject as, JsonObject world) {
        if (as != null) {
            for (JsonElement e : arr(as, "lagTypes")) {
                String t = str(e.getAsJsonObject(), "type");
                if ("WORLDGEN".equals(t) && num(e.getAsJsonObject(), "share") >= 0.05) {
                    return true;
                }
            }
        }
        JsonObject g = world != null ? obj(world, "worldgen") : null;
        return g != null && num(g, "samplerWorldgenThreadsMs") >= num(g, "seconds") * 1000 * 0.5 && num(g, "seconds") > 0;
    }

    /**
     * Tagesabschnitt nach dem Villager-Tagesplan (Schedule.VILLAGER_DEFAULT): 2000–9000 Arbeit, 12000–24000 Ruhe (Nacht),
     * sonst Freizeit. Liegt die Messung in mehreren Abschnitten, zählt der überwiegende; "gemischt", wenn keiner überwiegt.
     */
    static String dayPhase(long start, long end) {
        long len = Math.max(1, end - start);
        if (len >= 24000) {
            return "mixed";
        }
        long[] count = new long[3];
        long step = Math.max(1, len / 50);
        for (long t = start; t <= end; t += step) {
            count[phaseIndex(t)]++;
        }
        long total = count[0] + count[1] + count[2];
        for (int i = 0; i < 3; i++) {
            if (count[i] >= total * 0.75) {
                return PHASES[i];
            }
        }
        return "mixed";
    }

    /** Tagesabschnitte (Kennungen; Anzeige über {@link #phaseLabel}). */
    private static final String[] PHASES = {"night", "work", "leisure"};

    /** Tagesabschnitt in der aktuellen Sprache (alte Berichte: deutsche Kennung bleibt unverändert). */
    static String phaseLabel(String phase) {
        return phase != null && L.has("ticksleuth.compare.phase." + phase) ? L.tr("ticksleuth.compare.phase." + phase) : phase;
    }

    /** Status einer Mod/eines Hotspots ("better", "worse", "same", "new", "gone") in der aktuellen Sprache. */
    public static String statusLabel(String status) {
        return status != null && L.has("ticksleuth.compare.status." + status) ? L.tr("ticksleuth.compare.status." + status) : status;
    }

    private static int phaseIndex(long dayTime) {
        long t = Math.floorMod(dayTime, 24000L);
        return t >= 12000 ? 0 : t >= 2000 && t < 9000 ? 1 : 2;
    }

    /** Spieluhr: Spielzeit 0 = 6:00 Uhr. */
    static String clock(long dayTime) {
        long t = Math.floorMod(dayTime, 24000L);
        long minutes = (t * 60 / 1000 + 6 * 60) % (24 * 60);
        return String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60);
    }

    static String kindName(String kind) {
        if (kind == null) {
            return L.tr("ticksleuth.gui.kind.analysis");
        }
        return switch (kind) {
            case "NORMAL_SAMPLE" -> L.tr("ticksleuth.kind_of.normal");
            case "MANUAL" -> L.tr("ticksleuth.kind_of.manual");
            case "LAG" -> L.tr("ticksleuth.kind_of.lag");
            case "CLIENT" -> L.tr("ticksleuth.gui.kind.client");
            default -> kind;
        };
    }

    // ------------------------------------------------------------------ Fairness

    private static JsonArray warnings(JsonObject a, JsonObject b, JsonObject ra, JsonObject rb) {
        JsonArray w = new JsonArray();
        if (!eq(str(a, "side"), str(b, "side"))) {
            w.add(L.tr("ticksleuth.compare.w.side", str(a, "side"), str(b, "side")));
        }
        // 1.0.1: Messung in der Ladephase nach dem Weltbeitritt – Werte viel höher als im normalen Spiel
        if (a.has("loadingPhaseSeconds") || b.has("loadingPhaseSeconds")) {
            w.add(L.tr(a.has("loadingPhaseSeconds") && b.has("loadingPhaseSeconds") ? "ticksleuth.compare.w.loading_both"
                    : a.has("loadingPhaseSeconds") ? "ticksleuth.compare.w.loading_before" : "ticksleuth.compare.w.loading_after"));
        }
        String ka = str(a, "kind");
        String kb = str(b, "kind");
        boolean na = "NORMAL_SAMPLE".equals(ka);
        boolean nb = "NORMAL_SAMPLE".equals(kb);
        if (na != nb) {
            w.add(L.tr("ticksleuth.compare.w.normal_vs", na ? kindName(kb) : kindName(ka)));
        } else if (!na && "Server".equals(str(a, "side"))) {
            if ("LAG".equals(ka) != "LAG".equals(kb)) {
                w.add(L.tr("LAG".equals(ka) ? "ticksleuth.compare.w.lag_before" : "ticksleuth.compare.w.lag_after"));
            } else {
                w.add(L.tr("ticksleuth.compare.w.two_analyses"));
            }
        }
        String pa0 = str(a, "dayPhase");
        String pb0 = str(b, "dayPhase");
        if (pa0 != null && pb0 != null && (!pa0.equals(pb0) || "mixed".equals(pa0) || "gemischt".equals(pa0))) {
            w.add(L.tr("ticksleuth.compare.w.daytime", str(a, "clock"), phaseLabel(pa0), str(b, "clock"), phaseLabel(pb0)));
        }
        if (bool(a, "hasWorld") && bool(b, "hasWorld")) {
            int la = (int) num(a, "tickingChunks");
            int lb = (int) num(b, "tickingChunks");
            if (Math.max(la, lb) > 0 && Math.abs(la - lb) > Math.max(la, lb) * 0.25) {
                w.add(L.tr("ticksleuth.compare.w.chunks", la, lb));
            }
            JsonArray pa = a.getAsJsonArray("players");
            JsonArray pb = b.getAsJsonArray("players");
            if (pa.size() != pb.size()) {
                w.add(L.tr("ticksleuth.compare.w.players", pa.size(), pb.size()));
            }
            Map<String, JsonObject> before = new HashMap<>();
            for (JsonElement e : pa) {
                before.put(str(e.getAsJsonObject(), "name"), e.getAsJsonObject());
            }
            for (JsonElement e : pb) {
                JsonObject p = e.getAsJsonObject();
                JsonObject q = before.get(str(p, "name"));
                if (q == null) {
                    continue;
                }
                if (!eq(str(p, "dimension"), str(q, "dimension"))) {
                    w.add(L.tr("ticksleuth.compare.w.player_dim", str(p, "name"), str(q, "dimension"), str(p, "dimension")));
                } else {
                    double dx = num(p, "x") - num(q, "x");
                    double dz = num(p, "z") - num(q, "z");
                    double dist = Math.sqrt(dx * dx + dz * dz);
                    if (dist > 64) {
                        w.add(L.tr("ticksleuth.compare.w.player_pos", str(p, "name"), dist));
                    }
                }
            }
        } else if (!bool(a, "hasWorld") || !bool(b, "hasWorld")) {
            if ("Server".equals(str(a, "side"))) {
                w.add(L.tr("ticksleuth.compare.w.no_world"));
            }
        }
        if (bool(a, "worldgen") != bool(b, "worldgen")) {
            w.add(L.tr(bool(a, "worldgen") ? "ticksleuth.compare.w.worldgen_before" : "ticksleuth.compare.w.worldgen_after"));
        }
        if (num(a, "durationSeconds") < 10 || num(b, "durationSeconds") < 10) {
            w.add(L.tr("ticksleuth.compare.w.short"));
        }
        if (!eq(version(a), version(b))) {
            w.add(L.tr("ticksleuth.compare.w.versions", version(a), version(b)));
        }
        return w;
    }

    // ------------------------------------------------------------------ Mods

    private static JsonArray modChanges(JsonObject ra, JsonObject rb) {
        Map<String, double[]> m = new LinkedHashMap<>();
        Map<String, String> names = new HashMap<>();
        collectMods(ra, 0, m, names);
        collectMods(rb, 1, m, names);
        List<JsonObject> rows = new ArrayList<>();
        for (Map.Entry<String, double[]> e : m.entrySet()) {
            double va = e.getValue()[0];
            double vb = e.getValue()[1];
            if (Math.max(va, vb) < 0.05) {
                continue;
            }
            JsonObject o = new JsonObject();
            o.addProperty("id", e.getKey());
            o.addProperty("name", names.get(e.getKey()));
            o.addProperty("a", round(va));
            o.addProperty("b", round(vb));
            o.addProperty("delta", round(vb - va));
            o.addProperty("status", status(va, vb));
            rows.add(o);
        }
        rows.sort((x, y) -> Double.compare(Math.abs(num(y, "delta")), Math.abs(num(x, "delta"))));
        JsonArray out = new JsonArray();
        rows.forEach(out::add);
        return out;
    }

    private static void collectMods(JsonObject r, int idx, Map<String, double[]> m, Map<String, String> names) {
        JsonObject prof = obj(r, "profile");
        if (prof == null) {
            return;
        }
        for (JsonElement e : arr(prof, "mods")) {
            JsonObject o = e.getAsJsonObject();
            String id = str(o, "mod");
            if ("laglens".equals(id)) {
                id = "ticksleuth"; // Berichte der Vorgängerversion (LagLens) – dieselbe Mod
            }
            m.computeIfAbsent(id, k -> new double[2])[idx] = num(o, "causedMsPerTick");
            names.putIfAbsent(id, "ticksleuth".equals(id) ? "TickSleuth" : str(o, "name"));
        }
    }

    /** besser/schlechter erst ab 0,1 ms UND 15 % Änderung – kleinere Unterschiede sind Rauschen. */
    static String status(double a, double b) {
        if (a < 0.02 && b >= 0.05) {
            return "new";
        }
        if (b < 0.02 && a >= 0.05) {
            return "gone";
        }
        double d = b - a;
        double limit = Math.max(0.1, Math.max(a, b) * 0.15);
        return d <= -limit ? "better" : d >= limit ? "worse" : "same";
    }

    // ------------------------------------------------------------------ Hotspots

    private static JsonArray hotspotChanges(JsonObject ra, JsonObject rb) {
        List<JsonObject> ha = hotspots(ra);
        List<JsonObject> hb = hotspots(rb);
        Set<JsonObject> used = new HashSet<>();
        JsonArray out = new JsonArray();
        for (JsonObject b : hb) {
            JsonObject match = null;
            double best = Double.MAX_VALUE;
            for (JsonObject a : ha) {
                if (used.contains(a) || !eq(str(a, "dimension"), str(b, "dimension"))) {
                    continue;
                }
                double dx = num(a, "x") - num(b, "x");
                double dz = num(a, "z") - num(b, "z");
                double d = Math.sqrt(dx * dx + dz * dz);
                if (d <= 48 && d < best) {
                    best = d;
                    match = a;
                }
            }
            if (match != null) {
                used.add(match);
            }
            out.add(hotspotRow(match, b));
        }
        for (JsonObject a : ha) {
            if (!used.contains(a)) {
                out.add(hotspotRow(a, null));
            }
        }
        return out;
    }

    private static List<JsonObject> hotspots(JsonObject r) {
        JsonObject prof = obj(r, "profile");
        JsonObject world = prof != null ? obj(prof, "world") : null;
        List<JsonObject> out = new ArrayList<>();
        if (world != null) {
            for (JsonElement e : arr(world, "hotspots")) {
                out.add(e.getAsJsonObject());
            }
        }
        return out;
    }

    private static JsonObject hotspotRow(JsonObject a, JsonObject b) {
        JsonObject ref = b != null ? b : a;
        JsonObject o = new JsonObject();
        o.addProperty("dimension", str(ref, "dimension"));
        o.addProperty("x", (int) num(ref, "x"));
        o.addProperty("y", (int) num(ref, "y"));
        o.addProperty("z", (int) num(ref, "z"));
        // neue Berichte: "patterns" (Liste), ältere: "pattern" (Text, "; "-getrennt)
        String pattern = str(ref, "pattern");
        JsonArray patterns = arr(ref, "patterns");
        if (pattern == null && !patterns.isEmpty() && patterns.get(0).isJsonPrimitive()) {
            pattern = patterns.get(0).getAsString();
        }
        o.addProperty("label", str(ref, "mainType") + (pattern != null ? " – " + pattern.replaceAll(" \\(.*", "") : ""));
        double va = a != null ? num(a, "msPerTick") : 0;
        double vb = b != null ? num(b, "msPerTick") : 0;
        o.addProperty("a", round(va));
        o.addProperty("b", round(vb));
        o.addProperty("delta", round(vb - va));
        o.addProperty("status", a == null ? "new" : b == null ? "gone" : status(va, vb));
        if (a != null) {
            o.addProperty("aInstances", round(num(a, "mainInstances")));
        }
        if (b != null) {
            o.addProperty("bInstances", round(num(b, "mainInstances")));
        }
        return o;
    }

    // ------------------------------------------------------------------ installierte Mods

    private static void installedChanges(JsonObject ra, JsonObject rb, JsonObject out) {
        Map<String, String> a = installed(ra);
        Map<String, String> b = installed(rb);
        JsonArray added = new JsonArray();
        JsonArray removed = new JsonArray();
        JsonArray updated = new JsonArray();
        for (Map.Entry<String, String> e : b.entrySet()) {
            if (!a.containsKey(e.getKey())) {
                added.add(e.getKey() + " " + e.getValue());
            } else if (!eq(a.get(e.getKey()), e.getValue())) {
                updated.add(e.getKey() + " " + a.get(e.getKey()) + " → " + e.getValue());
            }
        }
        for (Map.Entry<String, String> e : a.entrySet()) {
            if (!b.containsKey(e.getKey())) {
                removed.add(e.getKey() + " " + e.getValue());
            }
        }
        out.add("modsAdded", added);
        out.add("modsRemoved", removed);
        out.add("modsUpdated", updated);
    }

    private static Map<String, String> installed(JsonObject r) {
        Map<String, String> m = new LinkedHashMap<>();
        JsonObject env = obj(r, "environment");
        if (env != null) {
            for (JsonElement e : arr(env, "mods")) {
                String s = e.getAsString();
                int sp = s.indexOf(' ');
                m.put(sp > 0 ? s.substring(0, sp) : s, sp > 0 ? s.substring(sp + 1) : "");
            }
        }
        return m;
    }

    // ------------------------------------------------------------------ Urteil

    private static String verdict(JsonObject a, JsonObject b) {
        List<String> parts = new ArrayList<>();
        if (a.has("health") && b.has("health")) {
            int d = b.get("health").getAsInt() - a.get("health").getAsInt();
            parts.add(L.tr("ticksleuth.compare.health", a.get("health").getAsInt(), b.get("health").getAsInt(),
                    statusLabel(d > 0 ? "better" : d < 0 ? "worse" : "same")));
        }
        if ("Server".equals(str(a, "side"))) {
            double ma = num(a, "avgMspt");
            double mb = num(b, "avgMspt");
            if (ma > 0 && mb > 0) {
                parts.add(L.tr("ticksleuth.compare.mspt", ma, mb, (mb - ma) / ma * 100));
            }
        } else {
            parts.add(L.tr("ticksleuth.compare.fps", num(a, "avgFps"), num(b, "avgFps")));
        }
        return String.join(" · ", parts);
    }

    // ------------------------------------------------------------------ JSON-Helfer

    static JsonObject obj(JsonObject o, String k) {
        return o != null && o.has(k) && o.get(k).isJsonObject() ? o.getAsJsonObject(k) : null;
    }

    static JsonArray arr(JsonObject o, String k) {
        return o != null && o.has(k) && o.get(k).isJsonArray() ? o.getAsJsonArray(k) : new JsonArray();
    }

    /** Version des Erstellers; Berichte von vor der Umbenennung (LagLens) haben das Feld "laglensVersion". */
    static String version(JsonObject r) {
        String v = str(r, "ticksleuthVersion");
        return v != null ? v : str(r, "laglensVersion");
    }

    static String str(JsonObject o, String k) {
        return o != null && o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : null;
    }

    static double num(JsonObject o, String k) {
        try {
            return o != null && o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsDouble() : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static boolean bool(JsonObject o, String k) {
        return o != null && o.has(k) && o.get(k).isJsonPrimitive() && o.get(k).getAsBoolean();
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
