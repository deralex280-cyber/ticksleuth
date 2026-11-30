package de.ticksleuth.report;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Gespeicherte Berichte finden und lesen (Phase 8): lag_*.json (Lag- und manuelle Analysen) und normal_*.json
 * (Normal-Stichproben). Kurzformen "latest" und "previous". Dazu der Datei-Link für den Chat.
 */
public final class ReportFiles {

    private ReportFiles() {
    }

    /** @return config/ticksleuth */
    public static Path baseDir() {
        return FMLPaths.CONFIGDIR.get().resolve("ticksleuth");
    }

    /** @return config/ticksleuth/exports */
    public static Path exportDir() {
        return baseDir().resolve("exports");
    }

    /** Zeitstempel-Teil des Namens (lag_2026-…_server_x.json → 2026-…) zum Sortieren. */
    public static String stamp(Path p) {
        String n = p.getFileName().toString();
        int i = n.indexOf('_');
        return i >= 0 ? n.substring(i + 1) : n;
    }

    /**
     * @param prefixes z. B. "lag_", "normal_"
     * @return Berichte, neueste zuerst
     */
    public static List<Path> list(String... prefixes) {
        Path dir = LagReportWriter.reportDir();
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(p -> {
                String n = p.getFileName().toString();
                if (!n.endsWith(".json")) {
                    return false;
                }
                for (String pre : prefixes) {
                    if (n.startsWith(pre)) {
                        return true;
                    }
                }
                return false;
            }).sorted(Comparator.comparing(ReportFiles::stamp).reversed()).toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** @return alle Namen (ohne .json) für die Tab-Vervollständigung */
    public static List<String> names() {
        List<String> out = new ArrayList<>();
        for (Path p : list("lag_", "normal_")) {
            String n = p.getFileName().toString();
            out.add(n.substring(0, n.length() - 5));
        }
        return out;
    }

    /**
     * Löst einen Namen auf. "latest"/"previous" = neuester bzw. zweitneuester Bericht aus {@code pool}.
     *
     * @return Pfad oder null
     */
    public static Path resolve(String name, List<Path> pool) {
        if (name.equalsIgnoreCase("latest") || name.equalsIgnoreCase("neuester")) {
            return pool.isEmpty() ? null : pool.get(0);
        }
        if (name.equalsIgnoreCase("previous") || name.equalsIgnoreCase("vorheriger")) {
            return pool.size() < 2 ? null : pool.get(1);
        }
        String file = name.endsWith(".json") ? name : name + ".json";
        if (file.contains("/") || file.contains("\\") || file.contains("..")) {
            return null;
        }
        Path p = LagReportWriter.reportDir().resolve(file);
        return Files.isRegularFile(p) ? p : null;
    }

    public static JsonObject read(Path p) throws IOException {
        try (Reader r = Files.newBufferedReader(p, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(r).getAsJsonObject();
        }
    }

    /** Pfad relativ zum Spielordner (für die Anzeige, ohne Benutzernamen). */
    public static String display(Path p) {
        Path game = FMLPaths.GAMEDIR.get().toAbsolutePath().normalize();
        Path abs = p.toAbsolutePath().normalize();
        return (abs.startsWith(game) ? game.relativize(abs) : abs).toString().replace('\\', '/');
    }

    /**
     * Link auf eine erzeugte Datei: im Einzelspieler anklickbar (öffnet sie über den Client-Befehl
     * /ticksleuthopen im Browser), auf einem Dedicated Server nur der Pfad (die Datei liegt auf dem Server).
     */
    public static MutableComponent link(CommandSourceStack src, Path file, String label) {
        String rel = baseDir().toAbsolutePath().normalize().relativize(file.toAbsolutePath().normalize()).toString().replace('\\', '/');
        if (src.getServer().isDedicatedServer()) {
            return Component.literal(display(file)).withStyle(ChatFormatting.AQUA).withStyle(s -> s.withClickEvent(
                    new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, display(file))).withHoverEvent(new HoverEvent(
                    HoverEvent.Action.SHOW_TEXT, Component.literal(de.ticksleuth.i18n.L.tr("ticksleuth.export.link_server")))));
        }
        return Component.literal("[" + label + "]").withStyle(ChatFormatting.AQUA, ChatFormatting.UNDERLINE).withStyle(s -> s
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ticksleuthopen " + rel))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(de.ticksleuth.i18n.L.tr("ticksleuth.export.link_open", display(file))))));
    }

}
