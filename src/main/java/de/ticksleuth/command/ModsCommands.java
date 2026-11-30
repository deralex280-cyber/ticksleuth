package de.ticksleuth.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import de.ticksleuth.analysis.ModCost;
import de.ticksleuth.i18n.L;
import de.ticksleuth.analysis.ProfileResult;
import de.ticksleuth.analysis.TypeCost;
import de.ticksleuth.attribution.ModKey;
import de.ticksleuth.instrument.Category;
import de.ticksleuth.instrument.ProfileData;
import de.ticksleuth.monitor.ServerLagDetector;
import de.ticksleuth.report.LagNotifier;
import de.ticksleuth.sampler.SamplerResult;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * /ticksleuth mods [own|total|caused|instrumented] – teuerste Mods der letzten Analyse.
 * /ticksleuth mod &lt;modid&gt; – Details einer Mod.
 * <p>
 * Jede Zahl ist mit ihrer Quelle gekennzeichnet: <b>[S]</b> = Stack-Sampler (Hochrechnung aus
 * Samples), <b>[I]</b> = Instrumentierung (exakt gemessene Entity-/Block-Entity-/Block-Ticks).
 * Datenquelle ist die letzte Lag- oder manuelle Analyse, sonst die letzte Normal-Stichprobe.
 */
final class ModsCommands {

    private static final int TOP_MODS = 10;
    private static final int TOP_TYPES = 8;


    private ModsCommands() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> mods() {
        return Commands.literal("mods")
                .executes(ctx -> showMods(ctx.getSource(), "own"))
                .then(Commands.argument("sort", StringArgumentType.word())
                        .suggests((ctx, b) -> SharedSuggestionProvider.suggest(List.of("own", "total", "caused", "instrumented"), b))
                        .executes(ctx -> showMods(ctx.getSource(), StringArgumentType.getString(ctx, "sort"))));
    }

    static LiteralArgumentBuilder<CommandSourceStack> mod() {
        return Commands.literal("mod")
                .then(Commands.argument("modid", StringArgumentType.word())
                        .suggests((ctx, builder) -> {
                            ProfileResult p = source();
                            return SharedSuggestionProvider.suggest(
                                    p == null ? List.of() : p.mods().stream().map(m -> m.mod().id()).toList(), builder);
                        })
                        .executes(ctx -> showMod(ctx.getSource(), StringArgumentType.getString(ctx, "modid"))));
    }

    /** @return die anzuzeigende Analyse (letzte Lag-/manuelle, sonst letzte Normal-Stichprobe) */
    private static ProfileResult source() {
        ProfileResult p = ServerLagDetector.lastProfile();
        return p != null ? p : ServerLagDetector.lastNormal();
    }

    // ---------------------------------------------------------------- mods

    private static int showMods(CommandSourceStack src, String sort) {
        ProfileResult p = source();
        if (p == null) {
            send(src, Component.literal("[TickSleuth] " + L.tr("ticksleuth.cmd.mods.no_data")).withStyle(ChatFormatting.YELLOW));
            return 0;
        }
        String kind = kindName(p.kind());
        send(src, Component.literal(L.tr("ticksleuth.cmd.mods.title", kind, p.durationSeconds(), p.avgTickMs()))
                .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        if (p.betweenTicksMsPerTick() >= 0.5) {
            send(src, Component.literal(L.tr("ticksleuth.cmd.mods.between", p.betweenTicksMsPerTick())).withStyle(ChatFormatting.GRAY));
        }
        boolean sampler = p.sampler() != null;
        String legend = L.tr("ticksleuth.cmd.mods.legend");
        send(src, Component.literal(sampler ? L.tr("ticksleuth.cmd.mods.values", sortName(sort)) : L.tr("ticksleuth.cmd.mods.values_no_sampler"))
                .withStyle(s -> s.withColor(ChatFormatting.DARK_GRAY)
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(legend)))));

        List<ModCost> mods = new ArrayList<>(p.mods());
        mods.removeIf(m -> m.mod().equals(ModKey.JAVA));
        mods.sort(comparator(sort, sampler));
        int rank = 0;
        for (ModCost m : mods) {
            if (++rank > TOP_MODS) {
                break;
            }
            send(src, modLine(rank, m, p));
        }
        if (mods.isEmpty()) {
            send(src, Component.literal(L.tr("ticksleuth.cmd.mods.none")).withStyle(ChatFormatting.GRAY));
        }

        // Zuordnung vorher/nachher
        MutableComponent un = Component.literal(L.tr("ticksleuth.cmd.mods.unattributed")).withStyle(ChatFormatting.GRAY)
                .append(Component.literal(LagNotifier.percent(p.unattributedShare())).withStyle(ChatFormatting.WHITE));
        if (sampler) {
            un.append(Component.literal(L.tr("ticksleuth.cmd.mods.unattributed_instr", LagNotifier.percent(p.instrUnattributedShare())))
                    .withStyle(ChatFormatting.DARK_GRAY));
        }
        send(src, un);

        if (sampler) {
            SamplerResult.GroupResult server = p.sampler().server();
            if (server != null) {
                String vanilla = server.buckets().entrySet().stream()
                        .filter(e -> e.getKey().startsWith(de.ticksleuth.i18n.Labels.VANILLA))
                        .limit(3)
                        .map(e -> de.ticksleuth.i18n.Labels.subsystem(e.getKey().substring(de.ticksleuth.i18n.Labels.VANILLA.length()))
                                + " " + f2(e.getValue() / Math.max(1, p.ticks())))
                        .collect(Collectors.joining(" · "));
                if (!vanilla.isEmpty()) {
                    send(src, Component.literal(L.tr("ticksleuth.cmd.mods.vanilla", vanilla, p.unitLabel())).withStyle(ChatFormatting.GRAY));
                }
            }
            SamplerResult.WaitCost w = p.topWait();
            if (w != null && p.serverWaitMsPerTick() >= 0.2) {
                send(src, Component.literal(L.tr("ticksleuth.cmd.mods.waited", p.serverWaitMsPerTick(),
                        de.ticksleuth.i18n.Labels.waitReason(w.label()), w.initiator().displayName())).withStyle(ChatFormatting.YELLOW)
                        .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                Component.literal(L.tr("ticksleuth.cmd.mods.waiting_frame", w.waiter()))))));
            }
            String others = p.sampler().groups().stream()
                    .filter(g -> !g.name().equals(de.ticksleuth.sampler.ThreadGroups.SERVER) && g.busyMs() > 0)
                    .limit(3)
                    .map(g -> de.ticksleuth.i18n.Labels.threadGroup(g.name()) + " "
                            + L.pct(g.busyMs() / Math.max(0.001, p.sampler().durationSeconds()) / 1000))
                    .collect(Collectors.joining(" · "));
            if (!others.isEmpty()) {
                send(src, Component.literal(L.tr("ticksleuth.cmd.mods.threads", others)).withStyle(ChatFormatting.GRAY));
            }
        }
        if (p.mainCause() != null && p.kind() != ProfileData.Kind.NORMAL_SAMPLE) {
            send(src, Component.literal(L.tr("ticksleuth.chat.main_cause")).withStyle(ChatFormatting.GRAY)
                    .append(Component.literal(p.mainCause().mod().displayName()).withStyle(ChatFormatting.GOLD))
                    .append(Component.literal((p.mainCauseDetail() != null ? L.tr("ticksleuth.chat.mainly", p.mainCauseDetail()) : "")
                            + " – " + p.mainCauseReason()).withStyle(ChatFormatting.GRAY)));
        }
        send(src, Component.literal(L.tr("ticksleuth.cmd.mods.overhead", p.overhead().estimatedPercent())
                + (Double.isNaN(p.overhead().measuredPercent()) ? L.tr("ticksleuth.cmd.mods.overhead_unmeasured")
                        : L.tr(p.overhead().measuredReliable() ? "ticksleuth.cmd.mods.overhead_measured" : "ticksleuth.cmd.mods.overhead_measured_unsure",
                        p.overhead().measuredPercent(), p.overhead().measuredCiPercent(), p.overhead().measuredSamples()))
                + (sampler ? L.tr("ticksleuth.cmd.mods.sampler", p.sampler().backend()) + resolution(p) : "")).withStyle(ChatFormatting.DARK_GRAY));
        return 1;
    }

    /** Auflösung des Samplers: Werte in dieser Größenordnung sind statistisch nicht belastbar. */
    private static String resolution(ProfileResult p) {
        SamplerResult.GroupResult g = p.perFrame() ? p.sampler().group(de.ticksleuth.sampler.ThreadGroups.RENDER)
                : p.sampler().server();
        if (g == null || g.resolutionMs() <= 0 || p.ticks() <= 0) {
            return "";
        }
        return L.tr("ticksleuth.cmd.mods.resolution", f2(g.resolutionMs() / p.ticks()), p.unitLabel());
    }

    private static Comparator<ModCost> comparator(String sort, boolean sampler) {
        if (!sampler) {
            return Comparator.comparingDouble(ModCost::msPerTick).reversed();
        }
        return switch (sort) {
            case "total" -> Comparator.comparingDouble(ModCost::samplerTotalMs).reversed();
            case "caused" -> Comparator.comparingDouble(ModCost::bestMs).reversed();
            case "instrumented" -> Comparator.comparingDouble(ModCost::msPerTick).reversed();
            default -> Comparator.comparingDouble(ModCost::samplerSelfMs).reversed();
        };
    }

    private static String sortName(String sort) {
        return L.tr(switch (sort) {
            case "total" -> "ticksleuth.cmd.mods.sort.total";
            case "caused" -> "ticksleuth.cmd.mods.sort.caused";
            case "instrumented" -> "ticksleuth.cmd.mods.sort.instrumented";
            default -> "ticksleuth.cmd.mods.sort.own";
        });
    }

    /** Art der Analyse in der aktuellen Sprache. */
    static String kindName(ProfileData.Kind kind) {
        return L.tr(switch (kind) {
            case LAG -> "ticksleuth.kind_of.lag";
            case MANUAL -> "ticksleuth.kind_of.manual";
            case NORMAL_SAMPLE -> "ticksleuth.kind_of.normal";
            case CLIENT -> "ticksleuth.kind_of.client";
        });
    }

    private static MutableComponent modLine(int rank, ModCost m, ProfileResult p) {
        MutableComponent line = Component.literal(String.format(Locale.ROOT, "%2d. ", rank)).withStyle(ChatFormatting.GRAY)
                .append(Component.literal(m.mod().displayName()).withStyle(m.mod().isInfrastructure() ? ChatFormatting.WHITE : ChatFormatting.GOLD));
        if (m.hasSampler()) {
            line.append(Component.literal("  [S] " + f2(m.samplerSelfMs()) + " / " + f2(m.samplerTotalMs())).withStyle(ChatFormatting.WHITE));
        }
        if (m.msPerTick() > 0) {
            line.append(Component.literal("  [I] " + f2(m.msPerTick())).withStyle(ChatFormatting.AQUA));
        }
        double delta = m.deltaMsPerTick();
        if (!Double.isNaN(delta) && Math.abs(delta) >= 0.05) {
            line.append(Component.literal("  " + (delta > 0 ? "▲ +" : "▼ ") + f2(delta))
                    .withStyle(delta > 0 ? ChatFormatting.RED : ChatFormatting.GREEN));
        }
        StringBuilder hover = new StringBuilder();
        hover.append(L.tr("ticksleuth.cmd.mods.hover.caused", f2(m.bestMs()), LagNotifier.percent(m.bestShare())));
        if (m.hasSampler() && m.samplerViaMixinMs() > 0.005) {
            hover.append('\n').append(L.tr("ticksleuth.cmd.mods.hover.via_mixin", f2(m.samplerViaMixinMs())));
        }
        if (m.hasSampler() && m.samplerWrappedMs() > 0.005) {
            hover.append('\n').append(L.tr("ticksleuth.cmd.mods.hover.wrapped", f2(m.samplerWrappedMs())));
        }
        String cats = categoryBreakdown(m);
        if (!cats.isEmpty()) {
            hover.append("\n[I] ").append(cats.replace("\n", "\n[I] "));
        }
        if (!m.topMethods().isEmpty()) {
            hover.append('\n').append(L.tr("ticksleuth.cmd.mods.hover.top_method", m.topMethods().get(0).method()));
        }
        if (!Double.isNaN(m.normalBestMs())) {
            hover.append('\n').append(L.tr("ticksleuth.cmd.mods.hover.normal", f2(m.normalBestMs())));
        }
        hover.append('\n').append(L.tr("ticksleuth.cmd.mods.hover.click"));
        String cmd = "/ticksleuth mod " + m.mod().id();
        line.withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover.toString())))
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, cmd)));
        return line;
    }

    // ----------------------------------------------------------------- mod

    private static int showMod(CommandSourceStack src, String modId) {
        ProfileResult p = source();
        if (p == null) {
            return showMods(src, "own");
        }
        ModCost m = p.mod(modId);
        if (m == null) {
            send(src, Component.literal("[TickSleuth] " + L.tr("ticksleuth.cmd.mod.unknown", modId))
                    .withStyle(ChatFormatting.YELLOW));
            return 0;
        }
        send(src, Component.literal("===== TickSleuth – " + m.mod().displayName() + " (" + m.mod().id() + ") =====")
                .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        send(src, Component.literal(L.tr("ticksleuth.cmd.mod.caused", f2(m.bestMs()), LagNotifier.percent(m.bestShare()))
                + (Double.isNaN(m.normalBestMs()) ? "" : L.tr("ticksleuth.cmd.mod.normal", f2(m.normalBestMs()))))
                .withStyle(ChatFormatting.WHITE));
        if (m.hasSampler()) {
            MutableComponent s = Component.literal(L.tr("ticksleuth.cmd.mod.sampler", f2(m.samplerSelfMs()), f2(m.samplerTotalMs()),
                    f2(m.samplerCulpritMs()))).withStyle(ChatFormatting.GRAY);
            if (m.samplerViaMixinMs() > 0.005) {
                s.append(Component.literal(L.tr("ticksleuth.cmd.mod.via_mixin", f2(m.samplerViaMixinMs()))).withStyle(ChatFormatting.LIGHT_PURPLE));
            }
            send(src, s);
            if (m.samplerWrappedMs() > 0.005) {
                send(src, Component.literal(L.tr("ticksleuth.cmd.mod.wrapped", f2(m.samplerWrappedMs()))).withStyle(ChatFormatting.DARK_PURPLE));
            }
        }
        String cats = categoryBreakdown(m);
        if (!cats.isEmpty()) {
            send(src, Component.literal("[I] " + f2(m.msPerTick()) + " ms/" + p.unitLabel() + ": " + cats.replace("\n", " · ")).withStyle(ChatFormatting.AQUA));
        }

        if (!m.topMethods().isEmpty()) {
            send(src, Component.literal(L.tr("ticksleuth.cmd.mod.top_methods")).withStyle(ChatFormatting.GOLD));
            for (SamplerResult.MethodCost mc : m.topMethods()) {
                MutableComponent line = Component.literal(" " + mc.method()).withStyle(ChatFormatting.WHITE)
                        .append(Component.literal(" – " + f2(mc.ms()) + " ms/" + p.unitLabel()).withStyle(ChatFormatting.GRAY));
                if (mc.mixinFrom() != null) {
                    line.append(Component.literal(L.tr("ticksleuth.cmd.mod.method_mixin", mc.mixinFrom())).withStyle(ChatFormatting.LIGHT_PURPLE));
                }
                send(src, line);
            }
        }

        List<TypeCost> types = p.types().stream().filter(t -> t.mod().equals(m.mod())).limit(TOP_TYPES).toList();
        if (!types.isEmpty()) {
            send(src, Component.literal(L.tr("ticksleuth.cmd.mod.types")).withStyle(ChatFormatting.GOLD));
        }
        for (TypeCost t : types) {
            MutableComponent line = Component.literal(" " + t.id()).withStyle(ChatFormatting.WHITE)
                    .append(Component.literal(" (" + t.category().displayName() + ")").withStyle(ChatFormatting.DARK_GRAY))
                    .append(Component.literal(L.tr("ticksleuth.cmd.mod.type_value", f2(t.msPerTick()), Math.round(t.instancesPerTick()),
                            f1(t.microsPerCall()))).withStyle(ChatFormatting.GRAY));
            if (!t.mixinMods().isEmpty()) {
                String mx = t.mixinMods().stream().limit(4).map(ModKey::displayName).collect(Collectors.joining(", "));
                String mixinHover = L.tr("ticksleuth.cmd.mod.mixins_hover") + "\n"
                        + t.mixinMods().stream().map(ModKey::displayName).collect(Collectors.joining("\n"));
                line.append(Component.literal(" [Mixins: " + mx + (t.mixinMods().size() > 4 ? ", …" : "") + "]")
                        .withStyle(s -> s.withColor(ChatFormatting.LIGHT_PURPLE)
                                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(mixinHover)))));
            }
            send(src, line);
        }
        return 1;
    }

    // -------------------------------------------------------------- Helfer

    private static String categoryBreakdown(ModCost m) {
        StringBuilder sb = new StringBuilder();
        for (Category c : Category.values()) {
            double v = m.categoryMsPerTick()[c.ordinal()];
            if (v > 0.0005) {
                if (!sb.isEmpty()) {
                    sb.append('\n');
                }
                sb.append(c.displayName()).append(": ").append(f2(v));
            }
        }
        return sb.toString();
    }

    private static void send(CommandSourceStack src, Component message) {
        src.sendSuccess(() -> message, false);
    }

    private static String f1(double v) {
        return L.num(v, 1);
    }

    private static String f2(double v) {
        return L.num(v, 2);
    }
}
