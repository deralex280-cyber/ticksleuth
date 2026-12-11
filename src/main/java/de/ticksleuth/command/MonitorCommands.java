package de.ticksleuth.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.i18n.L;
import de.ticksleuth.environment.EnvironmentChecks;
import de.ticksleuth.monitor.ClientPerformance;
import de.ticksleuth.monitor.GcMonitor;
import de.ticksleuth.monitor.LagEvent;
import de.ticksleuth.monitor.LagHistory;
import de.ticksleuth.monitor.ServerLagDetector;
import de.ticksleuth.monitor.ServerTickMonitor;
import de.ticksleuth.report.LagNotifier;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.util.List;

/**
 * Befehle rund um den Dauer-Monitor:
 * <ul>
 *   <li>/ticksleuth status – aktuelle MSPT/TPS/GC/FPS und Zustand der Lag-Erkennung</li>
 *   <li>/ticksleuth spikes – die letzten erkannten Lags</li>
 *   <li>/ticksleuth start [seconds] / stop – manuelles Profiling-Fenster</li>
 * </ul>
 */
final class MonitorCommands {


    private MonitorCommands() {
    }

    static LiteralArgumentBuilder<CommandSourceStack> status() {
        return Commands.literal("status").executes(ctx -> showStatus(ctx.getSource()));
    }

    static LiteralArgumentBuilder<CommandSourceStack> spikes() {
        return Commands.literal("spikes").executes(ctx -> showSpikes(ctx.getSource()));
    }

    static LiteralArgumentBuilder<CommandSourceStack> start() {
        return Commands.literal("start")
                .executes(ctx -> startProfiling(ctx.getSource(), 0))
                .then(Commands.argument("seconds", IntegerArgumentType.integer(5, 600))
                        .executes(ctx -> startProfiling(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "seconds"))));
    }

    static LiteralArgumentBuilder<CommandSourceStack> stop() {
        return Commands.literal("stop").executes(ctx -> stopProfiling(ctx.getSource()));
    }

    // -------------------------------------------------------------- status

    private static int showStatus(CommandSourceStack src) {
        send(src, Component.literal(L.tr("ticksleuth.cmd.status.title")).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        // Teil B2: Modus und was der Dauer-Monitor gerade kostet
        send(src, label(L.tr("ticksleuth.cmd.status.monitor")).append(Component.literal(MonitorModeCommand.modeValue()).withStyle(ChatFormatting.WHITE))
                .append(Component.literal(" – " + MonitorModeCommand.runningLine()).withStyle(ChatFormatting.DARK_GRAY)));
        if (!de.ticksleuth.monitor.MonitorControl.ticking()) {
            send(src, Component.literal(" " + L.tr("ticksleuth.cmd.status.no_live_values")).withStyle(ChatFormatting.GRAY));
            return 1;
        }

        double m1 = ServerTickMonitor.msptOverTicks(20);
        double m10 = ServerTickMonitor.msptOverTicks(200);
        double m60 = ServerTickMonitor.msptOverTicks(1200);
        MutableComponent mspt = label(L.tr("ticksleuth.cmd.status.mspt"))
                .append(msptValue(m1)).append(sep()).append(msptValue(m10)).append(sep()).append(msptValue(m60));
        if (ServerLagDetector.BASELINE.isLearned()) {
            mspt.append(Component.literal(L.tr("ticksleuth.cmd.status.normal", ServerLagDetector.BASELINE.mean(),
                    ServerLagDetector.BASELINE.stdDev())).withStyle(ChatFormatting.DARK_GRAY));
        }
        send(src, mspt);

        send(src, label(L.tr("ticksleuth.cmd.status.tps"))
                .append(tpsValue(ServerTickMonitor.tps(1))).append(sep())
                .append(tpsValue(ServerTickMonitor.tps(10))).append(sep())
                .append(tpsValue(ServerTickMonitor.tps(60))));

        send(src, label(L.tr("ticksleuth.cmd.status.longest")).append(msptValue(ServerTickMonitor.maxTickMs(60))));

        GcMonitor.Window gc = new GcMonitor.Window();
        GcMonitor.collect(System.nanoTime() - 60_000_000_000L, gc);
        MutableComponent gcLine = label(L.tr("ticksleuth.cmd.status.gc")).append(Component.literal(L.tr("ticksleuth.cmd.status.gc_value", gc.count, gc.pauseMs,
                gc.maxPauseMs)).withStyle(gc.maxPauseMs > 100 ? ChatFormatting.YELLOW : ChatFormatting.WHITE));
        GcMonitor.GcEvent last = GcMonitor.last();
        if (last != null) {
            gcLine.append(Component.literal(L.tr("ticksleuth.cmd.status.gc_last", last.gcName(), last.durationMs(),
                    last.heapAfterPercent())).withStyle(ChatFormatting.DARK_GRAY));
        }
        send(src, gcLine);

        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        long heapMax = heap.getMax() > 0 ? heap.getMax() : Runtime.getRuntime().maxMemory();
        send(src, label(L.tr("ticksleuth.cmd.status.heap")).append(Component.literal(L.tr("ticksleuth.cmd.status.of",
                EnvironmentChecks.gb(heap.getUsed()), EnvironmentChecks.gb(heapMax))).withStyle(ChatFormatting.WHITE)));

        if (ClientPerformance.available) {
            String base = ClientPerformance.baselineLearned ? L.tr("ticksleuth.cmd.status.client_normal", ClientPerformance.baselineFps) : "";
            send(src, label(L.tr("ticksleuth.cmd.status.client")).append(Component.literal(L.tr("ticksleuth.cmd.status.client_value",
                    ClientPerformance.fps, base, ClientPerformance.avgFrameMs, ClientPerformance.maxFrameMs)
                    + (ClientPerformance.profiling ? L.tr("ticksleuth.cmd.status.client_running") : "")).withStyle(ChatFormatting.WHITE)));
        }

        send(src, label(L.tr("ticksleuth.cmd.status.detection")).append(monitorState()));
        long normalAge = ServerLagDetector.lastNormalAgeSeconds();
        String normal = ServerLagDetector.isNormalSampleRunning() ? L.tr("ticksleuth.cmd.status.normal_running")
                : normalAge < 0 ? L.tr("ticksleuth.cmd.status.normal_none")
                : L.tr("ticksleuth.cmd.status.normal_ago", normalAge / 60);
        send(src, label(L.tr("ticksleuth.cmd.status.normal_sample")).append(Component.literal(normal).withStyle(ChatFormatting.WHITE)));
        send(src, label(L.tr("ticksleuth.cmd.status.sampler")).append(Component.literal(
                TickSleuthConfig.get(TickSleuthConfig.SAMPLER_ENABLED) ? de.ticksleuth.sampler.StackSampler.backendName().get()
                        : L.tr("ticksleuth.cmd.status.off")).withStyle(ChatFormatting.WHITE)));
        de.ticksleuth.monitor.SelfTest.Result st = de.ticksleuth.monitor.SelfTest.last(de.ticksleuth.monitor.SelfTest.Mode.FULL);
        String progress = de.ticksleuth.monitor.SelfTest.progress();
        send(src, label(L.tr("ticksleuth.cmd.status.overhead")).append(Component.literal(progress != null ? L.tr("ticksleuth.cmd.status.selftest_running", progress)
                : st != null ? de.ticksleuth.monitor.SelfTest.summary(st)
                : L.tr("ticksleuth.cmd.status.overhead_none")).withStyle(ChatFormatting.WHITE)));
        return 1;
    }

    private static Component monitorState() {
        if (ServerLagDetector.isActive()) {
            return Component.literal(L.tr("ticksleuth.cmd.status.analysis_running", ServerLagDetector.remainingSeconds(),
                    ServerLagDetector.currentTrigger())).withStyle(ChatFormatting.GOLD);
        }
        if (de.ticksleuth.monitor.MonitorControl.mode() != de.ticksleuth.monitor.MonitorMode.AUTO) {
            return Component.literal(L.tr("ticksleuth.cmd.status.no_auto")).withStyle(ChatFormatting.GRAY);
        }
        long warmup = TickSleuthConfig.get(TickSleuthConfig.WARMUP_SECONDS) - ServerTickMonitor.secondsSinceStart();
        if (warmup > 0) {
            return Component.literal(L.tr("ticksleuth.cmd.status.warmup", warmup)).withStyle(ChatFormatting.GRAY);
        }
        int loading = de.ticksleuth.monitor.LoadingPhase.SERVER.seconds(System.nanoTime());
        if (loading >= 0) {
            // 1.0.1: Ladephase – Analysen darin werden nicht bewertet
            return Component.literal(L.tr("ticksleuth.cmd.status.loading", loading)).withStyle(ChatFormatting.GRAY);
        }
        if (!ServerLagDetector.BASELINE.isLearned()) {
            return Component.literal(L.tr("ticksleuth.cmd.status.learning", ServerLagDetector.BASELINE.samples())).withStyle(ChatFormatting.GRAY);
        }
        if (ServerLagDetector.isElevated()) {
            long wait = ServerLagDetector.cooldownRemainingSeconds();
            return Component.literal(L.tr("ticksleuth.cmd.status.elevated") + (wait > 0
                    ? L.tr("ticksleuth.cmd.status.next_in", wait) : "")).withStyle(ChatFormatting.YELLOW);
        }
        String auto = TickSleuthConfig.get(TickSleuthConfig.AUTO_PROFILING) ? "" : L.tr("ticksleuth.cmd.status.auto_off");
        return Component.literal(L.tr("ticksleuth.cmd.status.ok") + auto).withStyle(ChatFormatting.GREEN);
    }

    // -------------------------------------------------------------- spikes

    private static int showSpikes(CommandSourceStack src) {
        List<LagEvent> events = LagHistory.latest(10);
        send(src, Component.literal(L.tr("ticksleuth.cmd.spikes.title")).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        if (events.isEmpty()) {
            send(src, Component.literal(L.tr("ticksleuth.cmd.spikes.none")).withStyle(ChatFormatting.GREEN));
            return 1;
        }
        for (LagEvent e : events) {
            String hover = e.type().description()
                    + "\n" + L.tr("ticksleuth.chat.trigger", e.trigger())
                    + "\n" + L.tr("ticksleuth.cmd.spikes.duration", e.durationSeconds(), e.lagSeconds())
                    + "\n" + L.tr("ticksleuth.cmd.spikes.gc", e.gcCount(), e.gcPauseMs(), e.maxGcPauseMs())
                    + (e.heapAfterGcPercent() > 0 ? L.tr("ticksleuth.cmd.spikes.heap", e.heapAfterGcPercent()) : "")
                    + "\n" + L.tr("ticksleuth.chat.report_file", "config/ticksleuth/reports/" + e.reportFile());
            send(src, Component.literal(" #" + e.id() + " " + L.dateTime(e.start()) + " ").withStyle(ChatFormatting.GRAY)
                    .append(Component.literal(sideLabel(e.side()) + ": " + e.type().displayName() + (e.manual() ? L.tr("ticksleuth.cmd.spikes.manual") : ""))
                            .withStyle(ChatFormatting.YELLOW))
                    .append(Component.literal(" – " + LagNotifier.details(e)).withStyle(ChatFormatting.WHITE))
                    .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover)))));
        }
        return 1;
    }

    // ---------------------------------------------------------- start/stop

    private static int startProfiling(CommandSourceStack src, int seconds) {
        if (MonitorModeCommand.refuseWhenOff(src)) {
            return 0;
        }
        if (!ServerLagDetector.startManual(seconds)) {
            send(src, Component.literal("[TickSleuth] " + L.tr("ticksleuth.cmd.start.running", ServerLagDetector.remainingSeconds()))
                    .withStyle(ChatFormatting.YELLOW));
            return 0;
        }
        int duration = seconds > 0 ? seconds : TickSleuthConfig.get(TickSleuthConfig.AUTO_PROFILE_SECONDS);
        String started = L.tr("ticksleuth.cmd.start.started", duration);
        src.sendSuccess(() -> Component.literal("[TickSleuth] " + started).withStyle(ChatFormatting.AQUA), true);
        return 1;
    }

    private static int stopProfiling(CommandSourceStack src) {
        if (!ServerLagDetector.stopManual(src.getServer())) {
            send(src, Component.literal("[TickSleuth] " + L.tr("ticksleuth.cmd.stop.none")).withStyle(ChatFormatting.YELLOW));
            return 0;
        }
        String stopped = L.tr("ticksleuth.cmd.stop.done");
        src.sendSuccess(() -> Component.literal("[TickSleuth] " + stopped).withStyle(ChatFormatting.AQUA), true);
        return 1;
    }

    // -------------------------------------------------------------- Helfer

    private static MutableComponent label(String text) {
        return Component.literal(text + ": ").withStyle(ChatFormatting.GRAY);
    }

    private static Component sep() {
        return Component.literal(" · ").withStyle(ChatFormatting.DARK_GRAY);
    }

    private static Component msptValue(double ms) {
        ChatFormatting color = ms >= 50 ? ChatFormatting.RED : ms >= 30 ? ChatFormatting.YELLOW : ChatFormatting.GREEN;
        return Component.literal(f1(ms) + " ms").withStyle(color);
    }

    private static Component tpsValue(double tps) {
        double target = ServerTickMonitor.targetTps();
        ChatFormatting color = tps >= target * 0.95 ? ChatFormatting.GREEN
                : tps >= target * 0.75 ? ChatFormatting.YELLOW : ChatFormatting.RED;
        return Component.literal(f1(tps)).withStyle(color);
    }

    private static void send(CommandSourceStack src, Component message) {
        src.sendSuccess(() -> message, false);
    }

    private static String f1(double v) {
        return L.num(v, 1);
    }

    /** "Server"/"Client" in der aktuellen Sprache. */
    static String sideLabel(String side) {
        return L.tr("Client".equals(side) ? "ticksleuth.side.client" : "ticksleuth.side.server");
    }
}
