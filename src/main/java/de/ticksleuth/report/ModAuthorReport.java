package de.ticksleuth.report;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.ticksleuth.i18n.L;
import com.google.gson.JsonPrimitive;
import de.ticksleuth.TickSleuth;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static de.ticksleuth.report.ReportCompare.arr;
import static de.ticksleuth.report.ReportCompare.num;
import static de.ticksleuth.report.ReportCompare.obj;
import static de.ticksleuth.report.ReportCompare.str;

/**
 * Kleiner Bericht für Mod-Autoren (Phase 8), auf Englisch: nur die Daten EINER Mod – Kosten, teuerste
 * Methoden, eigene Typen, Mixin-Methoden, Ausschnitt aus dem Aufrufbaum, Versionen.
 * <p>
 * Datenschutz: keine Spielernamen, keine Koordinaten, keine Welt- oder Dimensionsnamen, keine Pfade, keine
 * JVM-Argumente, keine Daten anderer Mods (außer Namen von Methoden, die im selben Aufruf vorkommen). Alle
 * Texte laufen zusätzlich durch {@link #scrub(String)} (Benutzerordner/-name, Dateipfade).
 */
public final class ModAuthorReport {

    private static final Pattern WIN_PATH = Pattern.compile("[A-Za-z]:[\\\\/][^\\s\"']*");
    private static final Pattern UNIX_HOME = Pattern.compile("/(home|Users)/[^\\s\"'/]+[^\\s\"']*");
    private static final int MAX_HOT_PATHS = 12;

    private ModAuthorReport() {
    }

    /** Was enthalten ist (für die Vorschau im Chat, in der Sprache des Spielers; der Bericht selbst ist englisch). */
    public static List<String> contents() {
        return List.of(L.tr("ticksleuth.modreport.c.mod"), L.tr("ticksleuth.modreport.c.system"), L.tr("ticksleuth.modreport.c.cost"),
                L.tr("ticksleuth.modreport.c.methods"), L.tr("ticksleuth.modreport.c.types"), L.tr("ticksleuth.modreport.c.tree"),
                L.tr("ticksleuth.modreport.c.handlers"), L.tr("ticksleuth.modreport.c.measurement"));
    }

    /** Was NICHT enthalten ist. */
    public static String excluded() {
        return L.tr("ticksleuth.modreport.excluded");
    }

    /**
     * @return Bericht oder null, wenn die Mod im Bericht nicht vorkommt
     */
    public static JsonObject build(String modId, Path sourceFile, JsonObject r) {
        JsonObject prof = obj(r, "profile");
        if (prof == null) {
            return null;
        }
        JsonObject mod = null;
        for (JsonElement e : arr(prof, "mods")) {
            if (modId.equals(str(e.getAsJsonObject(), "mod"))) {
                mod = e.getAsJsonObject();
            }
        }
        if (mod == null) {
            return null;
        }
        JsonObject ev = obj(r, "event");
        JsonObject env = obj(r, "environment");
        JsonObject as = obj(r, "assessment");
        String unitId = str(prof, "unit");
        String unit = "tick".equals(unitId) || "Tick".equals(unitId) ? "tick" : "frame";  // "Tick"/"Bild" in Berichten vor Teil B
        JsonObject out = new JsonObject();
        out.addProperty("generatedBy", "TickSleuth " + TickSleuth.version() + " (automatic performance profiler for NeoForge 1.21.1)");
        out.addProperty("generated", Instant.now().toString());
        out.addProperty("privacy", "This report contains no player names, coordinates, world names, file paths or JVM arguments.");

        JsonObject m = new JsonObject();
        m.addProperty("id", modId);
        m.addProperty("name", str(mod, "name"));
        m.addProperty("version", installedVersion(env, modId));
        out.add("mod", m);

        JsonObject e = new JsonObject();
        e.addProperty("minecraft", str(env, "minecraft"));
        e.addProperty("neoforge", str(env, "neoforge"));
        e.addProperty("java", str(env, "java"));
        e.addProperty("gc", str(env, "gc"));
        String os = str(env, "os");
        e.addProperty("os", os == null ? null : os.toLowerCase(Locale.ROOT).contains("windows") ? "Windows"
                : os.toLowerCase(Locale.ROOT).contains("mac") ? "macOS" : os.toLowerCase(Locale.ROOT).contains("linux") ? "Linux" : "other");
        e.addProperty("cpu", str(env, "cpu"));
        e.addProperty("cpuThreads", (int) num(env, "cpuThreads"));
        e.addProperty("ramGb", Math.round(num(env, "ramTotalMb") / 1024));
        e.addProperty("heapMaxGb", Math.round(num(env, "heapMaxMb") / 102.4) / 10.0);
        e.addProperty("modCount", arr(env, "mods").size());
        e.addProperty("side", str(env, "side"));
        out.add("environment", e);

        JsonObject meas = new JsonObject();
        String kind = str(prof, "kind");
        meas.addProperty("type", "NORMAL_SAMPLE".equals(kind) ? "normal gameplay sample" : "MANUAL".equals(kind) ? "manual profiling"
                : "CLIENT".equals(kind) ? "client frame-time drop" : "automatic lag analysis");
        meas.addProperty("thread", "tick".equals(unit) ? "server thread" : "render thread");
        meas.addProperty("durationSeconds", Math.round(num(prof, "durationSeconds")));
        meas.addProperty("avgMsPer" + cap(unit), round(num(prof, "avgTickMs")));
        if (ev != null && "Server".equals(str(ev, "side"))) {
            meas.addProperty("normalMsptOfThisWorld", round(num(ev, "baselineMspt")));
        }
        JsonObject s = obj(prof, "sampler");
        String backend = s != null ? str(s, "backend") : null;
        meas.addProperty("sampler", backend == null ? "off"
                : scrub(backend.split(" \\+ ")[0].replace("automatisch verkürzt", "auto-shortened")));  // i18n-ok: Text alter (deutscher) Berichte
        out.add("measurement", meas);

        JsonObject cost = new JsonObject();
        cost.addProperty("unit", "ms per " + unit);
        cost.addProperty("caused", round(num(mod, "causedMsPerTick")));
        cost.addProperty("shareOfThreadTime", round(num(mod, "causedShare")));
        cost.addProperty("instrumented", round(num(mod, "instrumentedMsPerTick")));
        cost.addProperty("samplerSelf", round(num(mod, "samplerSelfMsPerTick")));
        cost.addProperty("samplerTotalInclCallees", round(num(mod, "samplerTotalMsPerTick")));
        cost.addProperty("samplerCaused", round(num(mod, "samplerCausedMsPerTick")));
        cost.addProperty("samplerViaMixin", round(num(mod, "samplerViaMixinMsPerTick")));
        cost.addProperty("samplerWrappedPassThrough", round(num(mod, "samplerWrappedMsPerTick")));
        JsonObject byCat = obj(mod, "byCategory");
        if (byCat != null) {
            cost.add("instrumentedByCategory", byCat);
        }
        cost.addProperty("explanation", "caused = time in which this mod's code was the innermost mod frame on the stack "
                + "(best of instrumentation and sampling); viaMixin = part of it in methods injected via Mixin; "
                + "wrappedPassThrough = vanilla code running inside this mod's wrapOperation/redirect wrappers (not counted as caused).");
        out.add("cost", cost);
        if (as != null) {
            for (JsonElement re : arr(as, "ratings")) {
                JsonObject rt = re.getAsJsonObject();
                if (modId.equals(str(rt, "modId"))) {
                    JsonObject rating = new JsonObject();
                    rating.addProperty("light", str(rt, "light"));
                    rating.addProperty("kind", str(rt, "kind"));
                    rating.addProperty("confidence", str(rt, "confidence"));
                    rating.addProperty("instancesPer" + cap(unit), round(num(rt, "instances")));
                    rating.addProperty("microsPerInstance", round(num(rt, "microsPerInstance")));
                    rating.addProperty("maxSingleMs", round(num(rt, "maxSingleMs")));
                    out.add("rating", rating);
                }
            }
        }

        JsonArray methods = new JsonArray();
        for (JsonElement me : arr(mod, "topMethods")) {
            JsonObject o = new JsonObject();
            o.addProperty("method", scrub(str(me.getAsJsonObject(), "method")));
            o.addProperty("msPer" + cap(unit), round(num(me.getAsJsonObject(), "msPerTick")));
            methods.add(o);
        }
        out.add("topMethods", methods);

        JsonArray types = new JsonArray();
        for (JsonElement te : arr(prof, "types")) {
            JsonObject t = te.getAsJsonObject();
            if (modId.equals(str(t, "mod"))) {
                JsonObject o = new JsonObject();
                o.addProperty("id", str(t, "id"));
                o.addProperty("category", str(t, "category"));
                o.addProperty("msPerTick", round(num(t, "msPerTick")));
                o.addProperty("instancesPerTick", round(num(t, "instancesPerTick")));
                o.addProperty("microsPerInstance", round(num(t, "microsPerInstance")));
                o.addProperty("maxSingleTickMs", round(num(t, "maxMs")));
                types.add(o);
            }
        }
        out.add("ownTypes", types);

        // Aufrufbaum: Haupt-Thread der Messung
        JsonObject root = null;
        if (s != null) {
            for (JsonElement ge : arr(s, "threadGroups")) {
                JsonObject g = ge.getAsJsonObject();
                String n = str(g, "name");
                if (n != null && (n.equals("Server thread") || n.equals("Server-Thread") || n.startsWith("Render")) && obj(g, "callTree") != null) {
                    root = obj(g, "callTree");
                    break;
                }
            }
        }
        JsonArray mixins = new JsonArray();
        JsonArray hot = new JsonArray();
        if (root != null) {
            List<JsonObject> found = new ArrayList<>();
            List<String> chain = new ArrayList<>();
            findTopmost(root, modId, chain, found, mixins);
            found.sort((x, y) -> Double.compare(num(y, "ms"), num(x, "ms")));
            double total = Math.max(1, num(root, "ms"));
            for (JsonObject f : found.subList(0, Math.min(MAX_HOT_PATHS, found.size()))) {
                JsonObject p = new JsonObject();
                p.add("callers", f.get("callers"));
                p.add("tree", prune(f.getAsJsonObject("node"), total, 0));
                p.addProperty("percentOfThread", round(num(f, "ms") / total * 100));
                hot.add(p);
            }
        }
        out.add("mixinMethodsSeen", mixins);
        out.add("hotPaths", hot);
        out.addProperty("hotPathsNote", "Call-tree excerpts from the sampler (pruned to the most expensive nodes). 'callers' "
                + "lists up to 8 frames above the first frame of this mod; percentages are of the thread's sampled time.");

        // Event-Handler in Dimensionen und Worldgen der Mod
        JsonObject world = obj(prof, "world");
        String display = mod.has("baseName") ? str(mod, "baseName") : str(mod, "name");
        if (world != null) {
            JsonObject handlers = obj(world, "levelTickHandlers");
            if (handlers != null && handlers.has("Mod: " + display)) {
                out.addProperty("levelTickEventHandlersMsPerTick", round(handlers.get("Mod: " + display).getAsDouble()));
            }
            JsonObject g = obj(world, "worldgen");
            if (g != null) {
                JsonArray wg = new JsonArray();
                for (String k : List.of("features", "structureStart", "structurePlace")) {
                    for (JsonElement we : arr(g, k)) {
                        JsonObject w = we.getAsJsonObject();
                        String id = str(w, "id");
                        if (display != null && display.equals(str(w, "modName")) || id != null && id.startsWith(modId + ":")) {
                            JsonObject o = new JsonObject();
                            o.addProperty("kind", k);
                            o.addProperty("id", id);
                            o.addProperty("calls", (long) num(w, "calls"));
                            o.addProperty("totalCpuMs", round(num(w, "totalMs")));
                            o.addProperty("avgMs", round(num(w, "avgMs")));
                            o.addProperty("maxMs", round(num(w, "maxMs")));
                            wg.add(o);
                        }
                    }
                }
                if (!wg.isEmpty()) {
                    out.add("worldgen", wg);
                    out.addProperty("worldgenSeconds", Math.round(num(g, "seconds")));
                }
            }
        }
        return scrubAll(out).getAsJsonObject();
    }

    /** Sucht die obersten Knoten dieser Mod (Mixin-Methoden werden nebenbei gesammelt). */
    private static void findTopmost(JsonObject node, String modId, List<String> chain, List<JsonObject> out, JsonArray mixins) {
        String f = str(node, "f");
        if (modId.equals(str(node, "mod"))) {
            JsonObject hit = new JsonObject();
            JsonArray callers = new JsonArray();
            for (String c : chain.subList(Math.max(0, chain.size() - 8), chain.size())) {
                callers.add(c);
            }
            hit.add("callers", callers);
            hit.add("node", node);
            hit.addProperty("ms", num(node, "ms"));
            out.add(hit);
            collectMixins(node, modId, mixins);
            return;
        }
        chain.add(f);
        for (JsonElement c : arr(node, "c")) {
            findTopmost(c.getAsJsonObject(), modId, chain, out, mixins);
        }
        chain.remove(chain.size() - 1);
    }

    private static void collectMixins(JsonObject node, String modId, JsonArray mixins) {
        String f = str(node, "f");
        if (f != null && modId.equals(str(node, "mod")) && f.matches(".*#(handler|wrapOperation|wrapMethod|redirect|modify\\w*|inject)\\$.*")
                && !mixins.contains(new JsonPrimitive(f)) && mixins.size() < 40) {
            mixins.add(f);
        }
        for (JsonElement c : arr(node, "c")) {
            collectMixins(c.getAsJsonObject(), modId, mixins);
        }
    }

    /** Teilbaum ab einem Mod-Knoten: Kinder ab 1 % des Threads, höchstens 6 Ebenen. */
    private static JsonObject prune(JsonObject node, double total, int depth) {
        JsonObject o = new JsonObject();
        o.addProperty("frame", str(node, "f"));
        o.addProperty("mod", str(node, "mod"));
        o.addProperty("percent", round(num(node, "ms") / total * 100));
        if (node.has("self")) {
            o.addProperty("selfPercent", round(num(node, "self") / total * 100));
        }
        if (depth < 6) {
            JsonArray c = new JsonArray();
            for (JsonElement ce : arr(node, "c")) {
                JsonObject child = ce.getAsJsonObject();
                if (num(child, "ms") / total >= 0.01) {
                    c.add(prune(child, total, depth + 1));
                }
            }
            if (!c.isEmpty()) {
                o.add("children", c);
            }
        }
        return o;
    }

    private static String installedVersion(JsonObject env, String modId) {
        for (JsonElement e : arr(env, "mods")) {
            String s = e.getAsString();
            if (s.startsWith(modId + " ")) {
                return s.substring(modId.length() + 1);
            }
        }
        return "?";
    }

    /** Entfernt Benutzername, Benutzerordner und Dateipfade aus einem Text. */
    static String scrub(String s) {
        if (s == null) {
            return null;
        }
        String home = System.getProperty("user.home");
        String user = System.getProperty("user.name");
        String r = s;
        if (home != null && home.length() > 3) {
            r = r.replace(home, "<home>").replace(home.replace('\\', '/'), "<home>");
        }
        r = WIN_PATH.matcher(r).replaceAll("<path>");
        r = UNIX_HOME.matcher(r).replaceAll("<path>");
        if (user != null && user.length() >= 3) {
            r = r.replaceAll("(?i)\\b" + Pattern.quote(user) + "\\b", "<user>");
        }
        return r;
    }

    private static JsonElement scrubAll(JsonElement e) {
        if (e.isJsonObject()) {
            JsonObject o = new JsonObject();
            for (var en : e.getAsJsonObject().entrySet()) {
                o.add(en.getKey(), scrubAll(en.getValue()));
            }
            return o;
        }
        if (e.isJsonArray()) {
            JsonArray a = new JsonArray();
            e.getAsJsonArray().forEach(x -> a.add(scrubAll(x)));
            return a;
        }
        if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
            return new JsonPrimitive(scrub(e.getAsString()));
        }
        return e;
    }

    private static String cap(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static double round(double v) {
        return Math.round(v * 1000) / 1000.0;
    }
}
