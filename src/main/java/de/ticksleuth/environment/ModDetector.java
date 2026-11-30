package de.ticksleuth.environment;

import net.neoforged.fml.ModList;
import net.neoforged.neoforgespi.language.IModInfo;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Liest alle installierten Mods aus der {@link ModList} von NeoForge.
 */
final class ModDetector {

    private ModDetector() {
    }

    /** @return alle Mods (inkl. minecraft und neoforge), sortiert nach Mod-ID. */
    static List<ModEntry> detect() {
        List<ModEntry> result = new ArrayList<>();
        for (IModInfo info : ModList.get().getMods()) {
            String fileName;
            try {
                fileName = info.getOwningFile().getFile().getFileName();
            } catch (RuntimeException e) {
                fileName = "?";
            }
            result.add(new ModEntry(info.getModId(), info.getDisplayName(), info.getVersion().toString(), fileName));
        }
        result.sort(Comparator.comparing(ModEntry::modId));
        return List.copyOf(result);
    }
}
