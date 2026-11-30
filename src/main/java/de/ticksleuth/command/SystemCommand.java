package de.ticksleuth.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import de.ticksleuth.environment.ClientSnapshot;
import de.ticksleuth.environment.EnvironmentChecks;
import de.ticksleuth.environment.EnvironmentService;
import de.ticksleuth.environment.EnvironmentWarning;
import de.ticksleuth.environment.ModEntry;
import de.ticksleuth.environment.RuntimeSnapshot;
import de.ticksleuth.environment.StaticEnvironment;
import de.ticksleuth.environment.WorldDetector;
import de.ticksleuth.environment.WorldSnapshot;
import de.ticksleuth.i18n.L;
import de.ticksleuth.instrument.Instrumentation;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

import java.util.List;

/**
 * /ticksleuth system – zeigt die automatisch erkannte Umgebung und alle Warnungen.
 * /ticksleuth system mods [page] – vollständige Mod-Liste, seitenweise.
 * <p>
 * Läuft auf dem Server-Thread; teuer ist nur das Zählen der Entities (einmal pro Aufruf).
 */
final class SystemCommand {

    private static final int MODS_PER_PAGE = 12;

    private SystemCommand() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> build() {
        return Commands.literal("system")
                .executes(ctx -> showSystem(ctx.getSource()))
                .then(Commands.literal("mods")
                        .executes(ctx -> showMods(ctx.getSource(), 1))
                        .then(Commands.argument("page", IntegerArgumentType.integer(1))
                                .executes(ctx -> showMods(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "page")))));
    }

    // ----------------------------------------------------------- /ticksleuth system

    private static int showSystem(CommandSourceStack src) {
        StaticEnvironment env = EnvironmentService.staticEnvironment();
        if (env == null) {
            de.ticksleuth.monitor.MonitorControl.startupWork(); // Modus off: Erkennung erst bei Bedarf
        }
        if (env == null) {
            send(src, Component.literal("[TickSleuth] " + L.tr("ticksleuth.cmd.system.detecting")).withStyle(ChatFormatting.YELLOW));
            return 0;
        }
        RuntimeSnapshot rt = EnvironmentService.runtime();
        WorldSnapshot world = WorldDetector.capture(src.getServer());
        ClientSnapshot client = ClientSnapshot.current();
        List<EnvironmentWarning> warnings = EnvironmentChecks.run(env, rt, world, client);

        send(src, Component.literal(L.tr("ticksleuth.cmd.system.title")).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));

        // Versionen
        send(src, line(L.tr("ticksleuth.cmd.system.versions"), "Minecraft " + env.minecraftVersion() + " · NeoForge " + env.neoForgeVersion()
                + " · TickSleuth " + env.ticksleuthVersion()));

        // Java + JVM-Argumente als Hover
        MutableComponent java = line("Java", env.javaVersion() + " (" + env.javaVendor() + ") · GC: " + env.gcDisplayName());
        java.append(Component.literal(" " + L.tr("ticksleuth.cmd.system.jvm_args")).withStyle(s -> s.withColor(ChatFormatting.DARK_AQUA)
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(jvmArgsHover(env))))));
        send(src, java);

        // Hardware
        send(src, line(L.tr("ticksleuth.cmd.system.os"), env.osName()));
        send(src, line("CPU", env.cpuModel() + " (" + env.cpuThreadsText() + ")"));
        send(src, line(L.tr("ticksleuth.cmd.system.cpu_load"), L.tr("ticksleuth.cmd.system.cpu_load_value", load(rt.processCpuLoad()), load(rt.systemCpuLoad()))));

        if (rt.totalRamBytes() > 0 && rt.availableRamBytes() >= 0) {
            long used = rt.totalRamBytes() - rt.availableRamBytes();
            send(src, line(L.tr("ticksleuth.cmd.system.ram"), L.tr("ticksleuth.cmd.system.ram_value", EnvironmentChecks.gb(used),
                    EnvironmentChecks.gb(rt.totalRamBytes()), EnvironmentChecks.gb(rt.availableRamBytes()))));
        }
        send(src, line(L.tr("ticksleuth.cmd.system.heap"), L.tr("ticksleuth.cmd.system.heap_value", EnvironmentChecks.gb(rt.heapUsedBytes()),
                EnvironmentChecks.gb(rt.heapMaxBytes()), EnvironmentChecks.recommendedHeapGb(env.mods().size()))));

        // Mods (anklickbar → Liste)
        List<String> perf = EnvironmentChecks.installedPerformanceMods(env);
        MutableComponent mods = line(L.tr("ticksleuth.cmd.system.mods"), L.tr("ticksleuth.cmd.system.mods_value", env.mods().size(),
                perf.isEmpty() ? L.tr("ticksleuth.cmd.system.none") : String.join(", ", perf)));
        mods.append(Component.literal(" " + L.tr("ticksleuth.cmd.system.list")).withStyle(s -> s.withColor(ChatFormatting.DARK_AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ticksleuth system mods"))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(L.tr("ticksleuth.cmd.system.list.hover"))))));
        send(src, mods);

        // Server / Welt
        String type = L.tr(world.dedicated() ? "ticksleuth.cmd.system.dedicated" : world.published() ? "ticksleuth.cmd.system.lan" : "ticksleuth.cmd.system.singleplayer");
        send(src, line(L.tr("ticksleuth.cmd.system.server"), L.tr("ticksleuth.cmd.system.server_value", type, world.playerCount(), world.maxPlayers(),
                world.viewDistance(), world.simulationDistance())));
        for (WorldSnapshot.DimensionStats d : world.dimensions()) {
            send(src, Component.literal("  " + d.dimensionId() + ": ").withStyle(ChatFormatting.GRAY)
                    .append(Component.literal(L.tr("ticksleuth.cmd.system.dim_value", d.loadedChunks(),
                            d.forcedChunks() > 0 ? L.tr("ticksleuth.cmd.system.dim_forced", d.forcedChunks()) : "",
                            d.entities(), d.tickingBlockEntities(), d.players())).withStyle(ChatFormatting.WHITE))
                    .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(
                            L.tr("ticksleuth.cmd.system.dim_hover", d.scheduledBlockTicks(), d.scheduledFluidTicks()))))));
        }

        // Client (nur wenn ein Client in derselben JVM läuft, also Einzelspieler/LAN-Host)
        if (client != null) {
            send(src, line("GPU", L.tr("ticksleuth.cmd.system.gpu_value", client.gpuRenderer(), client.glVersion())));
            String monitor = client.monitorWidth() > 0
                    ? L.tr("ticksleuth.cmd.system.monitor", client.monitorWidth(), client.monitorHeight(), client.monitorRefreshRate()) : "";
            send(src, line(L.tr("ticksleuth.cmd.system.display"), L.tr("ticksleuth.cmd.system.window", client.windowWidth(), client.windowHeight())
                    + (client.fullscreen() ? L.tr("ticksleuth.cmd.system.fullscreen") : "") + monitor));
            String fps = client.framerateLimit() >= ClientSnapshot.UNLIMITED_FRAMERATE ? L.tr("ticksleuth.cmd.system.unlimited")
                    : String.valueOf(client.framerateLimit());
            send(src, line(L.tr("ticksleuth.cmd.system.graphics"), L.tr("ticksleuth.cmd.system.graphics_value", client.renderDistance(), fps,
                    L.tr(client.vsync() ? "ticksleuth.cmd.system.on" : "ticksleuth.cmd.system.off"),
                    de.ticksleuth.environment.VanillaSettings.graphicsValue(client.graphicsMode()),
                    de.ticksleuth.environment.VanillaSettings.particleValue(client.particles()), cloudsName(client.clouds()),
                    EnvironmentChecks.pct(client.entityDistance()), client.biomeBlend(), client.mipmapLevels())));
        }

        // Messungen: Zustand jeder Instrumentierung
        send(src, Component.literal(L.tr("ticksleuth.cmd.system.measurements")).withStyle(ChatFormatting.GRAY));
        send(src, measurement(L.tr("ticksleuth.category.entity"), "NeoForge event EntityTickEvent", null, Instrumentation.entityHookSeen));
        send(src, measurement(L.tr("ticksleuth.category.block_entity"), "Mixin LevelChunk$BoundTickingBlockEntity#tick", "BlockEntityTickMixin",
                Instrumentation.blockEntityHookSeen));
        send(src, measurement(L.tr("ticksleuth.category.random_tick"), "Mixin BlockStateBase#randomTick", "BlockStateTickMixin",
                Instrumentation.randomTickHookSeen));
        send(src, measurement(L.tr("ticksleuth.category.scheduled_tick"), "Mixin BlockStateBase#tick", "BlockStateTickMixin",
                Instrumentation.scheduledTickHookSeen));
        send(src, measurement(L.tr("ticksleuth.category.fluid_tick"), "Mixin FluidState#tick/randomTick", "FluidStateTickMixin",
                Instrumentation.fluidTickHookSeen));
        String worldgenHint = "\n" + L.tr("ticksleuth.cmd.system.worldgen_hint");
        send(src, measurement(L.tr("ticksleuth.cmd.system.wg_features"), "Mixin PlacedFeature#placeWithBiomeCheck" + worldgenHint, "PlacedFeatureMixin",
                de.ticksleuth.instrument.WorldgenStats.featureHookSeen));
        send(src, measurement(L.tr("ticksleuth.cmd.system.wg_place"), "Mixin StructureStart#placeInChunk" + worldgenHint,
                "StructureStartMixin", de.ticksleuth.instrument.WorldgenStats.structurePlaceHookSeen));
        send(src, measurement(L.tr("ticksleuth.cmd.system.wg_plan"), "Mixin Structure#generate" + worldgenHint, "StructureGenerateMixin",
                de.ticksleuth.instrument.WorldgenStats.structureStartHookSeen));
        send(src, measurement(L.tr("ticksleuth.worldgen.chunk_save"), "Mixin ChunkSerializer#write", "ChunkSerializerMixin",
                de.ticksleuth.instrument.WorldgenStats.chunkSaveHookSeen));
        send(src, measurement(L.tr("ticksleuth.worldgen.chunk_load"), "Mixin ChunkSerializer#read", "ChunkSerializerMixin",
                de.ticksleuth.instrument.WorldgenStats.chunkLoadHookSeen));

        // Warnungen
        if (warnings.isEmpty()) {
            send(src, Component.literal(L.tr("ticksleuth.cmd.system.no_warnings")).withStyle(ChatFormatting.GREEN));
        } else {
            send(src, Component.literal(L.tr("ticksleuth.cmd.system.checks", warnings.size())).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
            for (EnvironmentWarning w : warnings) {
                ChatFormatting color = switch (w.severity()) {
                    case CRITICAL -> ChatFormatting.RED;
                    case WARNING -> ChatFormatting.YELLOW;
                    case INFO -> ChatFormatting.GRAY;
                };
                send(src, Component.literal(" ⚠ [" + w.severity().label() + "] ").withStyle(color)
                        .append(Component.literal(w.message().get()).withStyle(ChatFormatting.WHITE)));
                send(src, Component.literal("     → " + w.advice()).withStyle(ChatFormatting.DARK_GRAY));
            }
        }
        return 1;
    }

    // ------------------------------------------------------ /ticksleuth system mods

    private static int showMods(CommandSourceStack src, int page) {
        StaticEnvironment env = EnvironmentService.staticEnvironment();
        if (env == null) {
            de.ticksleuth.monitor.MonitorControl.startupWork(); // Modus off: Erkennung erst bei Bedarf
        }
        if (env == null) {
            send(src, Component.literal("[TickSleuth] " + L.tr("ticksleuth.cmd.system.detecting")).withStyle(ChatFormatting.YELLOW));
            return 0;
        }
        List<ModEntry> mods = env.mods();
        int pages = Math.max(1, (mods.size() + MODS_PER_PAGE - 1) / MODS_PER_PAGE);
        int p = Math.min(page, pages);
        send(src, Component.literal(L.tr("ticksleuth.cmd.system.mods_title", mods.size(), p, pages))
                .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        int from = (p - 1) * MODS_PER_PAGE;
        int to = Math.min(mods.size(), from + MODS_PER_PAGE);
        for (int i = from; i < to; i++) {
            ModEntry m = mods.get(i);
            send(src, Component.literal(" " + m.modId()).withStyle(ChatFormatting.WHITE)
                    .append(Component.literal(" – " + m.displayName() + " " + m.version()).withStyle(ChatFormatting.GRAY))
                    .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                            Component.literal(L.tr("ticksleuth.cmd.system.file", m.fileName()))))));
        }
        MutableComponent nav = Component.empty();
        if (p > 1) {
            nav.append(navButton(L.tr("ticksleuth.cmd.nav.back"), "/ticksleuth system mods " + (p - 1)));
        }
        if (p < pages) {
            if (p > 1) {
                nav.append(Component.literal("  |  ").withStyle(ChatFormatting.DARK_GRAY));
            }
            nav.append(navButton(L.tr("ticksleuth.cmd.nav.next"), "/ticksleuth system mods " + (p + 1)));
        }
        if (pages > 1) {
            send(src, nav);
        }
        return 1;
    }

    // ---------------------------------------------------------------- Helfer

    /**
     * Zeile zum Zustand einer Messung: Mixin angewendet/deaktiviert (System-Property des
     * Mixin-Plugins) und ob der Hook seit dem Start schon aufgerufen wurde.
     */
    private static Component measurement(String name, String how, String mixin, boolean seen) {
        String state;
        ChatFormatting color;
        if (mixin != null) {
            String prop = System.getProperty("ticksleuth.mixin." + mixin);
            if (prop == null) {
                state = L.tr("ticksleuth.cmd.system.mixin_missing");
                color = ChatFormatting.RED;
            } else if (!prop.equals("active")) {
                state = mixinState(prop);
                color = ChatFormatting.YELLOW;
            } else {
                state = L.tr(seen ? "ticksleuth.cmd.system.active" : "ticksleuth.cmd.system.active_unseen");
                color = seen ? ChatFormatting.GREEN : ChatFormatting.GRAY;
            }
        } else {
            state = L.tr(seen ? "ticksleuth.cmd.system.active" : "ticksleuth.cmd.system.active_unseen");
            color = seen ? ChatFormatting.GREEN : ChatFormatting.GRAY;
        }
        return Component.literal("  " + name + ": ").withStyle(ChatFormatting.GRAY)
                .append(Component.literal(state).withStyle(color))
                .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                        Component.literal(how + "\n" + L.tr("ticksleuth.cmd.system.only_during")))));
    }

    /** Hover-Text: nur performance-relevante JVM-Argumente, der Rest wird gezählt. */
    private static String jvmArgsHover(StaticEnvironment env) {
        List<String> relevant = env.relevantJvmArguments();
        int hidden = env.jvmArguments().size() - relevant.size();
        return (relevant.isEmpty() ? L.tr("ticksleuth.cmd.system.no_jvm_args") : String.join("\n", relevant))
                + (hidden > 0 ? "\n" + L.tr("ticksleuth.cmd.system.hidden_args", hidden) : "");
    }

    private static MutableComponent line(String label, String value) {
        return Component.literal(label + ": ").withStyle(ChatFormatting.GRAY)
                .append(Component.literal(value).withStyle(ChatFormatting.WHITE));
    }

    private static MutableComponent navButton(String text, String command) {
        return Component.literal(text).withStyle(s -> s.withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command)));
    }

    private static void send(CommandSourceStack src, Component message) {
        src.sendSuccess(() -> message, false);
    }

    private static String load(double fraction) {
        return fraction < 0 ? L.tr("ticksleuth.cmd.system.na") : L.pct(fraction);
    }

    /** Zustand eines Mixins laut Mixin-Plugin ("conflict:modid") in der aktuellen Sprache. */
    static String mixinState(String prop) {
        return de.ticksleuth.i18n.Labels.mixinState(prop);
    }

    private static String cloudsName(String key) {
        return switch (key) {
            case "off" -> L.tr("ticksleuth.mc.clouds.off");
            case "fast" -> L.tr("ticksleuth.mc.clouds.fast");
            case "fancy" -> L.tr("ticksleuth.mc.clouds.fancy");
            default -> key;
        };
    }
}
