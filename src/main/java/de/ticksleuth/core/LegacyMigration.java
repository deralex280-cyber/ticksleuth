package de.ticksleuth.core;

import de.ticksleuth.TickSleuth;
import net.neoforged.fml.loading.FMLPaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;

/**
 * Phase 10: Übernahme der Daten der Vorgängerversion (Name bis Phase 10: "LagLens", Mod-ID "laglens").
 * <p>
 * Kopiert einmalig config/laglens-common.toml → config/ticksleuth-common.toml, config/laglens-client.toml →
 * config/ticksleuth-client.toml und den Ordner config/laglens/ (Berichte, Basislinien, Exporte, Mob-Diagnosen, Selbsttests,
 * discord.properties) nach config/ticksleuth/. Es wird nur kopiert, nie gelöscht oder überschrieben; vorhandene Zieldateien
 * bleiben unangetastet. Danach markiert eine Datei im neuen Ordner die Übernahme als erledigt – sonst kämen später gelöschte
 * Berichte bei jedem Start wieder zurück.
 * <p>
 * Läuft im Mod-Konstruktor, also bevor NeoForge die Config-Dateien liest. Inhalte (z. B. die Webhook-Adresse) werden nie
 * geloggt, nur die Anzahl der Dateien.
 */
public final class LegacyMigration {

    private static final String OLD_ID = "laglens";
    private static final String MARKER = ".uebernommen-von-laglens";

    private LegacyMigration() {
    }

    public static void run() {
        Path cfg = FMLPaths.CONFIGDIR.get();
        Path oldDir = cfg.resolve(OLD_ID);
        Path newDir = cfg.resolve(TickSleuth.MODID);
        Path marker = newDir.resolve(MARKER);
        List<String[]> files = List.of(
                new String[]{OLD_ID + "-common.toml", TickSleuth.MODID + "-common.toml"},
                new String[]{OLD_ID + "-client.toml", TickSleuth.MODID + "-client.toml"});
        try {
            if (Files.exists(marker)) {
                return;
            }
            boolean anyOld = Files.isDirectory(oldDir);
            for (String[] f : files) {
                anyOld |= Files.isRegularFile(cfg.resolve(f[0]));
            }
            if (!anyOld) {
                return; // keine Vorgängerversion – nichts zu tun
            }
            int[] count = new int[3]; // kopiert, schon vorhanden, Fehler
            for (String[] f : files) {
                copyIfMissing(cfg.resolve(f[0]), cfg.resolve(f[1]), count);
            }
            if (Files.isDirectory(oldDir)) {
                try (Stream<Path> walk = Files.walk(oldDir)) {
                    for (Path p : (Iterable<Path>) walk::iterator) {
                        if (Files.isRegularFile(p)) {
                            copyIfMissing(p, newDir.resolve(oldDir.relativize(p).toString()), count);
                        }
                    }
                }
            }
            if (count[2] == 0) {
                Files.createDirectories(newDir);
                Files.writeString(marker, "Data of the previous version LagLens taken over on " + Instant.now()
                        + ".\nThe old files (config/laglens/, config/laglens-*.toml) were not changed and can be deleted"
                        + " once everything works.\n", StandardCharsets.UTF_8);
            }
            TickSleuth.LOGGER.info("[TickSleuth] Data of the previous version LagLens taken over: {} files copied, {} already present{}"
                            + " – the old files stay unchanged.", count[0], count[1],
                    count[2] > 0 ? ", " + count[2] + " errors (retried at the next start)" : "");
        } catch (IOException | RuntimeException e) {
            TickSleuth.LOGGER.warn("[TickSleuth] Taking over the LagLens data failed: {}", e.toString());
        }
    }

    private static void copyIfMissing(Path from, Path to, int[] count) {
        if (!Files.isRegularFile(from)) {
            return;
        }
        if (Files.exists(to)) {
            count[1]++;
            return;
        }
        try {
            Files.createDirectories(to.getParent());
            Files.copy(from, to, StandardCopyOption.COPY_ATTRIBUTES);
            count[0]++;
        } catch (IOException e) {
            count[2]++;
            TickSleuth.LOGGER.warn("[TickSleuth] File not taken over ({}): {}", from.getFileName(), e.getClass().getSimpleName());
        }
    }
}
