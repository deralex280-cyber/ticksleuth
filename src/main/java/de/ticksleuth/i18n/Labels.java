package de.ticksleuth.i18n;

/**
 * Anzeigenamen für interne, sprachunabhängige Kennungen (Phase 10, Teil B).
 * <p>
 * Der Sampler und die Auswertung arbeiten mit festen englischen Kennungen (z. B. Topf {@code "Vanilla: pathfinding"},
 * Thread-Gruppe {@code "Vanilla workers"}, Wartegrund {@code "chunk_load"}). Sie stehen so auch in den JSON-Berichten.
 * Angezeigt werden sie erst hier in der Sprache des Empfängers. Unbekannte Kennungen (z. B. aus Berichten älterer Versionen)
 * erscheinen unverändert.
 */
public final class Labels {

    /** Topf-Präfixe (sprachunabhängig, auch in den JSON-Berichten). */
    public static final String MOD = "Mod: ";
    public static final String VANILLA = "Vanilla: ";
    public static final String NEOFORGE = "NeoForge: ";
    public static final String WAIT = "Wait: ";
    /** Topf für Samples ohne erkennbare Ursache. */
    public static final String UNATTRIBUTED = "unattributed";

    private Labels() {
    }

    /** Teilsystem von Vanilla/NeoForge, z. B. "pathfinding" → "Pfadfindung". */
    public static String subsystem(String id) {
        if (id == null) {
            return "";
        }
        String key = "ticksleuth.subsystem." + id;
        return L.has(key) ? L.tr(key) : id;
    }

    /** Wartegrund, z. B. "chunk_load" → "Chunk laden/generieren"; "in Klasse#methode" → "Warten in Klasse#methode". */
    public static String waitReason(String id) {
        if (id == null) {
            return "";
        }
        if (id.startsWith("in ")) {
            return L.tr("ticksleuth.wait.in", id.substring(3));
        }
        String key = "ticksleuth.wait." + id;
        return L.has(key) ? L.tr(key) : id;
    }

    /** Verursacher-Topf des Samplers ("Mod: Create", "Vanilla: pathfinding", "Wait: chunk_load", "unattributed"). */
    public static String bucket(String id) {
        if (id == null) {
            return "";
        }
        if (id.equals(UNATTRIBUTED)) {
            return L.tr("ticksleuth.bucket.unattributed");
        }
        if (id.startsWith(VANILLA)) {
            return VANILLA + subsystem(id.substring(VANILLA.length()));
        }
        if (id.startsWith(NEOFORGE)) {
            return NEOFORGE + subsystem(id.substring(NEOFORGE.length()));
        }
        if (id.startsWith(WAIT)) {
            return L.tr("ticksleuth.bucket.wait", waitReason(id.substring(WAIT.length())));
        }
        if (id.startsWith(MOD)) {
            return MOD + modName(id.substring(MOD.length()));
        }
        return id;
    }

    /**
     * Mod-Name aus einem Sampler-Topf ("Mod: &lt;Name&gt;", sprachneutral) für die Anzeige: mitgelieferte Mods mit Zusatz
     * "(mitgeliefert von …)" in der aktuellen Sprache, alle anderen unverändert.
     */
    public static String modName(String name) {
        de.ticksleuth.attribution.ModKey key = de.ticksleuth.attribution.ModResolver.bundledByName(name);
        return key != null ? key.displayName() : name;
    }

    /** Thread-Gruppe ("Server thread", "Vanilla workers", "C2ME: c2me-worker-#", "… (worldgen)"). */
    public static String threadGroup(String id) {
        if (id == null) {
            return "";
        }
        if (id.endsWith(WORLDGEN_SUFFIX)) {
            return L.tr("ticksleuth.group.worldgen_suffix", id.substring(0, id.length() - WORLDGEN_SUFFIX.length()));
        }
        String key = switch (id) {
            case "Server thread" -> "ticksleuth.group.server";
            case "Render thread" -> "ticksleuth.group.render";
            case "Vanilla workers" -> "ticksleuth.group.vanilla_workers";
            case "Vanilla IO pool" -> "ticksleuth.group.vanilla_io";
            default -> null;
        };
        return key != null ? L.tr(key) : id;
    }

    /** Anhängsel für Threads, die anhand ihres Stacks als Weltgenerierung erkannt wurden. */
    public static final String WORLDGEN_SUFFIX = " (worldgen)";

    /** Zustand eines Mixins laut Mixin-Plugin ("active" bzw. "conflict:modid") in der aktuellen Sprache. */
    public static String mixinState(String prop) {
        if ("active".equals(prop)) {
            return L.tr("ticksleuth.cmd.system.mixin_active");
        }
        return prop != null && prop.startsWith("conflict:")
                ? L.tr("ticksleuth.cmd.system.mixin_conflict", prop.substring("conflict:".length())) : prop;
    }
}
