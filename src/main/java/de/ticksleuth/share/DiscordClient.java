package de.ticksleuth.share;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.i18n.Lang;
import de.ticksleuth.i18n.Txt;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Sendet Nachrichten an einen Discord-Webhook (Execute Webhook, multipart/form-data mit payload_json und
 * files[n]). Asynchron mit Zeitlimit, eigener Daemon-Thread – das Spiel wartet nie darauf. Fehlermeldungen sind
 * verständlich und enthalten nie die Adresse.
 * <p>
 * Grenzen laut Discord-Doku (Stand 26.11.2026): Anhang höchstens 20 MiB pro Datei (seit 3.9.2026, vorher 10 MiB),
 * Embeds: Beschreibung 4096, Feldwert 1024, 25 Felder, zusammen 6000 Zeichen.
 */
public final class DiscordClient {

    /** 20 MiB laut Doku; mit Reserve für den Rest der Anfrage. */
    public static final long MAX_ATTACHMENT_BYTES = 19L * 1024 * 1024;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "TickSleuth-Discord");
        t.setDaemon(true);
        return t;
    });
    private static volatile HttpClient client;

    private DiscordClient() {
    }

    /** Ein Anhang. */
    public record Attachment(String fileName, String contentType, byte[] data) {
    }

    /**
     * Ergebnis eines Versands. {@code message} ist ein verzögerter Text: der Chat zeigt ihn in der Sprache des Spielers,
     * das Log englisch ({@link #logText()}).
     */
    public record Result(boolean ok, Txt message, double retryAfterSeconds) {
        public String logText() {
            return message.get(Lang.EN);
        }
    }

    private static HttpClient client() {
        HttpClient c = client;
        if (c == null) {
            c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).executor(EXECUTOR)
                    .followRedirects(HttpClient.Redirect.NEVER).build();
            client = c;
        }
        return c;
    }

    /**
     * @param url         Webhook-Adresse (wird nie ausgegeben)
     * @param payloadJson Nachricht (content/embeds/attachments)
     */
    public static CompletableFuture<Result> send(String url, JsonObject payloadJson, List<Attachment> files) {
        try {
            String boundary = "TickSleuth" + UUID.randomUUID().toString().replace("-", "");
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            part(body, boundary, "payload_json", null, "application/json", payloadJson.toString().getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i < files.size(); i++) {
                Attachment a = files.get(i);
                part(body, boundary, "files[" + i + "]", a.fileName(), a.contentType(), a.data());
            }
            body.write(("--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            if (!DiscordSecrets.isValid(url)) {
                return CompletableFuture.completedFuture(new Result(false, Txt.of("ticksleuth.discord.err.invalid_stored"), 0));
            }
            String target = url.trim() + (url.contains("?") ? "&" : "?") + "wait=true";
            // Nur für Entwickler-Tests (-Dticksleuth.discordTestBase=http://127.0.0.1:PORT): gleicher Pfad, anderer Host.
            // Ausschließlich lokale Adressen – so kann ein Webhook-Token nie an einen fremden Rechner gehen.
            String testBase = System.getProperty("ticksleuth.discordTestBase");
            if (testBase != null && isLoopback(testBase)) {
                target = testBase + target.substring(target.indexOf("/api/"));
            }
            HttpRequest req = HttpRequest.newBuilder(URI.create(target))
                    .timeout(Duration.ofSeconds(files.isEmpty() ? 20 : 60))
                    .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .header("User-Agent", "TickSleuth/" + TickSleuth.version())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                    .build();
            return client().sendAsync(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                    .thenApply(DiscordClient::interpret)
                    .exceptionally(t -> failure(t, url));
        } catch (RuntimeException | IOException e) {
            return CompletableFuture.completedFuture(failure(e, url));
        }
    }

    private static void part(ByteArrayOutputStream out, String boundary, String name, String fileName, String type, byte[] data)
            throws IOException {
        StringBuilder h = new StringBuilder("--").append(boundary).append("\r\n")
                .append("Content-Disposition: form-data; name=\"").append(name).append('"');
        if (fileName != null) {
            h.append("; filename=\"").append(fileName.replace("\"", "")).append('"');
        }
        h.append("\r\nContent-Type: ").append(type).append("\r\n\r\n");
        out.write(h.toString().getBytes(StandardCharsets.UTF_8));
        out.write(data);
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    private static Result interpret(HttpResponse<String> r) {
        int s = r.statusCode();
        if (s >= 200 && s < 300) {
            return new Result(true, Txt.of("ticksleuth.discord.sent"), 0);
        }
        String detail = "";
        double retry = 0;
        try {
            JsonObject o = JsonParser.parseString(r.body()).getAsJsonObject();
            if (o.has("message")) {
                detail = o.get("message").getAsString();
            }
            if (o.has("retry_after")) {
                retry = o.get("retry_after").getAsDouble();
            }
        } catch (RuntimeException ignored) {
            // kein JSON
        }
        if (retry == 0) {
            retry = r.headers().firstValue("Retry-After").map(v -> {
                try {
                    return Double.parseDouble(v);
                } catch (NumberFormatException e) {
                    return 0.0;
                }
            }).orElse(0.0);
        }
        Txt msg = switch (s) {
            case 401, 403, 404 -> Txt.of("ticksleuth.discord.err.unknown_webhook");
            case 413 -> Txt.of("ticksleuth.discord.err.too_large");
            case 429 -> Txt.of("ticksleuth.discord.err.rate_limit", Math.max(1, retry));
            case 400 -> detail.isEmpty() ? Txt.of("ticksleuth.discord.err.rejected") : Txt.of("ticksleuth.discord.err.rejected_detail", detail);
            default -> s >= 500 ? Txt.of("ticksleuth.discord.err.server", s)
                    : detail.isEmpty() ? Txt.of("ticksleuth.discord.err.status", s) : Txt.of("ticksleuth.discord.err.status_detail", s, detail);
        };
        return new Result(false, msg, retry);
    }

    private static Result failure(Throwable t, String url) {
        Throwable c = t instanceof CompletionException && t.getCause() != null ? t.getCause() : t;
        Txt msg;
        if (c instanceof HttpTimeoutException) {
            msg = Txt.of("ticksleuth.discord.err.timeout");
        } else if (c instanceof IOException) {
            msg = Txt.of("ticksleuth.discord.err.no_connection");
        } else {
            msg = Txt.of("ticksleuth.discord.err.failed", c.getClass().getSimpleName());
        }
        TickSleuth.LOGGER.warn("[TickSleuth] Discord send failed: {}", DiscordSecrets.redact(String.valueOf(c), url));
        return new Result(false, msg, 0);
    }

    /** true für http://127.0.0.1:PORT, http://localhost:PORT oder http://[::1]:PORT (Entwickler-Test-Umleitung). */
    private static boolean isLoopback(String base) {
        try {
            URI u = URI.create(base.trim());
            String h = u.getHost();
            return "http".equals(u.getScheme()) && h != null
                    && (h.equals("127.0.0.1") || h.equalsIgnoreCase("localhost") || h.equals("[::1]") || h.equals("::1"));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }
}
