package de.ticksleuth.attribution;

/**
 * Eine Mod (bzw. Mod-Gruppe), der Messzeiten zugeordnet werden.
 * Jar-in-Jar-Untermodule (z. B. c2me_opts_math) werden auf die Eltern-Mod (c2me) abgebildet.
 *
 * @param id          Mod-ID der Gruppe, z. B. "create"; "minecraft" = Vanilla
 * @param displayName Anzeigename, z. B. "Create"
 */
public record ModKey(String id, String displayName) {

    public static final ModKey MINECRAFT = new ModKey("minecraft", "Minecraft (Vanilla)");
    public static final ModKey NEOFORGE = new ModKey("neoforge", "NeoForge");
    public static final ModKey UNKNOWN = new ModKey("?", "Unknown");
    /** Klassen des JDK (java.*, jdk.*, sun.* …). */
    public static final ModKey JAVA = new ModKey("java", "Java (JDK)");
    /** Bibliotheken außerhalb von Mods (fastutil, Guava, Netty, DataFixerUpper, LWJGL …). */
    public static final ModKey LIBRARY = new ModKey("lib", "Libraries");

    /** Anzeigename; für "Unbekannt" und "Bibliotheken" in der aktuellen Sprache (Mod-Namen werden nie übersetzt). */
    @Override
    public String displayName() {
        if (id.equals("?")) {
            return de.ticksleuth.i18n.L.tr("ticksleuth.mod.unknown");
        }
        if (id.equals("lib")) {
            return de.ticksleuth.i18n.L.tr("ticksleuth.mod.libraries");
        }
        return displayName;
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
