package de.ticksleuth.sampler;

import de.ticksleuth.attribution.ModKey;
import de.ticksleuth.attribution.ModResolver;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Löst Stack-Frames (Klasse + Methode) zu {@link FrameInfo} auf – mit Cache, thread-sicher.
 * <p>
 * <b>Mod-Zuordnung:</b> Klasse → Paket → Mod-Datei (Phase 4, inkl. Jar-in-Jar-Gruppierung und
 * Sinytra-Connector-Mods, die als eigene Mod-Dateien vorliegen). Lambda-/Hidden-Klassen
 * ({@code Foo$$Lambda/0x…}) werden ihrer Ursprungsklasse zugeordnet.
 * <p>
 * <b>Mixins:</b> Liegt eine Methode in einer Klasse, in die Mixins angewendet wurden, und ist sie
 * laut Mixin-Metadaten "injected" (Handler wie {@code handler$…}, {@code wrapOperation$…} oder
 * gemergte Methoden), wird die Mod gesucht, deren Mixin-Klasse diese Methode (Originalname +
 * Deskriptor) enthält. Gelesen wird nur aus dem Mixin-Cache ({@link ClassInfo#fromCache}).
 */
public final class FrameResolver {

    private static final ConcurrentHashMap<String, FrameInfo> CACHE = new ConcurrentHashMap<>();

    /**
     * Vanilla-Teilsysteme: Klassen-Präfix, Methode (null = alle), Kennung (Anzeige über {@link de.ticksleuth.i18n.Labels#subsystem}).
     * Erste Übereinstimmung zählt.
     */
    private record Rule(String classPrefix, String method, String label, boolean generic) {
        Rule(String classPrefix, String method, String label) {
            this(classPrefix, method, label, false);
        }
    }

    private static final List<Rule> SUBSYSTEMS = List.of(
            new Rule("net.minecraft.world.level.pathfinder.", null, "pathfinding"),
            new Rule("net.minecraft.world.entity.ai.navigation.", null, "pathfinding"),
            new Rule("net.minecraft.world.item.crafting.RecipeManager", null, "recipes"),
            new Rule("net.minecraft.commands.", null, "commands"),
            new Rule("com.mojang.brigadier.", null, "commands"),
            new Rule("net.minecraft.server.level.ChunkMap$TrackedEntity", null, "entity_tracking"),
            new Rule("net.minecraft.server.level.ServerEntity", null, "entity_tracking"),
            new Rule("net.minecraft.world.level.chunk.storage.", null, "disk_io"),
            new Rule("net.minecraft.server.MinecraftServer", "saveEverything", "disk_io"),
            new Rule("net.minecraft.server.MinecraftServer", "saveAllChunks", "disk_io"),
            new Rule("net.minecraft.world.level.levelgen.", null, "worldgen"),
            new Rule("net.minecraft.world.level.chunk.status.", null, "worldgen"),
            new Rule("net.minecraft.world.level.chunk.ChunkGenerator", null, "worldgen"),
            new Rule("net.minecraft.world.level.lighting.", null, "lighting"),
            new Rule("net.minecraft.server.level.ThreadedLevelLightEngine", null, "lighting"),
            new Rule("net.minecraft.server.level.ServerChunkCache", null, "chunk_management"),
            new Rule("net.minecraft.server.level.ChunkMap", null, "chunk_management"),
            new Rule("net.minecraft.server.level.ChunkHolder", null, "chunk_management"),
            new Rule("net.minecraft.server.level.GenerationChunkHolder", null, "chunk_management"),
            new Rule("net.minecraft.server.level.DistanceManager", null, "chunk_management"),
            new Rule("net.minecraft.world.level.NaturalSpawner", null, "mob_spawning"),
            new Rule("net.minecraft.network.", null, "network"),
            new Rule("net.minecraft.server.network.", null, "network"),
            new Rule("net.minecraft.world.level.redstone.", null, "redstone"),
            new Rule("net.minecraft.world.ticks.", null, "scheduled_ticks"),
            new Rule("net.minecraft.world.entity.", null, "entities"),
            new Rule("net.minecraft.server.level.ServerLevel", "tickNonPassenger", "entities"),
            new Rule("net.minecraft.world.level.block.entity.", null, "block_entities"),
            new Rule("net.minecraft.world.level.Level", "tickBlockEntities", "block_entities"),
            new Rule("net.minecraft.server.level.ServerLevel", "tickChunk", "chunk_ticks"),
            new Rule("net.minecraft.world.level.block.", null, "blocks"),
            new Rule("net.minecraft.server.players.", null, "players"),
            new Rule("net.minecraft.server.level.ServerPlayer", null, "players"),
            new Rule("net.minecraft.world.level.storage.", null, "disk_io"),
            new Rule("net.minecraft.server.level.ServerLevel", "tick", "world_tick_other"),
            new Rule("net.minecraft.client.renderer.", null, "rendering"),
            new Rule("com.mojang.blaze3d.", null, "rendering"),
            new Rule("net.minecraft.client.gui.", null, "ui"),
            new Rule("net.minecraft.client.multiplayer.", null, "client_world"),
            new Rule("net.minecraft.client.particle.", null, "particles"),
            new Rule("net.minecraft.server.ServerFunctionManager", null, "datapack_functions"),
            new Rule("net.minecraft.commands.functions.", null, "datapack_functions"),
            new Rule("net.minecraft.world.level.gameevent.", null, "game_events"),
            new Rule("net.minecraft.world.level.border.", null, "world_border"),
            new Rule("net.minecraft.world.level.saveddata.", null, "saved_data"),
            new Rule("net.minecraft.world.entity.raid.", null, "raids"),
            new Rule("net.minecraft.world.level.chunk.", null, "chunk_data", true),
            new Rule("net.minecraft.world.phys.", null, "collision", true),
            new Rule("net.minecraft.world.level.Level", null, "world_other", true),
            new Rule("net.minecraft.server.level.ServerLevel", null, "world_tick_other", true),
            new Rule("net.minecraft.server.MinecraftServer", null, "server_tick_other", true),
            new Rule("net.minecraft.core.", null, "core", true),
            new Rule("net.minecraft.util.", null, "utilities", true),
            new Rule("net.minecraft.world.", null, "world_other", true),
            new Rule("net.minecraft.server.", null, "server_other", true),
            new Rule("net.minecraft.client.", null, "client_other", true),
            new Rule("net.neoforged.", null, "events_hooks", true));

    private FrameResolver() {
    }

    /**
     * @param className  voll qualifizierter Klassenname (mit Punkten)
     * @param method     Methodenname
     * @param descriptor JVM-Deskriptor oder null (ThreadMXBean liefert keinen)
     */
    public static FrameInfo resolve(String className, String method, String descriptor) {
        String key = descriptor == null ? className + '#' + method : className + '#' + method + descriptor;
        FrameInfo cached = CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        FrameInfo info = compute(className, method, descriptor);
        CACHE.put(key, info);
        return info;
    }

    private static FrameInfo compute(String rawClass, String method, String descriptor) {
        String cls = rawClass;
        int lambda = cls.indexOf("$$Lambda");
        boolean synthetic = lambda > 0;
        if (lambda > 0) {
            cls = cls.substring(0, lambda);
        }
        // Hidden-Klassen (Event-Listener, LambdaForms): "pkg.Klasse/0x0000…" → "pkg.Klasse"
        int hidden = cls.indexOf("/0x");
        if (hidden > 0) {
            cls = cls.substring(0, hidden);
        }
        ModKey own = ModResolver.byFrameClass(cls);
        // "methode$mixinextras$wrapped$12" ist der umbenannte Originalcode hinter einer @WrapMethod-Hülle
        // – er gehört der Klasse selbst, nicht der Mixin-Mod
        ModKey mixin = own.equals(ModKey.JAVA) || method.contains("$mixinextras$wrapped$") ? null
                : mixinModFor(cls, method, descriptor);
        boolean passThrough = mixin != null && isPassThrough(method);

        boolean waitPrimitive = isWaitPrimitive(cls, method);
        boolean waitInfra = waitPrimitive || cls.startsWith("net.minecraft.util.thread.")
                || (cls.equals("net.minecraft.server.MinecraftServer") && method.equals("managedBlock"))
                || cls.startsWith("net.minecraft.server.level.ServerChunkCache$MainThreadExecutor");
        boolean idle = (cls.equals("net.minecraft.server.MinecraftServer") && method.equals("waitUntilNextTick"))
                || (cls.equals("com.mojang.blaze3d.systems.RenderSystem") && method.equals("limitDisplayFPS"));
        boolean task = method.equals("doRunTask") && (cls.startsWith("net.minecraft.util.thread.")
                || cls.equals("net.minecraft.server.MinecraftServer"));
        boolean tick = cls.equals("net.minecraft.server.MinecraftServer") && method.equals("tickServer");

        String subsystem = null;
        boolean generic = false;
        if (own.equals(ModKey.MINECRAFT) || own.equals(ModKey.NEOFORGE)) {
            for (Rule r : SUBSYSTEMS) {
                if (cls.startsWith(r.classPrefix()) && (r.method() == null || r.method().equals(method))) {
                    subsystem = r.label();
                    generic = r.generic();
                    break;
                }
            }
        }
        String simple = cls.substring(cls.lastIndexOf('.') + 1);
        return new FrameInfo(simple + '#' + method, cls, own, mixin, waitPrimitive, waitInfra, idle, task, tick,
                subsystem, generic, waitLabel(cls, method), passThrough,
                cls.equals("net.neoforged.neoforge.event.EventHooks")
                        && (method.equals("fireLevelTickPre") || method.equals("fireLevelTickPost")),
                isOriginalCall(method), synthetic);
    }

    /**
     * 1.0.1: MixinExtras erzeugt für jede {@code Operation} (das {@code original} einer {@code @WrapOperation}-/
     * {@code @WrapMethod}-Hülle) eine synthetische Brückenmethode {@code mixinextras$bridge$<name>$<n>} in der Zielklasse
     * (OperationUtils#generateSyntheticBridge, MixinExtras 0.5.5). Sie ist nicht als Mixin-Methode registriert und erscheint
     * deshalb als Frame der Zielklasse – oft Vanilla. Ruft eine Hülle den Originalcode über eine Hilfsklasse auf (im Modpack:
     * SmoothGui#wrap, ImmediatelyFast BatchingBuffers#runBatched), war bisher diese Hilfsklasse die "innerste Mod" und bekam
     * das ganze Bildschirm- bzw. HUD-Rendern als verursacht.
     */
    static boolean isOriginalCall(String method) {
        return method.startsWith("mixinextras$bridge$");
    }

    /**
     * Durchreichende Mixin-Hüllen: MixinExtras {@code @WrapOperation}/{@code @WrapMethod}, Mixin
     * {@code @Redirect} sowie MixinExtras-Brückenmethoden. Sie umschließen einen Aufruf und rufen in
     * der Regel den ursprünglichen Code auf – dessen Kosten gehören nicht der Hüllen-Mod.
     * {@code handler$} (@Inject), {@code modify…$} und {@code localvar$} sind keine Hüllen: was sie
     * aufrufen, ist ihre eigene Arbeit.
     */
    private static boolean isPassThrough(String method) {
        return method.startsWith("wrapOperation$") || method.startsWith("wrapMethod$")
                || method.startsWith("redirect$") || method.contains("mixinextras$bridge");
    }

    private static boolean isWaitPrimitive(String cls, String method) {
        return switch (cls) {
            case "java.lang.Thread" -> method.startsWith("sleep") || method.startsWith("yield") || method.equals("onSpinWait");
            case "jdk.internal.misc.Unsafe" -> method.equals("park");
            case "java.util.concurrent.locks.LockSupport" -> method.startsWith("park");
            case "java.lang.Object" -> method.startsWith("wait");
            case "java.util.concurrent.CompletableFuture" -> method.equals("join") || method.equals("get")
                    || method.equals("waitingGet") || method.equals("timedGet");
            case "java.util.concurrent.ForkJoinPool" -> method.equals("awaitWork") || method.equals("managedBlock");
            case "net.minecraft.util.thread.BlockableEventLoop", "net.minecraft.server.MinecraftServer" ->
                    method.equals("waitForTasks");
            // VSync / Bildausgabe: der Render-Thread wartet im Treiber auf den Bildschirm
            case "org.lwjgl.glfw.GLFW" -> method.equals("glfwSwapBuffers") || method.equals("nglfwSwapBuffers");
            default -> false;
        };
    }

    /** Wartegrund-Kennung (Anzeige über {@link de.ticksleuth.i18n.Labels#waitReason}) oder null. */
    private static String waitLabel(String cls, String method) {
        if (cls.equals("net.minecraft.server.level.ServerChunkCache") && method.startsWith("getChunk")) {
            return "chunk_load";
        }
        if (cls.startsWith("net.minecraft.server.level.ChunkMap")) {
            return "chunk_system";
        }
        if (cls.equals("java.util.concurrent.CompletableFuture")) {
            return "future";
        }
        if (cls.equals("java.lang.Object") && method.startsWith("wait")) {
            return "monitor";
        }
        if (cls.equals("org.lwjgl.glfw.GLFW")) {
            return "vsync";
        }
        return null;
    }

    /** Sucht die Mod, deren Mixin diese Methode in die Klasse eingefügt hat (null = keine Mixin-Methode). */
    private static ModKey mixinModFor(String cls, String method, String descriptor) {
        try {
            ClassInfo info = ClassInfo.fromCache(cls.replace('.', '/'));
            if (info == null) {
                return null;
            }
            ClassInfo.Method found = null;
            for (ClassInfo.Method m : info.getMethods()) {
                if (m.getName().equals(method) && (descriptor == null || descriptor.equals(m.getDesc()))) {
                    found = m;
                    break;
                }
            }
            if (found == null || !found.isInjected()) {
                return null;
            }
            String original = found.getOriginalName();
            String originalDesc = found.getOriginalDesc();
            IMixinInfo owner = null;
            java.util.Collection<IMixinInfo> targeting = de.ticksleuth.attribution.MixinInspector.mixinsTargeting(info);
            for (IMixinInfo mixinInfo : targeting) {
                ClassInfo mixinClass = ClassInfo.fromCache(mixinInfo.getClassName().replace('.', '/'));
                if (mixinClass == null) {
                    continue;
                }
                for (ClassInfo.Method mm : mixinClass.getMethods()) {
                    if ((mm.getName().equals(original) || mm.getOriginalName().equals(original))
                            && (originalDesc == null || originalDesc.equals(mm.getDesc()) || originalDesc.equals(mm.getOriginalDesc()))) {
                        owner = mixinInfo;
                        break;
                    }
                }
                if (owner != null) {
                    break;
                }
            }
            if (owner != null) {
                // Paket der Mixin-Klasse, sonst Mixin-Konfiguration "modid.mixins.json"
                ModKey byOwner = de.ticksleuth.attribution.MixinInspector.modOf(owner);
                if (byOwner != null) {
                    return byOwner;
                }
            }
            // Rückfall: Handler-Namen wie "handler$zza000$modid$name" enthalten oft die Mod-ID
            for (String part : method.split("\\$")) {
                if (!part.isEmpty() && ModResolver.isModId(part)) {
                    return ModResolver.byModId(part);
                }
            }
            if (method.startsWith("sinytra$") && ModResolver.isModId("connector")) {
                return ModResolver.byModId("connector"); // eigene Mixins von Sinytra Connector
            }
            // Nur eine Mod hat Mixins in dieser Klasse → sie muss es sein
            ModKey single = null;
            boolean several = false;
            for (IMixinInfo m : targeting) {
                ModKey k = de.ticksleuth.attribution.MixinInspector.modOf(m);
                if (k == null || k.equals(single)) {
                    continue;
                }
                several = single != null;
                single = k;
                if (several) {
                    break;
                }
            }
            if (single != null && !several) {
                return single;
            }
            logUnknown(cls, method, owner, targeting);
            return ModKey.UNKNOWN;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final java.util.concurrent.atomic.AtomicInteger UNKNOWN_LOGGED = new java.util.concurrent.atomic.AtomicInteger();

    /** Diagnose: die ersten 20 nicht zuordenbaren Mixin-Methoden ins Log schreiben. */
    private static void logUnknown(String cls, String method, IMixinInfo owner, java.util.Collection<IMixinInfo> targeting) {
        if (UNKNOWN_LOGGED.incrementAndGet() > 20) {
            return;
        }
        StringBuilder mixins = new StringBuilder();
        if (owner != null) {
            mixins.append(owner.getClassName()).append(" (Config ").append(configName(owner)).append(')');
        } else {
            int n = 0;
            for (IMixinInfo m : targeting) {
                if (n++ == 6) {
                    mixins.append(", …");
                    break;
                }
                mixins.append(n > 1 ? ", " : "").append(m.getClassName());
            }
        }
        de.ticksleuth.TickSleuth.LOGGER.debug("[TickSleuth] Mixin source unknown: {}#{} – {}: {}", cls, method,
                owner != null ? "mixin class without a known mod" : "no matching mixin method, mixins of this class (" + targeting.size() + ")", mixins);
    }

    private static String configName(IMixinInfo m) {
        try {
            return m.getConfig().getName();
        } catch (Throwable t) {
            return "?";
        }
    }
}
