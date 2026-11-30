package de.ticksleuth.mixin;

import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.LoadingModList;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Mixin-Plugin von TickSleuth.
 * <p>
 * Entscheidet pro Mixin, ob es angewendet wird: Ist eine Mod aus {@link #CONFLICTS} geladen,
 * wird das betroffene Mixin abgeschaltet. Der Zustand jedes Mixins wird als System-Property
 * {@code ticksleuth.mixin.<Name>} abgelegt ("active" bzw. "conflict:&lt;modid&gt;"); /ticksleuth system zeigt sie übersetzt an.
 * (Spielcode darf keine Klassen aus dem Mixin-Paket laden – daher dieser Weg.)
 * <p>
 * WICHTIG: Diese Klasse läuft sehr früh (vor dem Laden von Minecraft-Klassen). Sie darf daher
 * keine Minecraft-, NeoForge-Spiel- oder TickSleuth-Spielklassen referenzieren; FML-Loader-Klassen
 * sind erlaubt.
 */
public final class TickSleuthMixinPlugin implements IMixinConfigPlugin {

    private static final Logger LOGGER = LoggerFactory.getLogger("TickSleuth/Mixin");

    /** Präfix der System-Properties mit dem Zustand der Mixins. */
    public static final String PROPERTY_PREFIX = "ticksleuth.mixin.";

    /**
     * Mixin (einfacher Klassenname) → Mod-IDs, bei denen es abgeschaltet wird.
     * <p>
     * Derzeit leer, bewusst: Die Phase-4-Mixins injizieren nur an HEAD/RETURN von Methoden, die von
     * den bekannten Performance-Mods (Lithium/Radium/Canary, ModernFix, C2ME, FerriteCore) nicht
     * per @Overwrite ersetzt werden; Injektionen mehrerer Mods an HEAD/RETURN vertragen sich.
     * Lithiums "schlafende Block Entities" rufen {@code BoundTickingBlockEntity#tick} für schlafende
     * Block Entities gar nicht auf – die kosten dann auch nichts und fehlen korrekt in der Messung.
     * Sobald ein echter Konflikt bekannt wird, hier eintragen.
     */
    private static final Map<String, List<String>> CONFLICTS = Map.of(
            "BlockEntityTickMixin", List.of(),
            "BlockStateTickMixin", List.of(),
            "FluidStateTickMixin", List.of());

    @Override
    public void onLoad(String mixinPackage) {
        LOGGER.debug("[TickSleuth] Mixin configuration loaded (package {}).", mixinPackage);
    }

    @Override
    public String getRefMapperConfig() {
        // Keine Refmap nötig: NeoForge 1.21.1 läuft zur Laufzeit mit Mojang-Mappings.
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        String simple = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        for (String modId : CONFLICTS.getOrDefault(simple, List.of())) {
            if (isModLoaded(modId)) {
                String reason = "conflict:" + modId;
                System.setProperty(PROPERTY_PREFIX + simple, reason);
                LOGGER.warn("[TickSleuth] Mixin {} disabled (conflict with mod '{}')", simple, modId);
                return false;
            }
        }
        return true;
    }

    private static boolean isModLoaded(String modId) {
        try {
            LoadingModList list = FMLLoader.getLoadingModList();
            return list != null && list.getModFileById(modId) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        String simple = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        System.setProperty(PROPERTY_PREFIX + simple, "active");
    }
}
