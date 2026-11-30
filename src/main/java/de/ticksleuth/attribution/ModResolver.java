package de.ticksleuth.attribution;

import de.ticksleuth.TickSleuth;
import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModFileInfo;
import net.neoforged.neoforgespi.language.IModInfo;
import net.neoforged.neoforgespi.locating.IModFile;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Ordnet Namespaces, Mod-IDs, Klassen und Java-Module einer {@link ModKey Mod} zu.
 * <p>
 * <b>Gruppierung:</b> Mods aus Jar-in-Jar-Dateien werden der Mod der äußeren Datei zugeordnet
 * (über {@code ModFileDiscoveryAttributes#parent()}). Beispiel: c2me_opts_math → c2me. Eigenständige
 * Addons mit ähnlichem Namen (create_new_age) bleiben bewusst eigene Mods – es wird nie nach
 * Namenspräfix gruppiert.
 * <p>
 * Die Tabellen werden einmal nach dem Mod-Laden aufgebaut ({@link #init()}); alle Abfragen danach
 * sind thread-sicher und werden in {@link ConcurrentHashMap}s gecacht.
 */
public final class ModResolver {

    /** Mod-ID → Gruppe (nach init unveränderlich). */
    private static volatile Map<String, ModKey> modGroups = Map.of();
    /** Java-Paket → Gruppe (für Klassen, Stack-Frames, Mixin-Klassen). */
    private static volatile Map<String, ModKey> packageGroups = Map.of();

    private static final ConcurrentHashMap<String, ModKey> NAMESPACE_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, ModKey> CLASS_CACHE = new ConcurrentHashMap<>();

    private ModResolver() {
    }

    /** Baut die Zuordnungstabellen auf. Nach FMLLoadCompleteEvent aufrufen (ModList vollständig). */
    public static void init() {
        long start = System.nanoTime();
        Map<String, ModKey> groups = new HashMap<>();
        Map<String, ModKey> packages = new HashMap<>();
        int grouped = 0;
        for (IModFileInfo fileInfo : ModList.get().getModFiles()) {
            IModFile file = fileInfo.getFile();
            ModKey group = groupFor(file);
            for (IModInfo mod : fileInfo.getMods()) {
                ModKey own = new ModKey(mod.getModId(), mod.getDisplayName());
                ModKey target = group != null ? group : own;
                if (!target.id().equals(own.id())) {
                    grouped++;
                }
                groups.put(mod.getModId(), fixedPlatform(mod.getModId(), target));
            }
            if (group == null && !fileInfo.getMods().isEmpty()) {
                group = new ModKey(fileInfo.getMods().get(0).getModId(), fileInfo.getMods().get(0).getDisplayName());
            }
            if (group == null) {
                continue;
            }
            try {
                var jar = file.getSecureJar();
                for (String pkg : jar.moduleDataProvider().descriptor().packages()) {
                    packages.putIfAbsent(pkg, group);
                }
            } catch (RuntimeException e) {
                TickSleuth.LOGGER.debug("[TickSleuth] Cannot read packages of {}", file.getFileName(), e);
            }
        }
        modGroups = Map.copyOf(groups);
        packageGroups = Map.copyOf(packages);
        NAMESPACE_CACHE.clear();
        CLASS_CACHE.clear();
        TickSleuth.LOGGER.debug("[TickSleuth] Mod attribution ready: {} mods ({} grouped as sub-mods), {} packages, {} ms.",
                groups.size(), grouped, packages.size(), (System.nanoTime() - start) / 1_000_000L);
    }

    /** Vanilla und NeoForge liegen in der Entwicklungsumgebung in derselben Datei – fest trennen. */
    private static ModKey fixedPlatform(String modId, ModKey fallback) {
        return switch (modId) {
            case "minecraft" -> ModKey.MINECRAFT;
            case "neoforge" -> ModKey.NEOFORGE;
            default -> fallback;
        };
    }

    /**
     * Ermittelt die Gruppe einer Datei: äußerste Eltern-Datei (Jar-in-Jar), deren erste Mod.
     *
     * @return die Gruppe der Eltern-Datei oder null, wenn die Datei keine Eltern-Mod hat
     */
    private static ModKey groupFor(IModFile file) {
        IModFile root = null;
        IModFile current = file;
        for (int depth = 0; depth < 8; depth++) {
            IModFile parent;
            try {
                parent = current.getDiscoveryAttributes().parent();
            } catch (RuntimeException e) {
                parent = null;
            }
            if (parent == null) {
                break;
            }
            root = parent;
            current = parent;
        }
        if (root == null || root.getModFileInfo() == null || root.getModFileInfo().getMods().isEmpty()) {
            return null;
        }
        IModInfo first = root.getModFileInfo().getMods().get(0);
        return new ModKey(first.getModId(), first.getDisplayName());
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
