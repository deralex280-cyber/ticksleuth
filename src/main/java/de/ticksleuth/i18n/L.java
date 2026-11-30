package de.ticksleuth.i18n;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.ticksleuth.TickSleuth;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.level.ServerPlayer;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.IllegalFormatException;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Übersetzer von TickSleuth (Phase 10, Teil B).
 * <p>
 * Alle Texte für Spieler stehen in {@code assets/ticksleuth/lang/<code>.json} (en_us, de_de, weitere Dateien werden automatisch
 * erkannt, siehe {@link Lang#available()}). Der Server liest die Dateien selbst aus der Mod-JAR und übersetzt für jeden Empfänger
 * in dessen Sprache (Vanilla-Clients kennen die Schlüssel nicht).
 * <p>
 * Die aktuelle Sprache gilt pro Thread ({@link #use}); ohne Angabe gilt Englisch. Muster sind {@link String#format}-Muster
 * (wie die Sprachdateien von Minecraft): {@code %s}, {@code %1$s}, {@code %.1f}; ein Prozentzeichen im Text ist {@code %%}.
 */
public final class L {

    private static final ThreadLocal<Lang> CURRENT = new ThreadLocal<>();
    private static final Map<Lang, Map<String, String>> TABLES = new ConcurrentHashMap<>();
    private static final Set<String> REPORTED = ConcurrentHashMap.newKeySet();

    private L() {
    }

    // --------------------------------------------------------------------------------------------- Sprache

    /** @return Sprache des aktuellen Threads (ohne {@link #use}: Englisch) */
    public static Lang lang() {
        Lang l = CURRENT.get();
        return l != null ? l : Lang.EN;
    }

    /** Zahlenformat der aktuellen Sprache. */
    public static Locale locale() {
        return lang().locale();
    }

    /** Setzt die Sprache des Threads bis zum {@link Scope#close()} (danach gilt wieder die vorige). */
    public static Scope use(Lang lang) {
        Lang previous = CURRENT.get();
        CURRENT.set(lang);
        return () -> {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        };
    }

    /** Setzt die Sprache dauerhaft für diesen Thread (Render-Thread des Clients: Spielsprache). */
    public static void bindThread(Lang lang) {
        if (CURRENT.get() != lang) {
            CURRENT.set(lang);
        }
    }

    /** Führt {@code s} in der Sprache {@code lang} aus. */
    public static <R> R in(Lang lang, Supplier<R> s) {
        try (Scope ignored = use(lang)) {
            return s.get();
        }
    }

    /**
     * Sprache eines Spielers: die selbst gewählte TickSleuth-Sprache (/ticksleuth language, {@link PlayerLanguages}), sonst die
     * vom Client gemeldete Spielsprache (ohne passende Sprachdatei → Englisch).
     */
    public static Lang of(ServerPlayer player) {
        if (player == null) {
            return Lang.EN;
        }
        Lang chosen = PlayerLanguages.get(player.getUUID());
        return chosen != null ? chosen : Lang.fromCode(player.getLanguage());
    }

    /** Sprache eines Befehls-Absenders: Spieler → seine Sprache, Konsole/RCON → Englisch. */
    public static Lang of(CommandSourceStack source) {
        return source != null && source.getEntity() instanceof ServerPlayer p ? of(p) : Lang.EN;
    }

    /** Kurzform: Sprache des Absenders für die Dauer eines Befehls setzen. */
    public static Scope use(CommandSourceStack source) {
        return use(of(source));
    }

    /** Kurzform für einen Spieler. */
    public static Scope use(ServerPlayer player) {
        return use(of(player));
    }

    /** Wie {@link AutoCloseable}, aber ohne geprüfte Ausnahme. */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    // --------------------------------------------------------------------------------------------- Übersetzen

    /** Übersetzt {@code key} in die aktuelle Sprache und setzt die Argumente ein ({@link Txt}-Argumente werden mit übersetzt). */
    public static String tr(String key, Object... args) {
        return format(lang(), key, args);
    }

    /** Übersetzt in eine bestimmte Sprache (unabhängig vom Thread). */
    public static String tr(Lang lang, String key, Object... args) {
        try (Scope ignored = use(lang)) {
            return format(lang, key, args);
        }
    }

    /** @return true, wenn es den Schlüssel gibt (in der aktuellen Sprache oder auf Englisch) */
    public static boolean has(String key) {
        return table(lang()).containsKey(key) || table(Lang.EN).containsKey(key);
    }

    private static String format(Lang lang, String key, Object[] args) {
        String pattern = table(lang).get(key);
        if (pattern == null && lang != Lang.EN) {
            pattern = table(Lang.EN).get(key);
        }
        if (pattern == null) {
            if (REPORTED.add(key)) {
                TickSleuth.LOGGER.warn("[TickSleuth] Missing translation key: {}", key);
            }
            return key;
        }
        if (args == null || args.length == 0) {
            return pattern.replace("%%", "%");
        }
        Object[] a = args;
        for (int i = 0; i < a.length; i++) {
            if (a[i] instanceof Localized t) {
                if (a == args) {
                    a = args.clone();
                }
                a[i] = t.localized();
            }
        }
        try {
            return String.format(lang.locale(), pattern, a);
        } catch (IllegalFormatException e) {
            if (REPORTED.add(key + "#format")) {
                TickSleuth.LOGGER.warn("[TickSleuth] Bad translation pattern for {} ({}): {}", key, lang.code(), e.toString());
            }
            return pattern;
        }
    }

    // --------------------------------------------------------------------------------------------- Zahlen

    /** Zahl mit {@code digits} Nachkommastellen im Format der aktuellen Sprache (1,5 bzw. 1.5). */
    public static String num(double value, int digits) {
        return String.format(locale(), "%." + digits + "f", value);
    }

    /** Zeitpunkt (lokale Zeitzone) als "11-27 14:05:09" (Englisch) bzw. "27.11. 14:05:09" (Deutsch). */
    public static String dateTime(java.time.Instant t) {
        return t == null ? "–" : java.time.format.DateTimeFormatter.ofPattern(tr("ticksleuth.fmt.datetime"), locale())
                .withZone(java.time.ZoneId.systemDefault()).format(t);
    }

    /** Wie {@link #dateTime}, ohne Sekunden. */
    public static String dateTimeShort(java.time.Instant t) {
        return t == null ? "–" : java.time.format.DateTimeFormatter.ofPattern(tr("ticksleuth.fmt.datetime_short"), locale())
                .withZone(java.time.ZoneId.systemDefault()).format(t);
    }

    /** Anteil 0..1 als Prozent ohne Nachkommastellen: "61 %" (Deutsch) bzw. "61%" (Englisch). */
    public static String pct(double share) {
        return tr("ticksleuth.fmt.percent", Math.round(share * 100));
    }

    // --------------------------------------------------------------------------------------------- Sprachdateien

    private static Map<String, String> table(Lang lang) {
        Map<String, String> t = TABLES.get(lang);
        if (t != null) {
            return t;
        }
        synchronized (TABLES) {
            return TABLES.computeIfAbsent(lang, L::load);
        }
    }

    /**
     * Rohe Texte einer Sprache (Minecraft-Format, "%%" noch nicht ersetzt), fehlende aus dem Englischen. Für den Client, der
     * Minecrafts eigene Übersetzung der TickSleuth-Schlüssel (Tastennamen, Einstellungsbildschirm) auf diese Sprache umstellt.
     */
    public static Map<String, String> rawTable(Lang lang) {
        Map<String, String> out = new HashMap<>(table(Lang.EN));
        out.putAll(table(lang));
        return java.util.Collections.unmodifiableMap(out);
    }

    private static Map<String, String> load(Lang lang) {
        Map<String, String> out = new HashMap<>();
        String path = "/assets/" + TickSleuth.MODID + "/lang/" + lang.code() + ".json";
        try (InputStream in = L.class.getResourceAsStream(path)) {
            if (in == null) {
                TickSleuth.LOGGER.error("[TickSleuth] Language file not found: {}", path);
                return out;
            }
            JsonObject json = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8)).getAsJsonObject();
            json.entrySet().forEach(e -> out.put(e.getKey(), e.getValue().getAsString()));
        } catch (Exception e) {
            TickSleuth.LOGGER.error("[TickSleuth] Could not read language file {}: {}", path, e.toString());
        }
        return out;
    }

    /** Englischer Text ohne Argumente (für Config-Kommentare, die NeoForge in die TOML-Datei schreibt). */
    public static String en(String key) {
        String s = table(Lang.EN).get(key);
        return s != null ? s.replace("%%", "%") : key;
    }

    /**
     * Alle Texte, deren Schlüssel mit {@code prefix} beginnt (Präfix abgeschnitten, "%%" → "%"), fehlende Übersetzungen
     * aus dem Englischen. Für das Wörterbuch, das in HTML-Berichte eingebettet wird.
     */
    public static Map<String, String> withPrefix(Lang lang, String prefix) {
        Map<String, String> out = new java.util.TreeMap<>();
        for (Lang l : new Lang[]{Lang.EN, lang}) {
            table(l).forEach((k, v) -> {
                if (k.startsWith(prefix)) {
                    out.put(k.substring(prefix.length()), v.replace("%%", "%"));
                }
            });
        }
        return out;
    }

    /** Nur für Tests/Prüfskripte: Kleinbuchstaben-Code → Sprache. */
    static Lang parse(String code) {
        return Lang.fromCode(code == null ? null : code.toLowerCase(Locale.ROOT));
    }
}
