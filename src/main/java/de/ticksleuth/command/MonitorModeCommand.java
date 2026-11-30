package de.ticksleuth.command;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import de.ticksleuth.i18n.L;
import de.ticksleuth.monitor.MonitorControl;
import de.ticksleuth.monitor.MonitorMode;
import de.ticksleuth.monitor.ServerTickMonitor;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Teil B2: /ticksleuth monitor [auto|manual|off|pause &lt;minuten&gt;] – Modus des Server-Monitors (nur Admins, im Einzelspieler der
 * Spieler selbst). Ohne Wert: aktueller Modus, was gerade läuft und was der Dauer-Monitor kostet.
 */
public final class MonitorModeCommand {

    private MonitorModeCommand() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> monitor() {
        return Commands.literal("monitor")
                .executes(ctx -> show(ctx.getSource()))
                .then(Commands.literal("auto").executes(ctx -> set(ctx.getSource(), MonitorMode.AUTO)))
                .then(Commands.literal("manual").executes(ctx -> set(ctx.getSource(), MonitorMode.MANUAL)))
                .then(Commands.literal("off").executes(ctx -> set(ctx.getSource(), MonitorMode.OFF)))
                .then(Commands.literal("pause")
                        .executes(ctx -> pause(ctx.getSource(), 30))
                        .then(Commands.argument("minutes", IntegerArgumentType.integer(1, 1440))
                                .executes(ctx -> pause(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "minutes")))));
    }

    private static int show(CommandSourceStack src) {
        send(src, Component.literal("[TickSleuth] ").withStyle(ChatFormatting.AQUA)
                .append(Component.literal(modeLine()).withStyle(ChatFormatting.WHITE)));
        send(src, Component.literal(" " + runningLine()).withStyle(ChatFormatting.GRAY));
        // Nachweis: wie oft TickSleuth' Tick-Listener seit dem letzten Umschalten aufgerufen wurden (off: 0) und ob die
        // GC-Überwachung angemeldet ist
        long seconds = Math.max(0, (System.currentTimeMillis() - MonitorControl.sinceMillis()) / 1000);
        send(src, Component.literal(" " + L.tr("ticksleuth.monitor.check", MonitorControl.callsSince(), seconds,
                gcState(),
                L.tr(de.ticksleuth.core.Profiling.active ? "ticksleuth.on" : "ticksleuth.off"))).withStyle(ChatFormatting.DARK_GRAY));
        send(src, choices());
        return 1;
    }

    /** "Monitor-Modus: auto" bzw. "… auto (Pause, noch 12 min)". */
    public static String modeLine() {
        return L.tr("ticksleuth.monitor.line", modeValue());
    }

    /** Nur der Modus, ggf. mit Pause: "auto (pausiert, noch 12 min)". */
    public static String modeValue() {
        String pause = MonitorControl.paused()
                ? L.tr("ticksleuth.monitor.paused_suffix", Math.max(1, (MonitorControl.pauseRemainingSeconds() + 59) / 60)) : "";
        return MonitorControl.configured().displayName() + pause;
    }

    /** Was gerade läuft und was es kostet (für /ticksleuth monitor und /ticksleuth status). */
    public static String runningLine() {
        if (!MonitorControl.ticking()) {
            return MonitorControl.mode() == MonitorMode.OFF ? L.tr("ticksleuth.monitor.running_off") : L.tr("ticksleuth.monitor.running_manual");
        }
        if (MonitorControl.mode() != MonitorMode.AUTO) {
            return L.tr("ticksleuth.monitor.running_session");
        }
        return L.tr("ticksleuth.monitor.running_auto", cost());
    }

    /** GC-Listener aus Sicht des Servers; im Einzelspieler kann ihn die FPS-Überwachung des eigenen Clients noch brauchen. */
    private static String gcState() {
        if (de.ticksleuth.monitor.GcMonitor.isNeededBy("server")) {
            return L.tr("ticksleuth.on");
        }
        return de.ticksleuth.monitor.GcMonitor.isInstalled() ? L.tr("ticksleuth.monitor.gc_client_only") : L.tr("ticksleuth.off");
    }

    /** Eigene Kosten des Dauer-Monitors pro Tick ("0,004 ms") oder "noch nicht gemessen". */
    public static String cost() {
        double ms = ServerTickMonitor.ownCostMsPerTick();
        return ms < 0 ? L.tr("ticksleuth.monitor.cost_unknown") : L.tr("ticksleuth.monitor.cost", L.num(ms, ms < 0.01 ? 4 : 3));
    }

    private static MutableComponent choices() {
        MutableComponent c = Component.literal(" " + L.tr("ticksleuth.monitor.change")).withStyle(ChatFormatting.GRAY);
        for (MonitorMode m : MonitorMode.values()) {
            c.append(button("[" + m.id + "]", "/ticksleuth monitor " + m.id, L.tr("ticksleuth.monitor.explain." + m.id + ".short")));
        }
        c.append(button("[pause 30]", "/ticksleuth monitor pause 30", L.tr("ticksleuth.monitor.pause_hover")));
        return c;
    }

    private static MutableComponent button(String text, String cmd, String hover) {
        return Component.literal(" " + text).withStyle(ChatFormatting.AQUA).withStyle(s -> s
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, cmd))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
    }

    private static int set(CommandSourceStack src, MonitorMode m) {
        MonitorControl.setMode(m);
        explain(src, m);
        return 1;
    }

    private static int pause(CommandSourceStack src, int minutes) {
        if (MonitorControl.configured() != MonitorMode.AUTO) {
            src.sendFailure(Component.literal("[TickSleuth] " + L.tr("ticksleuth.monitor.pause_only_auto", MonitorControl.configured().displayName())));
            return 0;
        }
        MonitorControl.pause(minutes);
        send(src, Component.literal("[TickSleuth] ").withStyle(ChatFormatting.AQUA)
                .append(Component.literal(L.tr("ticksleuth.monitor.paused", minutes)).withStyle(ChatFormatting.WHITE)));
        return 1;
    }

    /** Kurze Erklärung im Chat, was im neuen Modus läuft und was nicht. */
    static void explain(CommandSourceStack src, MonitorMode m) {
        send(src, Component.literal("[TickSleuth] ").withStyle(ChatFormatting.AQUA)
                .append(Component.literal(L.tr("ticksleuth.monitor.set", m.displayName())).withStyle(ChatFormatting.GREEN)));
        String text = m == MonitorMode.AUTO ? L.tr("ticksleuth.monitor.explain.auto", cost()) : L.tr("ticksleuth.monitor.explain." + m.id);
        for (String line : text.split("\n")) {
            send(src, Component.literal(" " + line).withStyle(ChatFormatting.GRAY));
        }
        // Einzelspieler: die eigene FPS-Überwachung ist getrennt (Client)
        ServerPlayer p = src.getPlayer();
        if (m != MonitorMode.AUTO && p != null && !src.getServer().isDedicatedServer()) {
            send(src, Component.literal(" " + L.tr("ticksleuth.monitor.client_hint")).withStyle(ChatFormatting.DARK_GRAY));
        }
    }

    /** Wie {@link #explain}, für eine Änderung im Fenster. */
    public static void explainTo(ServerPlayer player, MonitorMode m) {
        explain(player.createCommandSourceStack(), m);
    }

    /**
     * Teil B2, Modus off: Messbefehle ablehnen (nur die Befehle zum Umschalten bleiben nutzbar).
     *
     * @return true, wenn abgelehnt
     */
    public static boolean refuseWhenOff(CommandSourceStack src) {
        if (MonitorControl.mode() != MonitorMode.OFF) {
            return false;
        }
        src.sendFailure(Component.literal("[TickSleuth] " + L.tr("ticksleuth.monitor.off_refused")));
        return true;
    }

    /** Pause vorbei: Admins online kurz informieren (Server-Thread). */
    public static void announcePauseOver(MinecraftServer server) {
        if (server == null) {
            return;
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.hasPermissions(de.ticksleuth.config.TickSleuthConfig.commandPermissionLevel()) || server.isSingleplayerOwner(p.getGameProfile())) {
                try (L.Scope ignored = L.use(p)) {
                    p.sendSystemMessage(Component.literal("[TickSleuth] ").withStyle(ChatFormatting.AQUA)
                            .append(Component.literal(L.tr("ticksleuth.monitor.pause_over")).withStyle(ChatFormatting.GRAY)));
                }
            }
        }
    }

    private static void send(CommandSourceStack src, Component c) {
        src.sendSuccess(() -> c, false);
    }
}
