package de.ticksleuth.environment;

/**
 * Eine installierte Mod, wie sie NeoForge über {@code ModList} / {@code IModInfo} meldet.
 *
 * @param modId       Mod-ID (z. B. "sodium")
 * @param displayName Anzeigename aus neoforge.mods.toml
 * @param version     Versionsstring
 * @param fileName    Dateiname der Mod-JAR (bei Mods aus der Entwicklungsumgebung ein Ordnername)
 */
public record ModEntry(String modId, String displayName, String version, String fileName) {
}
