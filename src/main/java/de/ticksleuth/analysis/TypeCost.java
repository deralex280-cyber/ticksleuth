package de.ticksleuth.analysis;

import de.ticksleuth.attribution.ModKey;
import de.ticksleuth.instrument.Category;

import java.util.List;

/**
 * Kosten eines einzelnen Typs (z. B. minecraft:villager als Entity, create:belt als Block Entity).
 *
 * @param id               Registry-ID
 * @param category         Art der Arbeit
 * @param mod              zugeordnete Mod
 * @param msPerTick        Ø Kosten pro Server-Tick in ms
 * @param instancesPerTick Ø Aufrufe pro Tick (≈ Anzahl tickender Instanzen)
 * @param microsPerCall    Ø Kosten pro Aufruf (≈ pro Instanz) in µs
 * @param maxMs            teuerster Einzelaufruf in ms
 * @param mixinMods        bei Vanilla-Typen: Mods, die per Mixin in die Klasse eingreifen
 */
public record TypeCost(String id, Category category, ModKey mod, double msPerTick, double instancesPerTick,
                       double microsPerCall, double maxMs, List<ModKey> mixinMods) {
}
