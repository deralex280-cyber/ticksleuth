package de.ticksleuth.i18n;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.ticksleuth.TickSleuth;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Selbst gewählte TickSleuth-Sprache je Spieler (/ticksleuth language, Fenster → Einstellungen). Gilt auf dem Server für alles,
 * was dieser Spieler von TickSleuth sieht – auch ohne TickSleuth auf dem Client. Gespeichert in
 * config/ticksleuth/player_languages.json (UUID → Sprachcode), überlebt Neustarts; "auto" = kein Eintrag (Spielsprache).
 */
public final class PlayerLanguages {

    private static final Map<UUID, Lang> CHOSEN = new ConcurrentHashMap<>();
    private static volatile boolean loaded;

    private PlayerLanguages() {
    }

    private static Path file() {
        return FMLPaths.CONFIGDIR.get().resolve(TickSleuth.MODID).resolve("player_languages.json");
    }

    /** @return gewählte Sprache oder null (= automatisch, Spielsprache) */
    public static Lang get(UUID player) {
        ensureLoaded();
        return player == null ? null : CHOSEN.get(player);
    }

    /**
     * @param lang neue Sprache oder null für automatisch
     * @return true, wenn sich etwas geändert hat
     */
    public static boolean set(UUID player, Lang lang) {
        ensureLoaded();
        Lang old = lang == null ? CHOSEN.remove(player) : CHOSEN.put(player, lang);
        if (old == lang) {
            return false;
        }
        de.ticksleuth.core.TickSleuthWorker.submit("Player languages", PlayerLanguages::save);
        return true;
    }

    private static void ensureLoaded() {
        if (loaded) {
            return;
        }
        synchronized (PlayerLanguages.class) {
            if (loaded) {
                return;
            }
            Path f = file();
            if (Files.isRegularFile(f)) {
                try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                    JsonObject o = JsonParser.parseReader(r).getAsJsonObject();
                    JsonObject players = o.has("players") ? o.getAsJsonObject("players") : new JsonObject();
                    for (var e : players.entrySet()) {
                        try {
                            Lang l = Lang.byCode(e.getValue().getAsString());
                            if (l != null) {
                                CHOSEN.put(UUID.fromString(e.getKey()), l);
                            }
                        } catch (RuntimeException ignored) {
                            // kaputter Eintrag – überspringen
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    TickSleuth.LOGGER.warn("[TickSleuth] player_languages.json not readable: {}", e.toString());
                }
            }
            loaded = true;
        }
    }

    /** TickSleuth-Worker: ganze Datei neu schreiben (klein, Änderungen sind selten). */
    private static synchronized void save() {
        JsonObject players = new JsonObject();
        Map<String, String> sorted = new TreeMap<>();
        CHOSEN.forEach((k, v) -> sorted.put(k.toString(), v.code()));
        sorted.forEach(players::addProperty);
        JsonObject root = new JsonObject();
        root.addProperty("note", "TickSleuth language chosen per player with /ticksleuth language (player UUID -> language code).");
        root.add("players", players);
        Path f = file();
        try {
            Files.createDirectories(f.getParent());
            Path tmp = f.resolveSibling(f.getFileName() + ".tmp");
            Files.writeString(tmp, new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root), StandardCharsets.UTF_8);
            Files.move(tmp, f, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            TickSleuth.LOGGER.warn("[TickSleuth] player_languages.json could not be saved: {}", e.toString());
        }
    }
}
