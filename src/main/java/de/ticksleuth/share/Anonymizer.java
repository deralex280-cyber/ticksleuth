package de.ticksleuth.share;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Anonymisiert einen Bericht (JSON) vor dem Teilen: Spielernamen → "Spieler 1, 2 …", Benutzerordner/-name und
 * Dateipfade entfernt, optional alle Koordinaten. Arbeitet auf einer Kopie; der gespeicherte Bericht bleibt unverändert.
 */
public final class Anonymizer {

    private static final Pattern WIN_PATH = Pattern.compile("[A-Za-z]:[\\\\/][^\\s\"']*");
    private static final Pattern UNIX_HOME = Pattern.compile("/(home|Users)/[^\\s\"'/]+[^\\s\"']*");
    /** "664 67 313" – drei ganze Zahlen hintereinander = Block-Koordinaten. */
    private static final Pattern XYZ = Pattern.compile("(?<![\\d,.])-?\\d+ -?\\d+ -?\\d+(?![\\d,.])");
    private static final Pattern BLOCK_XZ = Pattern.compile("Block -?\\d+ -?\\d+");
    private static final Pattern CHUNK_XZ = Pattern.compile("Chunk -?\\d+/-?\\d+");
    private static final Set<String> COORD_KEYS = Set.of("x", "y", "z", "minChunkX", "minChunkZ", "maxChunkX", "maxChunkZ");

    private Anonymizer() {
    }

    /**
     * @param removeCoordinates auch alle Koordinaten entfernen
     * @return anonymisierte Kopie
     */
    public static JsonElement anonymize(JsonElement report, boolean removeCoordinates) {
        Map<String, String> names = new LinkedHashMap<>();
        collectPlayers(report, names);
        return walk(report, names, removeCoordinates);
    }

    /** Spielernamen finden: players[].name, playerNames[], nearestPlayer. */
    private static void collectPlayers(JsonElement e, Map<String, String> names) {
        if (e.isJsonObject()) {
            for (Map.Entry<String, JsonElement> en : e.getAsJsonObject().entrySet()) {
                String k = en.getKey();
                JsonElement v = en.getValue();
                if (k.equals("players") && v.isJsonArray()) {
                    for (JsonElement p : v.getAsJsonArray()) {
                        if (p.isJsonObject() && p.getAsJsonObject().has("name")) {
                            add(names, p.getAsJsonObject().get("name").getAsString());
                        }
                    }
                } else if (k.equals("playerNames") && v.isJsonArray()) {
                    v.getAsJsonArray().forEach(p -> add(names, p.getAsString()));
                } else if (k.equals("nearestPlayer") && v.isJsonPrimitive()) {
                    add(names, v.getAsString());
                }
                collectPlayers(v, names);
            }
        } else if (e.isJsonArray()) {
            e.getAsJsonArray().forEach(x -> collectPlayers(x, names));
        }
    }

    private static void add(Map<String, String> names, String n) {
        if (n != null && n.length() >= 2 && !names.containsKey(n)) {
            names.put(n, de.ticksleuth.i18n.L.tr("ticksleuth.discord.player_n", names.size() + 1));
        }
    }

    private static JsonElement walk(JsonElement e, Map<String, String> names, boolean coords) {
        if (e.isJsonObject()) {
            JsonObject o = new JsonObject();
            for (Map.Entry<String, JsonElement> en : e.getAsJsonObject().entrySet()) {
                if (coords && COORD_KEYS.contains(en.getKey()) && en.getValue().isJsonPrimitive()) {
                    continue;
                }
                if (en.getKey().equals("jvmArguments")) {
                    continue; // können Pfade und Benutzernamen enthalten
                }
                o.add(en.getKey(), walk(en.getValue(), names, coords));
            }
            return o;
        }
        if (e.isJsonArray()) {
            JsonArray a = new JsonArray();
            e.getAsJsonArray().forEach(x -> a.add(walk(x, names, coords)));
            return a;
        }
        if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) {
            return new JsonPrimitive(text(e.getAsString(), names, coords));
        }
        return e;
    }

    /** Anonymisiert einen einzelnen Text (auch für Chat/Embeds). */
    public static String text(String s, Map<String, String> names, boolean coords) {
        String r = scrub(s);
        for (Map.Entry<String, String> n : names.entrySet()) {
            r = r.replace(n.getKey(), n.getValue());
        }
        if (coords) {
            r = XYZ.matcher(r).replaceAll("[Ort entfernt]");
            r = BLOCK_XZ.matcher(r).replaceAll("Block [entfernt]");
            r = CHUNK_XZ.matcher(r).replaceAll("Chunk [entfernt]");
        }
        return r;
    }

    /** Entfernt Benutzerordner, Benutzernamen und Dateipfade aus einem Text. */
    public static String scrub(String s) {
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
}
