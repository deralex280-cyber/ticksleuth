package de.ticksleuth.analysis;

import de.ticksleuth.attribution.ModKey;
import de.ticksleuth.attribution.ModResolver;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Welche Inhalte registriert eine Mod (Blöcke, Items, Entities, Block Entities)? Grundlage für die
 * Warnung bei der Empfehlung "Mod entfernen": Registrierte Inhalte verschwinden beim Entfernen aus der
 * Welt (auch aus Kisten und Maschinen). Gezählt wird über den Namensraum der Registry-IDs, zugeordnet
 * wie überall (Jar-in-Jar-Untermodule zur äußeren Mod). Die Registries sind nach dem Laden
 * eingefroren, daher ist das Lesen im Worker sicher; das Ergebnis wird einmal berechnet.
 */
public final class ModContent {

    /** Anzahl Einträge je Mod: {Blöcke, Items, Entity-Typen, Block-Entity-Typen}. */
    private static volatile Map<String, int[]> counts;

    private ModContent() {
    }

    /** Inhalte einer Mod. */
    public record Content(int blocks, int items, int entities, int blockEntities, int dimensions) {
        public boolean hasContent() {
            return blocks + items + entities + blockEntities + dimensions > 0;
        }
    }

    /**
     * @param dimensionIds alle Dimensions-IDs des Servers (für eigene Dimensionen) oder leer
     */
    public static Content of(ModKey mod, Collection<String> dimensionIds) {
        int[] c = counts().getOrDefault(mod.id(), new int[4]);
        int dims = 0;
        for (String id : dimensionIds) {
            int colon = id.indexOf(':');
            if (colon > 0 && ModResolver.byNamespace(id.substring(0, colon)).equals(mod)) {
                dims++;
            }
        }
        return new Content(c[0], c[1], c[2], c[3], dims);
    }

    /**
     * Warnung in Klartext für "Mod entfernen" oder Hinweis "gefahrlos entfernbar".
     */
    public static String removalText(ModKey mod, Collection<String> dimensionIds) {
        if (mod.bundled()) {
            return de.ticksleuth.i18n.L.tr("ticksleuth.removal.bundled", mod.name(), de.ticksleuth.i18n.L.joinLimited(mod.bundledBy(), 3));
        }
        Content c = of(mod, dimensionIds);
        if (!c.hasContent()) {
            return de.ticksleuth.i18n.L.tr("ticksleuth.removal.safe");
        }
        StringBuilder what = new StringBuilder();
        append(what, c.blocks(), "ticksleuth.removal.blocks");
        append(what, c.items(), "ticksleuth.removal.items");
        append(what, c.entities(), "ticksleuth.removal.entities");
        append(what, c.dimensions(), "ticksleuth.removal.dimensions");
        return de.ticksleuth.i18n.L.tr(c.dimensions() > 0 ? "ticksleuth.removal.warning_dims" : "ticksleuth.removal.warning", what);
    }

    /** Startprüfung (Worker): wie viele Mods registrieren eigene Inhalte? */
    public static void logSummary() {
        Map<String, int[]> c = counts();
        long withContent = c.values().stream().filter(v -> v[0] + v[1] + v[2] + v[3] > 0).count();
        int[] mc = c.getOrDefault("minecraft", new int[4]);
        de.ticksleuth.TickSleuth.LOGGER.debug("[TickSleuth] Mod contents detected: {} mods register blocks/items/entities (vanilla: {} blocks, "
                + "{} items, {} entity types) – basis of the warning for \"remove mod\".", withContent, mc[0], mc[1], mc[2]);
    }

    private static void append(StringBuilder sb, int n, String key) {
        if (n <= 0) {
            return;
        }
        if (sb.length() > 0) {
            sb.append(", ");
        }
        sb.append(de.ticksleuth.i18n.L.tr(key, n));
    }

    private static Map<String, int[]> counts() {
        Map<String, int[]> c = counts;
        if (c == null) {
            c = new HashMap<>();
            List<Registry<?>> regs = List.of(BuiltInRegistries.BLOCK, BuiltInRegistries.ITEM, BuiltInRegistries.ENTITY_TYPE,
                    BuiltInRegistries.BLOCK_ENTITY_TYPE);
            for (int i = 0; i < regs.size(); i++) {
                for (ResourceLocation id : regs.get(i).keySet()) {
                    String mod = ModResolver.byNamespace(id.getNamespace()).id();
                    c.computeIfAbsent(mod, k -> new int[4])[i]++;
                }
            }
            counts = c;
        }
        return c;
    }
}
