package de.ticksleuth.report;

import com.google.gson.Gson;
import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Lang;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Erzeugt eigenständige HTML-Dateien (Phase 8): Vorlage aus assets/ticksleuth/report/ mit eingebettetem CSS/JS,
 * die Daten stehen als JSON in einem script-Block. Alles offline, keine externen Bibliotheken oder Schriften.
 * Phase 10, Teil B: Die Beschriftungen der Seite kommen als Wörterbuch (Schlüssel ticksleuth.html.*) in der Sprache des
 * Berichts dazu ({@code K('key')} in der Vorlage). Nur im TickSleuth-Worker aufrufen (Datei-Ein-/Ausgabe).
 */
public final class HtmlReport {

    private static final String MARK = "/*__TICKSLEUTH_DATA__*/null";
    private static final String I18N_MARK = "/*__TICKSLEUTH_I18N__*/null";
    private static final String PREFIX = "ticksleuth.html.";
    private static final String[] EXTRA_PREFIXES = {"ticksleuth.light.", "ticksleuth.confidence.", "ticksleuth.kind.",
            "ticksleuth.source.kind."};
    private static final Map<String, String> TEMPLATES = new ConcurrentHashMap<>();
    /** "language" steht in Berichten weit vorn (direkt nach den Versionsangaben). */
    private static final Pattern LANGUAGE = Pattern.compile("\"language\"\\s*:\\s*\"([a-z_]+)\"");

    private HtmlReport() {
    }

    /** @return gleiche Datei mit Endung .html */
    public static Path htmlPath(Path json) {
        String n = json.getFileName().toString();
        return json.resolveSibling((n.endsWith(".json") ? n.substring(0, n.length() - 5) : n) + ".html");
    }

    /** HTML-Ansicht eines gespeicherten JSON-Berichts (in dessen Sprache). */
    public static void writeFor(Path jsonReport, Path out) throws IOException {
        String json = Files.readString(jsonReport, StandardCharsets.UTF_8);
        write("report.html", json, languageOf(json), out);
    }

    /**
     * Sprache eines gespeicherten Berichts. Berichte vor Teil B (ohne Feld "language", auch LagLens) sind deutsch geschrieben.
     */
    public static Lang languageOf(String json) {
        Matcher m = LANGUAGE.matcher(json.length() > 4096 ? json.substring(0, 4096) : json);
        return m.find() ? Lang.fromCode(m.group(1)) : Lang.DE;
    }

    /**
     * @param template Name der Vorlage in assets/ticksleuth/report/
     * @param json     Daten (JSON-Text)
     * @param lang     Sprache der Beschriftungen
     */
    public static void write(String template, String json, Lang lang, Path out) throws IOException {
        Files.createDirectories(out.getParent());
        Files.writeString(out, render(template, json, lang), StandardCharsets.UTF_8);
    }

    /** @return fertige HTML-Seite als Text (z. B. als Discord-Anhang) */
    public static String render(String template, String json, Lang lang) throws IOException {
        String t = template(template);
        Map<String, String> dict = new java.util.TreeMap<>(L.withPrefix(lang, PREFIX));
        // Anzeigenamen der Ampel, Sicherheit, Art und Ticket-Quellen: dieselben Texte wie im Spiel (volle Schlüssel)
        for (String extra : EXTRA_PREFIXES) {
            L.withPrefix(lang, extra).forEach((k, v) -> dict.put(extra + k, v));
        }
        dict.put("_lang", lang.code());
        return t.replace(MARK, script(json)).replace(I18N_MARK, script(new Gson().toJson(dict)));
    }

    /** In einem script-Block darf "&lt;/" nicht vorkommen; U+2028/2029 sind in JS-Strings problematisch. */
    private static String script(String json) {
        return json.replace("</", "<\\/").replace("\u2028", "\\u2028").replace("\u2029", "\\u2029");
    }

    private static String template(String name) throws IOException {
        String cached = TEMPLATES.get(name);
        if (cached != null) {
            return cached;
        }
        try (InputStream in = HtmlReport.class.getResourceAsStream("/assets/ticksleuth/report/" + name)) {
            if (in == null) {
                throw new IOException("Template missing: " + name);
            }
            String t = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            if (!t.contains(MARK)) {
                throw new IOException("Template without data placeholder: " + name);
            }
            TEMPLATES.put(name, t);
            return t;
        }
    }
}
