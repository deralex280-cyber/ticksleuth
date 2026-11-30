package de.ticksleuth.analysis;

import de.ticksleuth.i18n.L;
import de.ticksleuth.instrument.Category;

import java.util.List;
import java.util.Set;

/**
 * Übersetzt Vanilla-Typen und Sampler-Teilsysteme in verständliche Begriffe (aktuelle Sprache) und liefert
 * passende Ratschläge ("Vorgaben für Phase 7": WAS als Teilsystem, keine Methodennamen als Hauptaussage).
 * Gilt für Typen jeder Mod gleich – Mod-Mobs bekommen die allgemeinen Mob-Texte.
 */
public final class VanillaExplainer {

    private static final Set<String> FLUIDS = Set.of("minecraft:water", "minecraft:flowing_water", "minecraft:lava",
            "minecraft:flowing_lava");
    private static final Set<String> REDSTONE = Set.of("minecraft:repeater", "minecraft:comparator", "minecraft:observer",
            "minecraft:redstone_torch", "minecraft:redstone_wall_torch", "minecraft:redstone_wire", "minecraft:piston",
            "minecraft:sticky_piston");

    private VanillaExplainer() {
    }

    /** Verständliche Bezeichnung eines Typs ("Villager-KI (Arbeitsplatz-, Bett- und Wegsuche)") in der aktuellen Sprache. */
    public static String describeType(String id, Category category) {
        String path = id.contains(":") ? id.substring(id.indexOf(':') + 1) : id;
        return switch (category) {
            case ENTITY -> switch (id) {
                case "minecraft:villager" -> L.tr("ticksleuth.type.villager");
                case "minecraft:item" -> L.tr("ticksleuth.type.item");
                case "minecraft:experience_orb" -> L.tr("ticksleuth.type.xp_orb");
                case "minecraft:minecart", "minecraft:hopper_minecart", "minecraft:chest_minecart" -> L.tr("ticksleuth.type.minecart");
                case "minecraft:armor_stand", "minecraft:item_frame" -> L.tr("ticksleuth.type.decoration", path);
                default -> L.tr("ticksleuth.type.mob", path);
            };
            case BLOCK_ENTITY -> switch (id) {
                case "minecraft:hopper" -> L.tr("ticksleuth.type.hopper");
                case "minecraft:furnace", "minecraft:blast_furnace", "minecraft:smoker" -> L.tr("ticksleuth.type.furnace");
                case "minecraft:mob_spawner" -> L.tr("ticksleuth.type.spawner");
                case "minecraft:beacon" -> L.tr("ticksleuth.type.beacon");
                case "minecraft:sculk_sensor", "minecraft:calibrated_sculk_sensor" -> L.tr("ticksleuth.type.sculk");
                default -> L.tr("ticksleuth.type.block_entity", path);
            };
            case BLOCK_RANDOM_TICK -> path.contains("leaves") ? L.tr("ticksleuth.type.random_leaves") : L.tr("ticksleuth.type.random", path);
            case BLOCK_SCHEDULED_TICK -> REDSTONE.contains(id) ? L.tr("ticksleuth.type.redstone", path)
                    : path.contains("leaves") ? L.tr("ticksleuth.type.leaf_decay") : L.tr("ticksleuth.type.scheduled", path);
            case FLUID_TICK -> FLUIDS.contains(id) ? L.tr("ticksleuth.type.fluids_vanilla") : L.tr("ticksleuth.type.fluids", path);
            case BLOCK_ENTITY_RENDER -> L.tr("ticksleuth.type.be_renderer", path);
            case ENTITY_RENDER -> L.tr("ticksleuth.type.entity_renderer", path);
            case PARTICLE -> L.tr("ticksleuth.type.particles", path);
        };
    }

    /** Ratschläge zu einem Typ, mildeste Lösung zuerst (leer, wenn nichts Spezielles bekannt ist), in der aktuellen Sprache. */
    public static List<String> adviceForType(String id, Category category) {
        if (id.equals("minecraft:villager")) {
            return List.of(L.tr("ticksleuth.advice.villager.reach"), L.tr("ticksleuth.advice.villager.spread"), L.tr("ticksleuth.advice.villager.cell"));
        }
        if (id.equals("minecraft:item")) {
            return List.of(L.tr("ticksleuth.advice.item.collect"), L.tr("ticksleuth.advice.item.outputs"));
        }
        if (id.equals("minecraft:experience_orb")) {
            return List.of(L.tr("ticksleuth.advice.xp"));
        }
        if (id.equals("minecraft:hopper")) {
            return List.of(L.tr("ticksleuth.advice.hopper.block"), L.tr("ticksleuth.advice.hopper.replace"));
        }
        if (REDSTONE.contains(id)) {
            return List.of(L.tr("ticksleuth.advice.redstone"));
        }
        if (FLUIDS.contains(id)) {
            return List.of(L.tr("ticksleuth.advice.fluids"));
        }
        if (category == Category.ENTITY) {
            return List.of(L.tr("ticksleuth.advice.mobs.fewer"), L.tr("ticksleuth.advice.mobs.unload"));
        }
        if (category == Category.BLOCK_ENTITY) {
            return List.of(L.tr("ticksleuth.advice.machines.off"), L.tr("ticksleuth.advice.machines.unload"));
        }
        return List.of();
    }

}
