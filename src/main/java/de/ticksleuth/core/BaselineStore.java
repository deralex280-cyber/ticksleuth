package de.ticksleuth.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.environment.EnvironmentService;
import de.ticksleuth.environment.ModEntry;
import de.ticksleuth.environment.StaticEnvironment;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Locale;

/**
 * Speichert gelernte Normal-Basislinien dauerhaft in config/ticksleuth/baselines/, getrennt pro
 * Welt bzw. Server. So lernt TickSleuth bei einem Modpack, das schon beim Start laggt, nicht jedes
 * Mal den Lag-Zustand als "normal", sondern beginnt mit den Werten der letzten Sitzungen.
 * <p>
 * Hat sich die Mod-Liste seit dem Speichern geändert, wird die Basislinie trotzdem übernommen,
 * aber ihre Stichprobenzahl auf das Minimum gesetzt – sie passt sich dann innerhalb weniger
 * Minuten an die neue Lage an, statt bei null anzufangen.
 * <p>
 * Dateien sind klein (unter 1 KB); Schreiben erfolgt atomar über eine temporäre Datei.
 */
public final class BaselineStore {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final int FORMAT_VERSION = 1;

    private BaselineStore() {
    }

    /** @return Ordner der gespeicherten Basislinien */
    public static Path dir() {
        return FMLPaths.CONFIGDIR.get().resolve("ticksleuth").resolve("baselines");
    }

    /**
     * Baut einen dateinamentauglichen Schlüssel, z. B. {@code server_New_World_1a2b3c4d}.
     * Der Hash des vollständigen Namens trennt gleichnamige Welten in verschiedenen Ordnern.
     *
     * @param kind     "server" (MSPT) oder "client" (FPS)
     * @param readable lesbarer Name (Weltordner oder Serveradresse)
     * @param unique   eindeutige Kennung (z. B. absoluter Weltpfad); fließt nur als Hash ein
     */
    public static String key(String kind, String readable, String unique) {
        String clean = readable.replaceAll("[^A-Za-z0-9._-]+", "_");
        if (clean.length() > 40) {
            clean = clean.substring(0, 40);
        }
        return kind + "_" + clean + "_" + String.format(Locale.ROOT, "%08x", unique.hashCode());
    }

    /**
     * Lädt eine Basislinie, falls vorhanden.
     *
     * @return true, wenn ein gespeicherter Zustand übernommen wurde
     */
    public static boolean load(String key, Baseline baseline, String what) {
        Path file = dir().resolve(key + ".json");
        if (!Files.isRegularFile(file)) {
            return false;
        }
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            JsonObject o = GSON.fromJson(r, JsonObject.class);
            double mean = o.get("mean").getAsDouble();
            double variance = o.get("variance").getAsDouble();
            long samples = o.get("samples").getAsLong();
            String savedMods = o.has("modsFingerprint") ? o.get("modsFingerprint").getAsString() : "";
            String currentMods = modsFingerprint();
            boolean modsChanged = !currentMods.isEmpty() && !savedMods.isEmpty() && !currentMods.equals(savedMods);
            if (modsChanged) {
                samples = Math.min(samples, baseline.minSamples());
            }
            if (!Double.isFinite(mean) || mean < 0) {
                return false;
            }
            baseline.restore(mean, variance, samples);
            TickSleuth.LOGGER.debug("[TickSleuth] Saved baseline loaded ({}): {} {}{}", what,
                    String.format(Locale.ROOT, "%.1f", mean), o.has("unit") ? o.get("unit").getAsString() : "",
                    modsChanged ? " – mod list changed, the baseline is re-learned quickly" : "");
            return true;
        } catch (IOException | RuntimeException e) {
            TickSleuth.LOGGER.warn("[TickSleuth] Baseline {} not readable, learning it again: {}", file.getFileName(), e.toString());
            return false;
        }
    }

    /**
     * Speichert einen Basislinien-Zustand. Darf aus jedem Thread aufgerufen werden; die Werte
     * werden vom Aufrufer als Momentaufnahme übergeben.
     */
    public static void save(String key, String description, String unit, double mean, double variance, long samples) {
        JsonObject o = new JsonObject();
        o.addProperty("formatVersion", FORMAT_VERSION);
        o.addProperty("description", description);
        o.addProperty("unit", unit);
        o.addProperty("mean", mean);
        o.addProperty("variance", variance);
        o.addProperty("samples", samples);
        o.addProperty("updated", Instant.now().toString());
        o.addProperty("modsFingerprint", modsFingerprint());
        Path dir = dir();
        Path file = dir.resolve(key + ".json");
        Path tmp = dir.resolve(key + ".json.tmp");
        try {
            Files.createDirectories(dir);
            try (Writer w = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(o, w);
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            TickSleuth.LOGGER.warn("[TickSleuth] Baseline {} could not be saved: {}", key, e.toString());
        }
    }

    /** Kurzer Fingerabdruck der Mod-Liste (Anzahl + Hash aus IDs und Versionen). */
    private static String modsFingerprint() {
        StaticEnvironment env = EnvironmentService.staticEnvironment();
        if (env == null) {
            return "";
        }
        int hash = 1;
        for (ModEntry m : env.mods()) {
            hash = 31 * hash + m.modId().hashCode();
            hash = 31 * hash + m.version().hashCode();
        }
        return env.mods().size() + ":" + String.format(Locale.ROOT, "%08x", hash);
    }
}
