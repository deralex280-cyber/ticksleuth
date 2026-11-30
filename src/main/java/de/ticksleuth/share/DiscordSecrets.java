package de.ticksleuth.share;

import de.ticksleuth.TickSleuth;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Die Discord-Webhook-Adresse ist geheim wie ein Passwort. Sie steht in einer eigenen Datei
 * config/ticksleuth/discord.properties – NICHT in ticksleuth-common.toml, weil NeoForge die normale Config im Mod-Menü im
 * Klartext anzeigt. Sie erscheint nie in Chat, Log, Berichten oder Befehlen, überall nur gekürzt ({@link #mask}).
 * Die Datei wird bei jeder Nutzung neu gelesen (Fallback: Adresse von Hand eintragen, ohne Neustart).
 */
public final class DiscordSecrets {

    /** Nur echte Discord-Webhook-Adressen (discord.com/discordapp.com, auch canary/ptb, optional /v10, optional ?thread_id=). */
    private static final Pattern WEBHOOK = Pattern.compile(
            "^https://(?:(?:canary|ptb)\\.)?discord(?:app)?\\.com/api(?:/v\\d{1,2})?/webhooks/(\\d{17,21})/([A-Za-z0-9_-]{40,120})/?"
                    + "(?:\\?thread_id=\\d{17,21})?$");
    private static final String KEY_URL = "webhookUrl";
    private static final String KEY_CONSENT = "consentGiven";

    private DiscordSecrets() {
    }

    public static Path file() {
        return FMLPaths.CONFIGDIR.get().resolve("ticksleuth").resolve("discord.properties");
    }

    /** @return true, wenn der Text eine gültige Discord-Webhook-Adresse ist */
    public static boolean isValid(String url) {
        return url != null && WEBHOOK.matcher(url.trim()).matches();
    }

    /** Gekürzte Anzeige, z. B. "discord.com/…/abcd". */
    public static String mask(String url) {
        if (url == null || url.isBlank()) {
            return de.ticksleuth.i18n.L.tr("ticksleuth.share.mask.none");
        }
        Matcher m = WEBHOOK.matcher(url.trim());
        if (!m.matches()) {
            return de.ticksleuth.i18n.L.tr("ticksleuth.share.mask.invalid");
        }
        String token = m.group(2);
        return "discord.com/…/" + token.substring(token.length() - 4);
    }

    /** Wie {@link #mask}, aber für das Log immer englisch. */
    private static String logMask(String url) {
        try (de.ticksleuth.i18n.L.Scope ignored = de.ticksleuth.i18n.L.use(de.ticksleuth.i18n.Lang.EN)) {
            return mask(url);
        }
    }

    /** Entfernt die Adresse bzw. ihren Token aus beliebigem Text (Fehlermeldungen, bevor sie angezeigt werden). */
    public static String redact(String text, String url) {
        if (text == null || url == null || url.isBlank()) {
            return text;
        }
        String r = text.replace(url.trim(), mask(url));
        Matcher m = WEBHOOK.matcher(url.trim());
        if (m.matches()) {
            r = r.replace(m.group(2), "…");
        }
        return r;
    }

    public static synchronized String url() {
        String u = load().getProperty(KEY_URL, "").trim();
        return u.isEmpty() ? null : u;
    }

    public static synchronized boolean consentGiven() {
        return Boolean.parseBoolean(load().getProperty(KEY_CONSENT, "false"));
    }

    public static synchronized void setUrl(String url) throws IOException {
        Properties p = load();
        p.setProperty(KEY_URL, url == null ? "" : url.trim());
        save(p);
        TickSleuth.LOGGER.info("[TickSleuth] Discord webhook {} ({}).", url == null ? "removed" : "saved", logMask(url));
    }

    public static synchronized void setConsent(boolean given) throws IOException {
        Properties p = load();
        p.setProperty(KEY_CONSENT, Boolean.toString(given));
        save(p);
    }

    /** Legt die Datei mit Erklärung an, falls sie fehlt (für das Eintragen von Hand). */
    public static synchronized void ensureFile() {
        if (!Files.exists(file())) {
            try {
                save(new Properties());
            } catch (IOException e) {
                TickSleuth.LOGGER.debug("[TickSleuth] discord.properties could not be created: {}", e.toString());
            }
        }
    }

    /** @return Zeilennummer der Zeile "webhookUrl=" (für die Anleitung) */
    public static int urlLine() {
        return 6;
    }

    private static Properties load() {
        Properties p = new Properties();
        Path f = file();
        if (Files.isRegularFile(f)) {
            try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
                p.load(r);
            } catch (IOException e) {
                TickSleuth.LOGGER.warn("[TickSleuth] discord.properties not readable: {}", e.toString());
            }
        }
        return p;
    }

    /** Feste Reihenfolge, damit die Zeile "webhookUrl=" immer Zeile 6 ist. */
    private static void save(Properties p) throws IOException {
        Path f = file();
        Files.createDirectories(f.getParent());
        try (Writer w = Files.newBufferedWriter(f, StandardCharsets.UTF_8)) {
            // Phase 10, Teil B: englisch (wie alle Config-Dateien); genau 4 Kommentarzeilen + Leerzeile, damit die Adresse in Zeile 6 steht
            w.write("# TickSleuth - Discord webhook (SECRET like a password: do not share this file, do not commit it to Git)\n");
            w.write("# Set up in game: /ticksleuth share setup (reads the address from the clipboard).\n");
            w.write("# By hand: paste the webhook address from Discord directly after 'webhookUrl=' (one line, no spaces).\n");
            w.write("# Remove: /ticksleuth share off or delete the address here.\n");
            w.write("\n");
            w.write(KEY_URL + "=" + escape(p.getProperty(KEY_URL, "")) + "\n");
            w.write(KEY_CONSENT + "=" + p.getProperty(KEY_CONSENT, "false") + "\n");
        }
    }

    /** Properties-Escape für ':' und '=' ist beim Lesen tolerant; nur Backslashes verdoppeln. */
    private static String escape(String v) {
        return v.replace("\\", "\\\\");
    }
}
