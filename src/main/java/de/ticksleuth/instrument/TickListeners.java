package de.ticksleuth.instrument;

import de.ticksleuth.mob.MobDiag;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

import java.util.function.Consumer;

/**
 * Phase 10: Die Listener für Entity- und Level-Ticks sind nur angemeldet, solange gemessen wird (Analyse, Normal-Stichprobe,
 * Selbsttest bzw. Mob-Diagnose). Vorher waren sechs Entity-Listener dauerhaft angemeldet und wurden bei jedem Tick jedes
 * Entities aufgerufen – im großen Modpack zehntausende leere Aufrufe pro Tick, auch ohne Analyse.
 * <p>
 * Der NeoForge-Bus merkt sich einen Listener unter dem übergebenen Consumer-Objekt; {@code unregister} braucht daher genau
 * dieselbe Instanz (hier feste Konstanten). An- und Abmelden nur auf dem Server-Thread außerhalb der Tick-Events
 * (Start/Ende einer Analyse in ServerTickEvent.Post bzw. aus einem Befehl).
 */
public final class TickListeners {

    private static final Consumer<EntityTickEvent.Pre> ENTITY_PRE = Instrumentation::onEntityTickPre;
    private static final Consumer<EntityTickEvent.Post> ENTITY_POST = Instrumentation::onEntityTickPost;
    private static final Consumer<LevelTickEvent.Pre> LEVEL_PRE_FIRST = Instrumentation::onLevelTickPre;
    private static final Consumer<LevelTickEvent.Pre> LEVEL_PRE_LAST = Instrumentation::onLevelTickPreLast;
    private static final Consumer<LevelTickEvent.Post> LEVEL_POST_FIRST = Instrumentation::onLevelTickPostFirst;
    private static final Consumer<LevelTickEvent.Post> LEVEL_POST_LAST = Instrumentation::onLevelTickPost;

    private static final Consumer<EntityTickEvent.Pre> MOB_PRE_FIRST = MobDiag::onEntityPreFirst;
    private static final Consumer<EntityTickEvent.Pre> MOB_PRE_LAST = MobDiag::onEntityPreLast;
    private static final Consumer<EntityTickEvent.Post> MOB_POST_FIRST = MobDiag::onEntityPostFirst;
    private static final Consumer<EntityTickEvent.Post> MOB_POST_LAST = MobDiag::onEntityPostLast;

    private static boolean instrumentation;
    private static boolean mobDiagnosis;

    private TickListeners() {
    }

    /** Listener der Instrumentierung an- bzw. abmelden (idempotent). */
    public static synchronized void instrumentation(boolean on) {
        if (on == instrumentation) {
            return;
        }
        instrumentation = on;
        if (on) {
            // Entity-Pre als letzter Listener (abgebrochene Ticks zählen nicht), Post als erster
            NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, EntityTickEvent.Pre.class, ENTITY_PRE);
            NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, false, EntityTickEvent.Post.class, ENTITY_POST);
            NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, false, LevelTickEvent.Pre.class, LEVEL_PRE_FIRST);
            NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, LevelTickEvent.Pre.class, LEVEL_PRE_LAST);
            NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, false, LevelTickEvent.Post.class, LEVEL_POST_FIRST);
            NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, LevelTickEvent.Post.class, LEVEL_POST_LAST);
        } else {
            NeoForge.EVENT_BUS.unregister(ENTITY_PRE);
            NeoForge.EVENT_BUS.unregister(ENTITY_POST);
            NeoForge.EVENT_BUS.unregister(LEVEL_PRE_FIRST);
            NeoForge.EVENT_BUS.unregister(LEVEL_PRE_LAST);
            NeoForge.EVENT_BUS.unregister(LEVEL_POST_FIRST);
            NeoForge.EVENT_BUS.unregister(LEVEL_POST_LAST);
        }
    }

    /** Listener der Mob-Diagnose an- bzw. abmelden (idempotent): vier Messpunkte um den Entity-Tick. */
    public static synchronized void mobDiagnosis(boolean on) {
        if (on == mobDiagnosis) {
            return;
        }
        mobDiagnosis = on;
        if (on) {
            NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, false, EntityTickEvent.Pre.class, MOB_PRE_FIRST);
            NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, EntityTickEvent.Pre.class, MOB_PRE_LAST);
            NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, false, EntityTickEvent.Post.class, MOB_POST_FIRST);
            NeoForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, EntityTickEvent.Post.class, MOB_POST_LAST);
        } else {
            NeoForge.EVENT_BUS.unregister(MOB_PRE_FIRST);
            NeoForge.EVENT_BUS.unregister(MOB_PRE_LAST);
            NeoForge.EVENT_BUS.unregister(MOB_POST_FIRST);
            NeoForge.EVENT_BUS.unregister(MOB_POST_LAST);
        }
    }
}
