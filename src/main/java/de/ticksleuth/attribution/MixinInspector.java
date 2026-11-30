package de.ticksleuth.attribution;

import de.ticksleuth.TickSleuth;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Findet heraus, welche Mods per Mixin in eine (Vanilla-)Klasse eingreifen – für Hinweise wie
 * "Vanilla-Code, aber durch Mixin von Mod X verändert" und für die Zuordnung von Mixin-Frames.
 * <p>
 * Liest ausschließlich aus dem Cache von Mixin ({@link ClassInfo#fromCache(String)}), lädt also
 * nichts nach und greift nicht in die laufende Transformation ein. Durchsucht wird die Klasse
 * selbst und ihre Oberklassen (z. B. Villager → AbstractVillager → AgeableMob → Mob → LivingEntity).
 * <p>
 * <b>Wichtig:</b> {@link ClassInfo#getAppliedMixins()} ist bei der <i>Zielklasse</i> leer – Mixin
 * trägt angewendete Mixins in die ClassInfo der Mixin-Klasse selbst ein (MixinInfo#postApply).
 * Die Liste der Mixins, die eine Klasse als Ziel haben, steht im privaten Feld {@code mixins}
 * (gefüllt beim Registrieren, ClassInfo#addMixin). Es wird einmalig per Reflection lesbar gemacht
 * (nur lesen); klappt das nicht, bleibt die Mixin-Erkennung ohne diese Liste.
 */
public final class MixinInspector {

    private static final ConcurrentHashMap<Class<?>, List<ModKey>> CACHE = new ConcurrentHashMap<>();
    private static final Field TARGETING_FIELD = targetingField();

    private MixinInspector() {
    }

    private static Field targetingField() {
        try {
            Field f = ClassInfo.class.getDeclaredField("mixins");
            f.setAccessible(true);
            return f;
        } catch (Throwable t) {
            TickSleuth.LOGGER.warn("[TickSleuth] Mixin targets not readable ({}); mixin attribution only via handler names.", t.toString());
            return null;
        }
    }

    /**
     * Selbsttest beim Start (Worker): zählt die Mixins in BlockBehaviour$BlockStateBase (dort hat
     * mindestens TickSleuth selbst eines) und schreibt das Ergebnis ins Log.
     */
    public static void selfCheck() {
        ClassInfo info = ClassInfo.fromCache("net/minecraft/world/level/block/state/BlockBehaviour$BlockStateBase");
        Collection<IMixinInfo> mixins = mixinsTargeting(info);
        Set<String> mods = new LinkedHashSet<>();
        for (IMixinInfo m : mixins) {
            ModKey k = modOf(m);
            mods.add(k != null ? k.id() : "?");
        }
        if (TARGETING_FIELD != null && !mixins.isEmpty()) {
            TickSleuth.LOGGER.debug("[TickSleuth] Mixin detection active: BlockStateBase has {} mixins from {} mods ({}).",
                    mixins.size(), mods.size(), String.join(", ", mods.stream().limit(12).toList())
                            + (mods.size() > 12 ? ", …" : ""));
        } else {
            TickSleuth.LOGGER.warn("[TickSleuth] Mixin detection limited: target list {} – attribution only via handler names.",
                    TARGETING_FIELD == null ? "not readable" : "empty");
        }
    }

    /**
     * @return alle Mixins, die diese Klasse als Ziel haben (leer, wenn keine oder nicht lesbar)
     */
    @SuppressWarnings("unchecked")
    public static Collection<IMixinInfo> mixinsTargeting(ClassInfo info) {
        if (info == null) {
            return List.of();
        }
        Set<IMixinInfo> out = new LinkedHashSet<>();
        if (TARGETING_FIELD != null) {
            try {
                Object v = TARGETING_FIELD.get(info);
                if (v instanceof Collection<?> c) {
                    // Mixin ändert die Menge evtl. gleichzeitig (Klassen werden noch transformiert):
                    // Kopie mit Wiederholung statt Sperre (Mixin selbst sperrt hier nicht)
                    Object[] copy = null;
                    for (int attempt = 0; attempt < 3 && copy == null; attempt++) {
                        try {
                            copy = c.toArray();
                        } catch (java.util.ConcurrentModificationException ignored) {
                            // erneut versuchen
                        }
                    }
                    if (copy != null) {
                        for (Object o : copy) {
                            if (o instanceof IMixinInfo m) {
                                out.add(m);
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
                // nur lesen; bei Problemen ohne diese Liste weiter
            }
        }
        try {
            out.addAll(info.getAppliedMixins());
        } catch (Throwable ignored) {
            // ältere Mixin-Versionen
        }
        return out;
    }

    /**
     * @return Mods (ohne Vanilla/NeoForge/TickSleuth), die Mixins in diese Klasse oder ihre
     * Oberklassen angewendet haben; leere Liste, wenn keine oder nicht ermittelbar
     */
    public static List<ModKey> mixinMods(Class<?> type) {
        if (type == null) {
            return List.of();
        }
        return CACHE.computeIfAbsent(type, MixinInspector::inspect);
    }

    private static List<ModKey> inspect(Class<?> type) {
        Set<ModKey> mods = new LinkedHashSet<>();
        try {
            String name = type.getName().replace('.', '/');
            for (int depth = 0; depth < 16 && name != null && !name.equals("java/lang/Object"); depth++) {
                ClassInfo info = ClassInfo.fromCache(name);
                if (info == null) {
                    break;
                }
                for (IMixinInfo mixin : mixinsTargeting(info)) {
                    ModKey mod = modOf(mixin);
                    if (mod != null && !mod.isPlatform() && !mod.equals(ModKey.UNKNOWN) && !"ticksleuth".equals(mod.id())) {
                        mods.add(mod);
                    }
                }
                name = info.getSuperName();
            }
        } catch (Throwable t) {
            // Mixin-Interna nicht verfügbar → ohne Mixin-Hinweis weiterarbeiten
        }
        return List.copyOf(new ArrayList<>(mods));
    }

    /**
     * Mod, die ein Mixin liefert: über das Paket der Mixin-Klasse, sonst über den Namen der
     * Mixin-Konfiguration ("create_radar.mixins.json", "lithium-common.mixins.json").
     *
     * @return die Mod oder null, wenn nicht ermittelbar
     */
    public static ModKey modOf(IMixinInfo mixin) {
        ModKey byClass = ModResolver.byClassName(mixin.getClassName());
        if (!byClass.equals(ModKey.UNKNOWN)) {
            return byClass;
        }
        try {
            String name = mixin.getConfig().getName();
            if (name != null) {
                String base = name.substring(name.lastIndexOf('/') + 1);
                for (String candidate : new String[]{base.split("\\.")[0], base.split("[.\\-]")[0], base.split("[._\\-]")[0]}) {
                    if (!candidate.isEmpty() && ModResolver.isModId(candidate)) {
                        return ModResolver.byModId(candidate);
                    }
                }
            }
        } catch (Throwable ignored) {
            // ältere Mixin-Versionen ohne getConfig()
        }
        return null;
    }
}
