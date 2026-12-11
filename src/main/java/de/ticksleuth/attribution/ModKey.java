package de.ticksleuth.attribution;

import java.util.List;

/**
 * Eine Mod (bzw. Mod-Gruppe), der Messzeiten zugeordnet werden.
 * Jar-in-Jar-Untermodule derselben Mod-Familie (z. B. c2me_opts_math in c2me) werden auf die Eltern-Mod abgebildet;
 * fremde mitgelieferte Mods (Bibliotheken wie Ponder in Create oder Chemica) bleiben eigene Mods mit {@link #bundledBy()}.
 *
 * @param id        Mod-ID der Gruppe, z. B. "create"; "minecraft" = Vanilla
 * @param name      Anzeigename aus der Mod-Datei, z. B. "Create" – sprachneutral, daher auch Teil von Schlüsseln
 *                  (Sampler-Töpfe "Mod: Create")
 * @param bundledBy bei mitgelieferten Mods die liefernden Mods (Anzeigenamen, sortiert), sonst leer
 */
public record ModKey(String id, String name, List<String> bundledBy) {

    public static final ModKey MINECRAFT = new ModKey("minecraft", "Minecraft (Vanilla)");
    public static final ModKey NEOFORGE = new ModKey("neoforge", "NeoForge");
    public static final ModKey UNKNOWN = new ModKey("?", "Unknown");
    /** Klassen des JDK (java.*, jdk.*, sun.* …). */
    public static final ModKey JAVA = new ModKey("java", "Java (JDK)");
    /** Bibliotheken außerhalb von Mods (fastutil, Guava, Netty, DataFixerUpper, LWJGL …). */
    public static final ModKey LIBRARY = new ModKey("lib", "Libraries");

    public ModKey {
        bundledBy = bundledBy == null ? List.of() : List.copyOf(bundledBy);
    }

    public ModKey(String id, String name) {
        this(id, name, List.of());
    }

    /** @return true, wenn die Mod nur mitgeliefert ist (Jar-in-Jar in einer fremden Mod, nicht einzeln installiert) */
    public boolean bundled() {
        return !bundledBy.isEmpty();
    }

    /**
     * Anzeigename in der aktuellen Sprache: "Unbekannt"/"Bibliotheken" übersetzt, mitgelieferte Mods mit Zusatz
     * ("Ponder (mitgeliefert von Chemica, Create)"); Mod-Namen selbst werden nie übersetzt. Für Schlüssel {@link #name()}
     * verwenden – dieser Text hängt von der Sprache ab.
     */
    public String displayName() {
        if (id.equals("?")) {
            return de.ticksleuth.i18n.L.tr("ticksleuth.mod.unknown");
        }
        if (id.equals("lib")) {
            return de.ticksleuth.i18n.L.tr("ticksleuth.mod.libraries");
        }
        if (!bundledBy.isEmpty()) {
            return de.ticksleuth.i18n.L.tr("ticksleuth.mod.bundled", name, de.ticksleuth.i18n.L.joinLimited(bundledBy, 2));
        }
        return name;
    }

    /** @return true für Vanilla und NeoForge */
    public boolean isPlatform() {
        return this.equals(MINECRAFT) || this.equals(NEOFORGE);
    }

    /** @return true für Vanilla, NeoForge, JDK, Bibliotheken und Unbekannt – also "keine Mod im engeren Sinn" */
    public boolean isInfrastructure() {
        return isPlatform() || this.equals(JAVA) || this.equals(LIBRARY) || this.equals(UNKNOWN);
    }
}
