package de.ticksleuth.analysis;

import de.ticksleuth.TickSleuth;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.config.ModConfigs;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Sucht in den ECHTEN Config-Dateien einer Mod nach Optionen, die zu einem Problem passen.
 * Grundregel "Empfehlungen müssen immer umsetzbar sein": Eine Mod-Einstellung wird nur empfohlen,
 * wenn sie hier in einer Datei gefunden wurde – mit Datei, Optionsname und aktuellem Wert. Gibt es
 * keine passende Option, sagt TickSleuth das ausdrücklich, statt etwas zu vermuten.
 * <p>
 * Quellen (nur lesen): bei NeoForge registrierte Configs der Mod ({@link ModConfigs}) und Dateien im
 * Config-Ordner, deren Name mit der Mod-ID beginnt, bzw. der Ordner config/&lt;modid&gt;/ (Fabric-/
 * Connector-Mods und eigene Config-Systeme). Optionen werden über ganze Wörter im Namen erkannt
 * (camelCase/snake_case zerlegt), nicht über Teilstrings.
 */
public final class ModConfigFinder {

    private static final long MAX_FILE_BYTES = 512 * 1024;
    private static final int MAX_FILES = 20;
    private static final int MAX_OPTIONS = 5;
    private static final Set<String> EXTENSIONS = Set.of("toml", "json", "json5", "jsonc", "properties", "cfg", "yaml", "yml",
            "conf", "txt");
    /** Optionen mit diesen Wörtern sind nie eine Leistungs-Empfehlung. */
    private static final Set<String> NEVER = Set.of("debug", "log", "logging", "verbose", "color", "colour", "sound", "volume",
            "key", "keybind", "texture", "language", "lang", "version", "chat", "message", "tooltip", "hud", "gui", "button");
    /**
     * Freischalt-Schalter (1.0.1): Manche Mods legen weitere Config-Dateien bzw. Optionen erst an, wenn ein Schalter wie
     * "enabledExtendedConfigs: false" umgestellt wird. Erkannt am Namen: ein Config-Wort UND ein "mehr"-Wort (im Namen
     * oder im Kommentar darüber), Wert false/off/no.
     */
    private static final Set<String> GATE_NOUNS = Set.of("config", "configs", "configuration", "configurations", "settings",
            "options", "cfg");
    private static final Set<String> GATE_MORE = Set.of("extended", "advanced", "expert", "extra", "additional", "detailed",
            "more", "full");
    private static final Pattern GATE_COMMENT = Pattern.compile("(?i)\\b(extended|advanced|expert|extra|additional|detailed|more)\\b");
    private static final int MAX_GATES = 2;

    /** Wofür eine Option gesucht wird. */
    public enum Purpose {
        /** Darstellung auf dem Client (FPS). */
        RENDER(Set.of("render", "rendering", "distance", "range", "radius", "particle", "particles", "effect", "effects",
                "animation", "animations", "animated", "waving", "quality", "detail", "details", "lod", "shadow", "shadows",
                "density", "amount", "fancy"), null, true),
        /** Rechenlast auf dem Server (MSPT). */
        TICK(Set.of("tick", "interval", "frequency", "update", "updates", "performance", "optimization", "optimizations",
                "optimize", "cache", "caching", "async", "thread", "threads", "lag", "budget", "throttle", "throttling"), null, false),
        /** Spawn-Häufigkeit von Mobs einer Mod. */
        SPAWN(Set.of("spawn", "spawns", "spawning", "spawnrate", "weight", "weights"), null, false),
        /** KI von Mobs (Phase 7c): ein KI-Wort UND ein Leistungs-/Takt-Wort ("villagerAiTickInterval"). */
        AI(Set.of("ai", "brain", "pathfinding", "pathfinder", "navigation", "sensor", "sensors", "goal", "goals", "villager",
                "villagers", "mob", "mobs"), Set.of("tick", "ticks", "interval", "frequency", "update", "updates", "performance",
                "optimization", "optimize", "cache", "async", "throttle", "delay", "cooldown", "range", "radius", "distance"), false);
        // Bewusst KEIN Zweck "Dimension abschalten": Vanilla tickt jede registrierte Dimension; Optionen wie
        // Ad Astras "disabledPlanets" blenden Planeten nur im Menü aus (laut Kommentar in der Datei) – eine
        // Empfehlung daraus wäre falsch.

        private final Set<String> words;
        /** zusätzlich nötiges Wort oder null. */
        private final Set<String> alsoRequired;
        private final boolean client;

        Purpose(Set<String> words, Set<String> alsoRequired, boolean client) {
            this.words = words;
            this.alsoRequired = alsoRequired;
            this.client = client;
        }
    }

    /** Eine gefundene Option. */
    public record Option(String file, String name, String value, String comment) {
        String text() {
            return (value.isEmpty() ? name : name + " = " + value) + (comment.isEmpty() ? "" : " (\"" + comment + "\")");
        }
    }

    /**
     * @param files   geprüfte Dateien (relativ zum Config-Ordner bzw. zum Spielordner)
     * @param options passende Optionen (höchstens {@value #MAX_OPTIONS})
     * @param gates   ausgeschaltete Freischalt-Schalter für weitere Optionen ("enabledExtendedConfigs = false"), leer = keine
     */
    public record Result(List<String> files, List<Option> options, List<Option> gates) {
        public boolean found() {
            return !options.isEmpty();
        }

        /** Keine passende Option, aber ein Schalter, der weitere Optionen freigibt. */
        public boolean gated() {
            return options.isEmpty() && !gates.isEmpty();
        }
    }

    private ModConfigFinder() {
    }

    /** Sucht passende Optionen einer Mod (Worker-Thread, liest Dateien). */
    public static Result find(String modId, Purpose purpose) {
        List<Path> files = configFiles(modId);
        List<String> names = new ArrayList<>();
        List<Option> options = new ArrayList<>();
        List<Option> gates = new ArrayList<>();
        for (Path f : files) {
            String rel = display(f);
            String lower = f.getFileName().toString().toLowerCase(Locale.ROOT);
            // Client-Optionen helfen nicht gegen Server-Last und umgekehrt
            if (purpose.client ? lower.contains("server") : lower.contains("client")) {
                continue;
            }
            names.add(rel);
            if (options.size() < MAX_OPTIONS || gates.size() < MAX_GATES) {
                scan(f, rel, purpose, options, gates);
            }
        }
        return new Result(List.copyOf(names), List.copyOf(options.size() > MAX_OPTIONS ? options.subList(0, MAX_OPTIONS) : options),
                List.copyOf(gates.size() > MAX_GATES ? gates.subList(0, MAX_GATES) : gates));
    }

    /**
     * Empfehlungstext: gefundene Optionen mit Datei und Wert, sonst die klare Aussage, dass es keine
     * passende Einstellung gibt – ausdrücklich OHNE den Eindruck, die Config sei kaputt (1.0.1, Spielerbericht: "hat dafür
     * keine Einstellung (geprüft: …)" wurde als Fehler in der Datei gelesen). Gibt es einen ausgeschalteten
     * Freischalt-Schalter, wird er mit Datei und Wert genannt.
     *
     * @param what   wofür ("die Darstellung", "die Rechenlast" …)
     * @param change wie ändern ("probeweise verringern bzw. abschalten")
     */
    public static String advice(String modName, Result r, String what, String change) {
        if (r.found()) {
            StringBuilder sb = new StringBuilder();
            String file = null;
            for (Option o : r.options()) {
                if (!o.file().equals(file)) {
                    sb.append(file == null ? "" : "; ").append(o.file()).append(": ");
                    file = o.file();
                } else {
                    sb.append(", ");
                }
                sb.append(o.text());
            }
            return de.ticksleuth.i18n.L.tr("ticksleuth.config_finder.found", modName, what, sb, change);
        }
        if (r.files().isEmpty()) {
            return de.ticksleuth.i18n.L.tr("ticksleuth.config_finder.no_file", modName);
        }
        if (r.gated()) {
            Option g = r.gates().get(0);
            return de.ticksleuth.i18n.L.tr("ticksleuth.config_finder.gate", modName, g.text(), g.file());
        }
        return de.ticksleuth.i18n.L.tr("ticksleuth.config_finder.no_option", modName,
                de.ticksleuth.i18n.L.joinLimited(r.files(), 3));
    }

    // ------------------------------------------------------------------ Dateien

    private static List<Path> configFiles(String modId) {
        Set<Path> out = new LinkedHashSet<>();
        try {
            for (ModConfig c : ModConfigs.getModConfigs(modId)) {
                try {
                    Path p = c.getFullPath();
                    if (p != null && Files.isRegularFile(p)) {
                        out.add(p.toAbsolutePath().normalize());
                    }
                } catch (RuntimeException ignored) {
                    // Config (noch) nicht geladen, z. B. Server-Config auf dem Client vor dem Weltbeitritt
                    Path p = FMLPaths.CONFIGDIR.get().resolve(c.getFileName());
                    if (Files.isRegularFile(p)) {
                        out.add(p.toAbsolutePath().normalize());
                    }
                }
            }
        } catch (RuntimeException | LinkageError e) {
            TickSleuth.LOGGER.debug("[TickSleuth] Cannot query mod configs of {}: {}", modId, e.toString());
        }
        Path dir = FMLPaths.CONFIGDIR.get();
        String id = modId.toLowerCase(Locale.ROOT);
        try (Stream<Path> s = Files.list(dir)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                String n = p.getFileName().toString().toLowerCase(Locale.ROOT);
                if (!n.startsWith(id) || (n.length() > id.length() && Character.isLetterOrDigit(n.charAt(id.length())))
                        || belongsToOtherMod(n, id)) {
                    continue; // "create" darf nicht "create_radar-server.toml" treffen
                }
                if (Files.isRegularFile(p) && hasConfigExtension(n)) {
                    out.add(p.toAbsolutePath().normalize());
                } else if (Files.isDirectory(p) && n.equals(id)) {
                    try (Stream<Path> sub = Files.walk(p, 2)) {
                        sub.filter(Files::isRegularFile).filter(x -> hasConfigExtension(x.getFileName().toString()
                                .toLowerCase(Locale.ROOT))).limit(MAX_FILES).forEach(x -> out.add(x.toAbsolutePath().normalize()));
                    }
                }
                if (out.size() >= MAX_FILES) {
                    break;
                }
            }
        } catch (IOException | RuntimeException e) {
            TickSleuth.LOGGER.debug("[TickSleuth] Config folder not readable: {}", e.toString());
        }
        // TickSleuth' eigene Daten (u. a. die geheime discord.properties) nie durchsuchen oder zitieren
        Path own = dir.resolve(TickSleuth.MODID).toAbsolutePath().normalize();
        out.removeIf(p -> p.startsWith(own) || p.getFileName().toString().equalsIgnoreCase("discord.properties"));
        return new ArrayList<>(out);
    }

    /** "ad_astra_giselle_addon.jsonc" gehört zur Mod ad_astra_giselle_addon, nicht zu ad_astra. */
    private static boolean belongsToOtherMod(String fileName, String id) {
        String stem = fileName.split("[-.]", 2)[0];
        if (stem.equals(id) || stem.length() <= id.length()) {
            return false;
        }
        try {
            return net.neoforged.fml.ModList.get() != null && net.neoforged.fml.ModList.get().isLoaded(stem);
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean hasConfigExtension(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 && EXTENSIONS.contains(name.substring(dot + 1)) && !name.endsWith(".bak");
    }

    private static String display(Path p) {
        Path game = FMLPaths.GAMEDIR.get().toAbsolutePath().normalize();
        return (p.startsWith(game) ? game.relativize(p) : p).toString().replace('\\', '/');
    }

    // ------------------------------------------------------------------ Optionen

    /** TOML/properties/cfg/yaml: name = wert bzw. name: wert; JSON: "name": wert. */
    private static final Pattern ASSIGN = Pattern.compile("^\\s*\"?([A-Za-z0-9_.\\-]+)\"?\\s*[=:]\\s*(.*?)\\s*,?\\s*$");
    private static final Pattern SECTION = Pattern.compile("^\\s*\\[+\\s*\"?([^\\]\"]+)\"?\\s*\\]+\\s*$");

    private static void scan(Path f, String rel, Purpose purpose, List<Option> out, List<Option> gates) {
        List<String> lines;
        try {
            if (Files.size(f) > MAX_FILE_BYTES) {
                return;
            }
            lines = Files.readAllLines(f, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return; // nicht lesbar oder kein UTF-8 – lieber nichts empfehlen
        }
        String section = "";
        String comment = "";
        for (String line : lines) {
            String t = line.strip();
            if (t.startsWith("#") || t.startsWith("//") || t.startsWith(";") || t.startsWith("*") || t.startsWith("/*")) {
                // erste beschreibende Kommentarzeile über der Option merken (ohne "Range:"/"Default:"-Angaben)
                String c = t.replaceFirst("^(#+|//+|;+|/\\*+|\\*+)\\s*", "").strip();
                if (comment.isEmpty() && !c.isEmpty() && !c.matches("(?i)(range|default|allowed values)\\b.*")) {
                    comment = c.length() > 90 ? c.substring(0, 90) + "…" : c;
                }
                continue;
            }
            if (t.isEmpty()) {
                comment = "";
                continue;
            }
            Matcher sm = SECTION.matcher(t);
            if (sm.matches()) {
                section = sm.group(1);
                comment = "";
                continue;
            }
            String optionComment = comment;
            comment = "";
            Matcher m = ASSIGN.matcher(t);
            if (!m.matches()) {
                continue;
            }
            String name = m.group(1);
            String value = m.group(2);
            if (value.startsWith("{") || value.startsWith("[")) {
                continue; // Abschnitt bzw. Liste, keine einzelne Einstellung
            }
            String full = section.isEmpty() ? name : "[" + section + "] " + name;
            if (gates.size() < MAX_GATES && isGate(name, value, optionComment)) {
                gates.add(new Option(rel, full, value, optionComment));
                continue;
            }
            if (out.size() >= MAX_OPTIONS || !matches(name, purpose)) {
                continue;
            }
            if (value.length() > 24) {
                value = value.substring(0, 24) + "…";
            }
            out.add(new Option(rel, full, value, optionComment));
        }
    }

    /**
     * Ausgeschalteter Freischalt-Schalter: Name enthält ein Config-Wort ("configs", "settings" …) und ein "mehr"-Wort
     * ("extended", "advanced" …) – im Namen oder im Kommentar darüber –, Wert false/off/no. Beispiel:
     * {@code enabledExtendedConfigs: false} mit dem Kommentar "Toggles advanced configuration files".
     */
    static boolean isGate(String name, String value, String comment) {
        String v = value.replace("\"", "").replace("'", "").strip().toLowerCase(Locale.ROOT);
        if (!v.equals("false") && !v.equals("off") && !v.equals("no")) {
            return false;
        }
        boolean noun = false;
        boolean more = false;
        for (String word : name.split("(?<=[a-z0-9])(?=[A-Z])|[_\\-.\\s]+")) {
            String w = word.toLowerCase(Locale.ROOT);
            if (NEVER.contains(w)) {
                return false;
            }
            noun |= GATE_NOUNS.contains(w);
            more |= GATE_MORE.contains(w);
        }
        return noun && (more || GATE_COMMENT.matcher(comment).find());
    }

    /**
     * Zerlegt den Namen in Wörter (camelCase, _, -, .) und vergleicht ganze Wörter. "…PerTick" ist eine
     * Einheit, keine Takt-Einstellung, und zählt nicht.
     */
    static boolean matches(String name, Purpose purpose) {
        boolean hit = false;
        boolean also = purpose.alsoRequired == null;
        String prev = "";
        for (String word : name.split("(?<=[a-z0-9])(?=[A-Z])|[_\\-.\\s]+")) {
            String w = word.toLowerCase(Locale.ROOT);
            if (NEVER.contains(w)) {
                return false;
            }
            if (purpose.words.contains(w) && !prev.equals("per")) {
                hit = true;
            }
            if (purpose.alsoRequired != null && purpose.alsoRequired.contains(w)) {
                also = true;
            }
            prev = w;
        }
        return hit && also;
    }
}
