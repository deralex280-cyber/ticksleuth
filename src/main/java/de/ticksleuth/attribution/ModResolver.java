package de.ticksleuth.attribution;

import de.ticksleuth.TickSleuth;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModFileInfo;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.locating.IModFile;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ordnet Namespaces, Mod-IDs, Klassen und Java-Module einer {@link ModKey Mod} zu.
 * <p>
 * <b>Gruppierung (Jar-in-Jar):</b> Eine mitgelieferte Mod-Datei gehört nur dann zu ihrer Eltern-Datei, wenn sie zur selben
 * Mod-Familie gehört (Mod-ID bis zum ersten "_" gleich: c2me_opts_math in c2me, fabric_api_base in fabric_api). Fremde
 * mitgelieferte Mods – meist Bibliotheken wie Ponder in Create, Architectury in DragonLib – bleiben eigene Mods und werden
 * mit {@link ModKey#bundledBy()} gekennzeichnet ("Ponder (mitgeliefert von Chemica, Create)"). Bis 1.0.0 ging alles an die
 * äußerste Eltern-Mod: Liefern mehrere Mods dieselbe Bibliothek mit, lädt NeoForge nur die neueste Kopie – und deren
 * zufälliger Lieferant bekam die Zeit aller Nutzer der Bibliothek (Spielerbericht: Chemica bekam Creates Ponder-Zeit).
 * Eigenständige Addons mit ähnlichem Namen (create_new_age) bleiben eigene Mods – nach Namenspräfix wird nur innerhalb
 * einer Jar-in-Jar-Kette gruppiert.
 * <p>
 * Die Tabellen werden einmal nach dem Mod-Laden aufgebaut ({@link #init()}); alle Abfragen danach
 * sind thread-sicher und werden in {@link ConcurrentHashMap}s gecacht.
 */
public final class ModResolver {

    /** Mod-ID → Gruppe (nach init unveränderlich). */
    private static volatile Map<String, ModKey> modGroups = Map.of();
    /** Java-Paket → Gruppe (für Klassen, Stack-Frames, Mixin-Klassen). */
    private static volatile Map<String, ModKey> packageGroups = Map.of();
    /** Anzeigename (sprachneutral) → mitgelieferte Mod, für die Anzeige von Sampler-Töpfen. */
    private static volatile Map<String, ModKey> bundledNames = Map.of();

    private static final ConcurrentHashMap<String, ModKey> NAMESPACE_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, ModKey> CLASS_CACHE = new ConcurrentHashMap<>();

    private ModResolver() {
    }

    /** Baut die Zuordnungstabellen auf. Nach FMLLoadCompleteEvent aufrufen (ModList vollständig). */
    public static void init() {
        long start = System.nanoTime();
        List<IModFileInfo> files = ModList.get().getModFiles();
        Map<String, ModKey> groups = new HashMap<>();
        Map<String, ModKey> packages = new HashMap<>();
        Map<String, ModKey> bundled = new HashMap<>();
        JarJar jij = JarJar.read(files);
        Map<IModFile, ModKey> memo = new HashMap<>();
        int grouped = 0;
        for (IModFileInfo fileInfo : files) {
            IModFile file = fileInfo.getFile();
            ModKey fileKey = keyOf(file, memo, jij, 0);
            for (IModInfo mod : fileInfo.getMods()) {
                ModKey own = new ModKey(mod.getModId(), mod.getDisplayName(), fileKey != null ? fileKey.bundledBy() : List.of());
                // Untermodul derselben Familie → Gruppe der Eltern-Mod; sonst jede Mod der Datei eigenständig
                ModKey target = fileKey != null && isSubModule(file) ? fileKey : own;
                if (!target.id().equals(own.id())) {
                    grouped++;
                }
                if (target.bundled()) {
                    bundled.putIfAbsent(target.name(), target);
                }
                groups.put(mod.getModId(), fixedPlatform(mod.getModId(), target));
            }
            if (fileKey == null) {
                continue;
            }
            try {
                var jar = file.getSecureJar();
                for (String pkg : jar.moduleDataProvider().descriptor().packages()) {
                    packages.putIfAbsent(pkg, fileKey);
                }
            } catch (RuntimeException e) {
                TickSleuth.LOGGER.debug("[TickSleuth] Cannot read packages of {}", file.getFileName(), e);
            }
        }
        modGroups = Map.copyOf(groups);
        packageGroups = Map.copyOf(packages);
        bundledNames = Map.copyOf(bundled);
        NAMESPACE_CACHE.clear();
        CLASS_CACHE.clear();
        TickSleuth.LOGGER.debug("[TickSleuth] Mod attribution ready: {} mods ({} grouped as sub-mods, {} bundled by other mods), "
                        + "{} packages, {} ms.", groups.size(), grouped, bundled.size(), packages.size(),
                (System.nanoTime() - start) / 1_000_000L);
        for (ModKey b : bundled.values()) {
            TickSleuth.LOGGER.debug("[TickSleuth] Bundled mod: {} ({}) shipped by {}", b.name(), b.id(), b.bundledBy());
        }
    }

    /** Vanilla und NeoForge liegen in der Entwicklungsumgebung in derselben Datei – fest trennen. */
    private static ModKey fixedPlatform(String modId, ModKey fallback) {
        return switch (modId) {
            case "minecraft" -> ModKey.MINECRAFT;
            case "neoforge" -> ModKey.NEOFORGE;
            default -> fallback;
        };
    }

    /** Mod-Familie: Mod-ID bis zum ersten "_" ("c2me_opts_math" → "c2me", "fabric_api_base" → "fabric"). */
    static String family(String modId) {
        int u = modId.indexOf('_');
        return u > 0 ? modId.substring(0, u) : modId;
    }

    private static IModFile parentOf(IModFile file) {
        try {
            return file.getDiscoveryAttributes().parent();
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static IModInfo firstMod(IModFile file) {
        IModFileInfo info = file != null ? file.getModFileInfo() : null;
        return info == null || info.getMods().isEmpty() ? null : info.getMods().get(0);
    }

    /** Jar-in-Jar-Datei derselben Familie wie ihre Eltern-Datei (gehört zur Eltern-Mod). */
    private static boolean isSubModule(IModFile file) {
        IModFile parent = parentOf(file);
        IModInfo own = firstMod(file);
        IModInfo up = firstMod(parent);
        return own != null && up != null && family(own.getModId()).equals(family(up.getModId()));
    }

    /**
     * Schlüssel einer Datei (gilt für ihre Pakete): eigenständige Datei → ihre erste Mod; Untermodul derselben Familie →
     * Schlüssel der Eltern-Datei; fremde mitgelieferte Mod → eigene Mod mit den liefernden Mods.
     *
     * @return null, wenn die Datei keine Mod enthält
     */
    private static ModKey keyOf(IModFile file, Map<IModFile, ModKey> memo, JarJar jij, int depth) {
        if (memo.containsKey(file)) {
            return memo.get(file);
        }
        IModInfo first = firstMod(file);
        ModKey key = null;
        if (first != null) {
            IModFile parent = parentOf(file);
            if (parent == null || firstMod(parent) == null || depth > 8) {
                key = new ModKey(first.getModId(), first.getDisplayName());
            } else if (isSubModule(file)) {
                ModKey up = keyOf(parent, memo, jij, depth + 1);
                key = up != null ? up : new ModKey(first.getModId(), first.getDisplayName());
            } else {
                Set<String> by = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
                for (IModFile shipper : jij.shippersOf(file, parent)) {
                    ModKey s = keyOf(shipper, memo, jij, depth + 1);
                    if (s != null && !s.id().equals(first.getModId())) {
                        by.add(s.name());
                    }
                }
                if (by.isEmpty()) {
                    ModKey up = keyOf(parent, memo, jij, depth + 1);
                    if (up != null) {
                        by.add(up.name());
                    }
                }
                key = new ModKey(first.getModId(), first.getDisplayName(), List.copyOf(by));
            }
        }
        memo.put(file, key);
        return key;
    }

    /**
     * Jar-in-Jar-Metadaten aller geladenen Mod-Dateien (META-INF/jarjar/metadata.json): welche Dateien liefern welches
     * Artefakt (group:artifact) mit – auch Kopien, die NeoForge nicht geladen hat, weil eine neuere Kopie aus einer anderen Mod
     * gewählt wurde. Nur gelesen; Fehler einzelner Dateien werden übersprungen.
     */
    private record JarJar(Map<IModFile, Map<String, String>> innerArtifacts, Map<String, List<IModFile>> shippers) {

        static JarJar read(List<IModFileInfo> files) {
            Map<IModFile, Map<String, String>> inner = new HashMap<>();
            Map<String, List<IModFile>> shippers = new HashMap<>();
            for (IModFileInfo info : files) {
                IModFile f = info.getFile();
                try {
                    Path meta = f.findResource("META-INF", "jarjar", "metadata.json");
                    if (meta == null || !Files.isRegularFile(meta)) {
                        continue;
                    }
                    JsonObject root = JsonParser.parseString(Files.readString(meta, StandardCharsets.UTF_8)).getAsJsonObject();
                    Map<String, String> byFile = new HashMap<>();
                    for (JsonElement e : root.getAsJsonArray("jars")) {
                        JsonObject j = e.getAsJsonObject();
                        JsonObject id = j.getAsJsonObject("identifier");
                        String artifact = id.get("group").getAsString() + ":" + id.get("artifact").getAsString();
                        String path = j.get("path").getAsString();
                        byFile.put(path.substring(path.lastIndexOf('/') + 1), artifact);
                        List<IModFile> list = shippers.computeIfAbsent(artifact, k -> new ArrayList<>());
                        if (!list.contains(f)) {
                            list.add(f);
                        }
                    }
                    inner.put(f, byFile);
                } catch (IOException | RuntimeException e) {
                    TickSleuth.LOGGER.debug("[TickSleuth] Cannot read Jar-in-Jar metadata of {}: {}", f.getFileName(), e.toString());
                }
            }
            return new JarJar(inner, shippers);
        }

        /** Alle Dateien, die dasselbe Artefakt wie {@code file} mitliefern (mindestens die Eltern-Datei). */
        List<IModFile> shippersOf(IModFile file, IModFile parent) {
            Map<String, String> byFile = innerArtifacts.get(parent);
            String artifact = byFile != null ? byFile.get(fileName(file)) : null;
            List<IModFile> list = artifact != null ? shippers.get(artifact) : null;
            return list != null ? list : List.of(parent);
        }

        private static String fileName(IModFile file) {
            String n = file.getFileName();
            int slash = Math.max(n.lastIndexOf('/'), n.lastIndexOf('\\'));
            return slash >= 0 ? n.substring(slash + 1) : n;
        }
    }

    /** @return die mitgelieferte Mod mit diesem Anzeigenamen (sprachneutral) oder null */
    public static ModKey bundledByName(String name) {
        return name != null ? bundledNames.get(name) : null;
    }

    /** @return die Gruppe einer Mod-ID (unbekannte IDs werden als eigene Mod behandelt) */
    public static ModKey byModId(String modId) {
        ModKey key = modGroups.get(modId);
        return key != null ? key : fixedPlatform(modId, new ModKey(modId, modId));
    }

    /**
     * Ordnet einen Registry-Namespace (z. B. aus "create:belt") einer Mod zu. Namespaces, die
     * keiner geladenen Mod gehören (z. B. Datapacks), werden mit dem Zusatz "(Namespace)" geführt.
     */
    public static ModKey byNamespace(String namespace) {
        ModKey cached = NAMESPACE_CACHE.get(namespace);
        if (cached != null) {
            return cached;
        }
        ModKey key = modGroups.get(namespace);
        if (key == null) {
            key = fixedPlatform(namespace, new ModKey(namespace, namespace + " (Namespace)"));
        }
        NAMESPACE_CACHE.put(namespace, key);
        return key;
    }

    /** Ordnet eine Klasse (voll qualifizierter Name) über ihr Paket einer Mod zu. */
    public static ModKey byClassName(String className) {
        ModKey cached = CLASS_CACHE.get(className);
        if (cached != null) {
            return cached;
        }
        ModKey key = resolvePackage(className);
        CLASS_CACHE.put(className, key);
        return key;
    }

    private static ModKey resolvePackage(String className) {
        if (className.startsWith("net.minecraft.") || className.startsWith("com.mojang.")) {
            return ModKey.MINECRAFT;
        }
        if (className.startsWith("net.neoforged.")) {
            return ModKey.NEOFORGE;
        }
        String pkg = className;
        int dot = pkg.lastIndexOf('.');
        Map<String, ModKey> packages = packageGroups;
        while (dot > 0) {
            pkg = pkg.substring(0, dot);
            ModKey key = packages.get(pkg);
            if (key != null) {
                return key;
            }
            dot = pkg.lastIndexOf('.');
        }
        return ModKey.UNKNOWN;
    }

    /** @return true, wenn eine Mod mit dieser ID geladen ist */
    public static boolean isModId(String modId) {
        return modGroups.containsKey(modId);
    }

    /**
     * Ordnet eine Klasse für Stack-Frames zu: JDK-Klassen → {@link ModKey#JAVA}, Klassen ohne
     * Mod-Datei → {@link ModKey#LIBRARY}, sonst wie {@link #byClassName(String)}.
     */
    public static ModKey byFrameClass(String className) {
        if (className.startsWith("java.") || className.startsWith("javax.") || className.startsWith("jdk.")
                || className.startsWith("sun.") || className.startsWith("com.sun.")) {
            return ModKey.JAVA;
        }
        ModKey key = byClassName(className);
        return key.equals(ModKey.UNKNOWN) ? ModKey.LIBRARY : key;
    }

    /** @return alle bekannten Gruppen (für Befehls-Vorschläge) */
    public static List<ModKey> allGroups() {
        return modGroups.values().stream().distinct().sorted((a, b) -> a.id().compareTo(b.id())).toList();
    }
}
