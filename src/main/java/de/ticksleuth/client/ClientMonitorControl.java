package de.ticksleuth.client;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.client.gui.TickSleuthClientConfig;
import de.ticksleuth.i18n.L;
import de.ticksleuth.monitor.GcMonitor;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;

import java.util.function.Consumer;

/**
 * Teil B2: FPS-Überwachung des eigenen Clients an/aus (jeder Spieler für sich, ohne OP-Rechte): /ticksleuth client monitor
 * [on|off], Fenster → Einstellungen, ticksleuth-client.toml general.fpsMonitor.
 * <p>
 * Aus: Der Bild-Listener ({@link ClientFrameMonitor}) ist abgemeldet – keine FPS-Messung, keine automatischen Client-Analysen.
 * Eine Client-Analyse von Hand (Knopf im Fenster) meldet ihn für ihre Dauer an.
 * <p>
 * Der Befehl ist ein Client-Befehl: NeoForge führt ihn lokal aus; alle anderen /ticksleuth-Befehle gehen weiter an den Server.
 */
public final class ClientMonitorControl {

    private static final Consumer<RenderFrameEvent.Pre> FRAME = ClientFrameMonitor::onRenderFramePre;
    private static volatile boolean registered;

    private ClientMonitorControl() {
    }

    /** @return true, wenn die FPS-Überwachung eingeschaltet ist (Einstellung) */
    public static boolean enabled() {
        return TickSleuthClientConfig.get(TickSleuthClientConfig.FPS_MONITOR);
    }

    /** @return true, wenn der Bild-Listener gerade angemeldet ist */
    public static boolean registered() {
        return registered;
    }

    /** Jeder Client-Tick (Render-Thread): Anmeldung an die Einstellung bzw. eine laufende Analyse anpassen. */
    static void onClientTick(ClientTickEvent.Post event) {
        refresh();
    }

    /** Render-Thread. */
    public static void refresh() {
        boolean want = enabled() || ClientFrameMonitor.remainingSeconds() >= 0;
        if (want && !registered) {
            ClientFrameMonitor.resumeAfterGap();
            NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, FRAME);
            GcMonitor.setNeeded("client", true);
            registered = true;
            TickSleuth.LOGGER.debug("[TickSleuth] Client FPS monitor registered.");
        } else if (!want && registered) {
            NeoForge.EVENT_BUS.unregister(FRAME);
            GcMonitor.setNeeded("client", false);
            registered = false;
            ClientFrameMonitor.onStopped();
            TickSleuth.LOGGER.debug("[TickSleuth] Client FPS monitor unregistered.");
        }
    }

    /** Render-Thread: Einstellung ändern (Befehl, Fenster). */
    public static void setEnabled(boolean on) {
        TickSleuthClientConfig.set(TickSleuthClientConfig.FPS_MONITOR, on);
        refresh();
    }

    /** "0,0012 ms pro Bild" bzw. "noch nicht gemessen". */
    public static String cost() {
        double ms = ClientFrameMonitor.ownCostMsPerFrame();
        return ms < 0 ? L.tr("ticksleuth.monitor.cost_unknown") : L.tr("ticksleuth.client_monitor.cost", L.num(ms, ms < 0.01 ? 4 : 3));
    }

    /** /ticksleuth client monitor [on|off] (und /ts …) als Client-Befehl. */
    static void register(RegisterClientCommandsEvent event) {
        for (String root : new String[]{"ticksleuth", "ts"}) {
            event.getDispatcher().register(Commands.literal(root)
                    .then(Commands.literal("client")
                            .then(Commands.literal("monitor")
                                    .executes(ctx -> {
                                        show(ctx.getSource());
                                        return 1;
                                    })
                                    .then(Commands.literal("on").executes(ctx -> {
                                        set(ctx.getSource(), true);
                                        return 1;
                                    }))
                                    .then(Commands.literal("off").executes(ctx -> {
                                        set(ctx.getSource(), false);
                                        return 1;
                                    })))));
        }
    }

    private static void show(net.minecraft.commands.CommandSourceStack src) {
        src.sendSuccess(() -> Component.literal("[TickSleuth] ").withStyle(ChatFormatting.AQUA)
                .append(Component.literal(L.tr(enabled() ? "ticksleuth.client_monitor.state_on" : "ticksleuth.client_monitor.state_off", cost()))
                        .withStyle(ChatFormatting.WHITE)), false);
        src.sendSuccess(() -> Component.literal(" " + L.tr("ticksleuth.client_monitor.change")).withStyle(ChatFormatting.GRAY), false);
    }

    private static void set(net.minecraft.commands.CommandSourceStack src, boolean on) {
        setEnabled(on);
        src.sendSuccess(() -> Component.literal("[TickSleuth] ").withStyle(ChatFormatting.AQUA)
                .append(Component.literal(L.tr(on ? "ticksleuth.client_monitor.set_on" : "ticksleuth.client_monitor.set_off"))
                        .withStyle(ChatFormatting.GREEN)), false);
        String text = on ? L.tr("ticksleuth.client_monitor.explain_on", cost()) : L.tr("ticksleuth.client_monitor.explain_off");
        for (String line : text.split("\n")) {
            src.sendSuccess(() -> Component.literal(" " + line).withStyle(ChatFormatting.GRAY), false);
        }
    }
}
