package de.ticksleuth.i18n;

import de.ticksleuth.TickSleuth;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * Eine Sprache von TickSleuth (Phase 10, Teil B). Englisch ist Standard und Rückfall, Deutsch ist dabei.
 * <p>
 * Weitere Sprachen kommen allein über eine Datei assets/ticksleuth/lang/&lt;code&gt;.json dazu: {@link #available()} findet alle
 * Sprachdateien der Mod beim ersten Aufruf selbst; /ticksleuth language und die Auswahl im Fenster bieten sie automatisch an.
 * Jede Sprache gibt es genau einmal ({@link #of}), deshalb ist der Vergleich mit {@code ==} erlaubt.
 */
public final class Lang {

    private static final Map<String, Lang> REGISTRY = new ConcurrentHashMap<>();

    public static final Lang EN = of("en_us");
    public static final Lang DE = of("de_de");

    private static volatile List<Lang> available;

    private final String code;
    private final Locale locale;

    private Lang(String code) {
        this.code = code;
        String[] p = code.split("_", 2);
        this.locale = p.length == 2 ? Locale.of(p[0], p[1].toUpperCase(Locale.ROOT)) : Locale.of(p[0]);
    }

    /** @return die (einzige) Sprache zu diesem Code, z. B. "de_de" */
    public static Lang of(String code) {
        return REGISTRY.computeIfAbsent(code.toLowerCase(Locale.ROOT), Lang::new);
    }

    /** Minecraft-Sprachcode, z. B. "en_us" (auch Name der Sprachdatei). */
    public String code() {
        return code;
    }

    /** Für Zahlen- und Datumsformat (Dezimalkomma im Deutschen). */
    public Locale locale() {
        return locale;
    }

    /** Sprachteil des Codes ("en", "de"). */
    public String language() {
        return locale.getLanguage();
    }

    /**
     * Kurzform für /ticksleuth language: der Sprachteil ("en", "de"); gibt es zwei Dateien derselben Sprache (z. B. pt_br und
     * pt_pt), der volle Code.
     */
    public String shortCode() {
        long same = available().stream().filter(l -> l.language().equals(language())).count();
        return same > 1 ? code : language();
    }

    /** Name der Sprache in ihr selbst ("English", "Deutsch") – aus der Sprachdatei, sonst der Code. */
    public String nativeName() {
        String n = L.tr(this, "ticksleuth.language.name");
        return n.equals("ticksleuth.language.name") ? code : n;
    }

    /** Alle Sprachen, für die TickSleuth eine Sprachdatei hat (Englisch zuerst). */
    public static List<Lang> available() {
        List<Lang> a = available;
        if (a == null) {
            synchronized (Lang.class) {
                a = available;
                if (a == null) {
                    a = discover();
                    available = a;
                }
            }
        }
        return a;
    }

    /** Sucht die Sprachdateien in der Mod-Datei (JAR bzw. Ordner im Dev-Lauf). */
    private static List<Lang> discover() {
        List<Lang> out = new ArrayList<>();
        out.add(EN);
        try {
            var info = net.neoforged.fml.ModList.get().getModFileById(TickSleuth.MODID);
            Path dir = info.getFile().findResource("assets", TickSleuth.MODID, "lang");
            try (Stream<Path> s = Files.list(dir)) {
                s.map(p -> p.getFileName().toString())
                        .filter(n -> n.matches("[a-z]{2,3}_[a-z0-9]{2,4}\\.json"))
                        .map(n -> of(n.substring(0, n.length() - 5)))
                        .filter(l -> l != EN)
                        .sorted((x, y) -> x.code.compareTo(y.code))
                        .forEach(out::add);
            }
        } catch (Throwable t) {
            // z. B. sehr früh beim Start oder ungewöhnliche Mod-Datei: die mitgelieferten Sprachen
            TickSleuth.LOGGER.debug("[TickSleuth] Language files not listable ({}), using en_us/de_de.", t.toString());
            out.add(DE);
        }
        return Collections.unmodifiableList(out);
    }

    /** @return die verfügbare Sprache mit genau diesem Code bzw. dieser Kurzform ("en", "de_de"), sonst null */
    public static Lang byCode(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String c = code.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        for (Lang l : available()) {
            if (l.code.equals(c) || l.shortCode().equals(c)) {
                return l;
            }
        }
        return null;
    }

    /**
     * Sprache zu einem Minecraft-Sprachcode des Spielers ("de_at", "en_gb" …) oder einem Config-Wert: genau diese Sprache, sonst
     * eine Datei derselben Sprache ("de_at" → de_de), sonst Englisch.
     */
    public static Lang fromCode(String code) {
        if (code == null || code.isBlank()) {
            return EN;
        }
        Lang exact = byCode(code);
        if (exact != null) {
            return exact;
        }
        String lang = code.trim().toLowerCase(Locale.ROOT).split("[_-]", 2)[0];
        for (Lang l : available()) {
            if (l.language().equals(lang)) {
                return l;
            }
        }
        return EN;
    }

    @Override
    public String toString() {
        return code;
    }
}
