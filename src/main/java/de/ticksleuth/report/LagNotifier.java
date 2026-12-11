package de.ticksleuth.report;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.i18n.L;
import de.ticksleuth.analysis.ModCost;
import de.ticksleuth.analysis.ProfileResult;
import de.ticksleuth.monitor.LagEvent;
import de.ticksleuth.sampler.SamplerResult;
import de.ticksleuth.monitor.LagType;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;


/**
 * Kurze Chat-Meldungen an OPs bei erkannten Lags – abschaltbar und mit Abklingzeit.
 * Der Server übersetzt jede Meldung selbst in die Sprache des Empfängers (Vanilla-Clients kennen die Schlüssel nicht).
 */
public final class LagNotifier {

    private static long lastNotifyNanos;

    private LagNotifier() {
    }

    /** Muss auf dem Server-Thread aufgerufen werden. */
    public static void notifyOps(MinecraftServer server, LagEvent event) {
        if (!TickSleuthConfig.get(TickSleuthConfig.CHAT_NOTIFICATIONS)) {
            return;
        }
        long now = System.nanoTime();
        long cooldown = TickSleuthConfig.get(TickSleuthConfig.CHAT_COOLDOWN_SECONDS) * 1_000_000_000L;
        // Manuelle Analysen werden immer gemeldet, automatische nur nach Ablauf der Abklingzeit.
        if (!event.manual() && lastNotifyNanos != 0 && now - lastNotifyNanos < cooldown) {
            return;
        }
        if (!event.manual() && isRepeat(event, now)) {
            TickSleuth.LOGGER.debug("[TickSleuth] Same cause as last time, unchanged – not reported in chat again: {}",
                    event.assessment().topProblem().title());
            return;
        }
        int level = TickSleuthConfig.commandPermissionLevel();
        java.util.List<ServerPlayer> recipients = new java.util.ArrayList<>();
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (player.hasPermissions(level) || server.isSingleplayerOwner(player.getGameProfile())) {
                recipients.add(player);
            }
        }
        if (recipients.isEmpty()) {
            // Phase 10, Teil B: ohne Empfänger keine Abklingzeit starten – sonst fiel die nächste Meldung an einen
            // gerade beigetretenen OP bis zu cooldownSeconds lang aus
            TickSleuth.LOGGER.debug("[TickSleuth] No OP online – lag not reported in chat (report is saved).");
            return;
        }
        if (!event.loadingPhase()) {
            // Ladephase: kurze Meldung, sperrt aber keine echte Lag-Meldung danach
            if (!event.manual()) {
                lastNotifyNanos = now;
            }
            remember(event, now);
        }
        for (ServerPlayer player : recipients) {
            {
                // jede Meldung in der Sprache des Empfängers
                try (L.Scope ignored = L.use(player)) {
                    MutableComponent message = buildMessage(event);
                    // Phase 9: Spieler mit TickSleuth auf dem Client bekommen zusätzlich einen Link, der das Fenster öffnet
                    if (de.ticksleuth.gui.GuiNetwork.hasTickSleuth(player)) {
                        message.append(Component.literal(" " + L.tr("ticksleuth.chat.window_link")).withStyle(s -> s.withColor(ChatFormatting.AQUA)
                                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ticksleuthgui problems"))
                                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(L.tr("ticksleuth.chat.window_link.hover"))))));
                    }
                    player.sendSystemMessage(message);
                }
            }
        }
        TickSleuth.LOGGER.debug("[TickSleuth] Chat message: {}", buildMessage(event).getString());
    }

    /** Zuletzt gemeldete Hauptursache pro Seite ("Server"/"Client"): {Schlüssel, Anteil, Zeit}. */
    private static final java.util.Map<String, Object[]> LAST = new java.util.HashMap<>();

    /**
     * @return true, wenn die Hauptursache dieselbe ist wie bei der letzten Meldung dieser Seite, der
     * Anteil sich um höchstens 30 % (relativ) verändert hat und die Sperrzeit noch läuft
     */
    public static synchronized boolean isRepeat(LagEvent e, long now) {
        int minutes = TickSleuthConfig.get(TickSleuthConfig.REPEAT_SUPPRESS_MINUTES);
        Object[] last = LAST.get(e.side());
        if (minutes <= 0 || e.assessment() == null || e.assessment().topProblem() == null || last == null) {
            return false;
        }
        var top = e.assessment().topProblem();
        double lastShare = (double) last[1];
        boolean sameShare = lastShare <= 0 || Math.abs(top.share() - lastShare) <= lastShare * 0.3;
        return top.key().equals(last[0]) && sameShare && now - (long) last[2] < minutes * 60_000_000_000L;
    }

    /** Merkt sich die gemeldete Hauptursache. */
    public static synchronized void remember(LagEvent e, long now) {
        if (e.assessment() != null && e.assessment().topProblem() != null) {
            LAST.put(e.side(), new Object[]{e.assessment().topProblem().key(), e.assessment().topProblem().share(), now});
        }
    }

    /** Baut die Chat-Meldung, z. B. "[TickSleuth] Lag erkannt: Server-Tick-Last (MSPT 87 ms, normal 12 ms)…". */
    public static MutableComponent buildMessage(LagEvent e) {
        return buildMessage(e, true);
    }

    /**
     * Phase 7: kurze Meldung (1–3 Zeilen) aus der Bewertung:
     * "[TickSleuth] Lag erkannt (MSPT 87 ms): Server-Tick-Last 70 % · Weltgenerierung 20 %"
     * "Hauptursache: Villager-Ansammlung (41 %) bei 648 72 330 – <erste Empfehlung> [Details] [Hinteleportieren]"
     */
    private static MutableComponent buildAssessedMessage(LagEvent e, boolean withCommandLink) {
        var a = e.assessment();
        boolean client = "Client".equals(e.side());
        MutableComponent msg = Component.literal("[TickSleuth] ").withStyle(ChatFormatting.AQUA);
        String head = L.tr(e.loadingPhase() ? "ticksleuth.chat.loading_phase"
                : e.manual() ? "ticksleuth.chat.analysis_done" : "ticksleuth.chat.lag_detected", shortDetails(e));
        msg.append(Component.literal(head).withStyle(e.loadingPhase() ? ChatFormatting.YELLOW : ChatFormatting.RED));
        StringBuilder types = new StringBuilder();
        for (int i = 0; i < Math.min(3, a.lagTypes().size()); i++) {
            var l = a.lagTypes().get(i);
            if (i > 0 && l.share() < 0.1 && !l.type().equals("SPIKE")) {
                continue;
            }
            types.append(types.length() > 0 ? " · " : "").append(l.label());
        }
        String typeHover = String.join("\n", a.lagTypes().stream().map(l -> L.tr("ticksleuth.chat.type_line", l.displayName(), percent(l.share()), l.reason())).toList());
        msg.append(Component.literal(types.toString()).withStyle(s -> s.withColor(ChatFormatting.GOLD)
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(typeHover)))));
        var top = a.topProblem();
        if (top != null) {
            // 8c: Umgebungshinweise (z. B. "RAM des PCs fast voll") haben keinen Zeitanteil – nicht als "Hauptursache (0 %)" melden
            boolean measured = top.share() >= 0.005;
            msg.append(Component.literal("\n" + L.tr(measured ? "ticksleuth.chat.main_cause" : "ticksleuth.chat.main_note")).withStyle(ChatFormatting.GRAY));
            StringBuilder hover = new StringBuilder(top.what());
            if (top.who() != null) {
                hover.append('\n').append(L.tr("ticksleuth.chat.who", top.who()));
            }
            hover.append('\n').append(L.tr("ticksleuth.chat.confidence", top.confidence().displayName(), top.confidence().explanation()));
            for (String act : top.actions()) {
                hover.append("\n➜ ").append(act);
            }
            if (top.removalWarning() != null) {
                hover.append("\n⚠ ").append(top.removalWarning());
            }
            String title = top.title().endsWith(".") ? top.title().substring(0, top.title().length() - 1) : top.title();
            msg.append(Component.literal(title).withStyle(s -> s.withColor(lightColor(top.light()))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover.toString())))));
            msg.append(Component.literal((measured ? " (" + percent(top.share()) + ")" : "")
                    + (top.dimension() != null && (top.x() != 0 || top.z() != 0)
                    ? (top.dimension().equals("minecraft:overworld") ? L.tr("ticksleuth.chat.at", top.x(), top.y(), top.z())
                    : L.tr("ticksleuth.chat.at_dim", top.x(), top.y(), top.z(), top.dimension()))
                    : "") + ".").withStyle(ChatFormatting.GRAY));
            if (!top.actions().isEmpty()) {
                String first = top.actions().get(0);
                msg.append(Component.literal(" " + L.shorten(first, 150)).withStyle(ChatFormatting.YELLOW));
            }
        }
        if (withCommandLink) {
            msg.append(Component.literal(" " + L.tr("ticksleuth.chat.details")).withStyle(s -> s.withColor(ChatFormatting.AQUA)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ticksleuth report"))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(L.tr("ticksleuth.chat.details.hover"))))));
            if (!client && top != null && top.dimension() != null && (top.x() != 0 || top.z() != 0)) {
                String tp = "/execute in " + top.dimension() + " run tp @s " + top.x() + " " + (top.y() + 1) + " " + top.z();
                msg.append(Component.literal(" " + L.tr("ticksleuth.chat.teleport")).withStyle(s -> s.withColor(ChatFormatting.AQUA)
                        .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, tp))
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(L.tr("ticksleuth.chat.teleport.hover", tp))))));
            }
        }
        // Phase 9b: Client-Analyse lief größtenteils mit offenem Menü bzw. im Hintergrund → deutlich sagen
        de.ticksleuth.i18n.Txt trig = e.trigger();
        if (trig != null && "ticksleuth.trigger.partial".equals(trig.key()) && trig.args().size() >= 3) {
            msg.append(Component.literal("\n  " + L.tr("ticksleuth.chat.partial_note", trig.args().get(1), trig.args().get(2)))
                    .withStyle(ChatFormatting.YELLOW));
        }
        return msg;
    }

    private static ChatFormatting lightColor(de.ticksleuth.analysis.Assessment.Light l) {
        return switch (l) {
            case CRITICAL -> ChatFormatting.RED;
            case WARN -> ChatFormatting.GOLD;
            case OK -> ChatFormatting.GREEN;
        };
    }

    private static String shortDetails(LagEvent e) {
        if ("Client".equals(e.side())) {
            return L.tr("ticksleuth.chat.short_fps", e.avgFps()) + (e.baselineFps() > 0 ? L.tr("ticksleuth.chat.short_fps_normal", e.baselineFps()) : "");
        }
        return L.tr("ticksleuth.chat.short_mspt", e.avgMspt()) + (e.minTps() < 19.5 ? L.tr("ticksleuth.chat.short_tps", e.minTps()) : "")
                + (e.maxTickMs() >= 250 ? L.tr("ticksleuth.chat.short_peak", e.maxTickMs()) : "");
    }

    /**
     * @param withCommandLink true = anklickbaren Link auf /ticksleuth spikes anhängen (nur sinnvoll,
     *                        wenn der Empfänger den Befehl auf diesem Server ausführen kann)
     */
    public static MutableComponent buildMessage(LagEvent e, boolean withCommandLink) {
        if (e.assessment() != null && !e.assessment().lagTypes().isEmpty()) {
            return buildAssessedMessage(e, withCommandLink);
        }
        MutableComponent msg = Component.literal("[TickSleuth] ").withStyle(ChatFormatting.AQUA);
        String head = L.tr(e.manual() ? "ticksleuth.chat.analysis_done_plain" : "ticksleuth.chat.lag_detected_plain", e.type().displayName());
        Component hover = Component.literal(e.type().description() + "\n" + L.tr("ticksleuth.chat.trigger", e.trigger())
                + "\n" + L.tr("ticksleuth.chat.report_file", "config/ticksleuth/reports/" + e.reportFile()));
        msg.append(Component.literal(head).withStyle(s -> s.withColor(ChatFormatting.RED)
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, hover))));
        msg.append(Component.literal(" (" + details(e) + ").").withStyle(ChatFormatting.GRAY));
        ProfileResult p = e.profile();
        if (p != null && p.mainCause() != null) {
            ModCost cause = p.mainCause();
            String unit = L.tr(p.perFrame() ? "ticksleuth.chat.of_frame_time"
                    : p.betweenTicksMsPerTick() >= 0.1 * p.avgTickMs() ? "ticksleuth.chat.of_thread_time" : "ticksleuth.chat.of_tick_time");
            String what = p.mainCauseDetail() != null ? L.tr("ticksleuth.chat.mainly", p.mainCauseDetail()) : "";
            msg.append(Component.literal(" " + L.tr("ticksleuth.chat.main_cause")).withStyle(ChatFormatting.GRAY))
                    .append(Component.literal(L.tr("ticksleuth.chat.mod_quoted", cause.mod().displayName())).withStyle(s -> s.withColor(ChatFormatting.GOLD)
                            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(p.mainCauseReason().get())))))
                    .append(Component.literal(" (" + percent(cause.bestShare()) + " " + unit + what + ").")
                            .withStyle(ChatFormatting.GRAY));
            SamplerResult.WaitCost w = p.topWait();
            if (w != null && p.avgTickMs() > 0 && p.serverWaitMsPerTick() / p.avgTickMs() >= 0.15) {
                msg.append(Component.literal(" " + L.tr("ticksleuth.chat.waits_for", de.ticksleuth.i18n.Labels.waitReason(w.label()),
                        w.initiator().displayName())).withStyle(ChatFormatting.YELLOW));
            }
            if (p.unattributedShare() > 0.5) {
                msg.append(Component.literal(" " + L.tr("ticksleuth.chat.unattributed", percent(p.unattributedShare())))
                        .withStyle(ChatFormatting.DARK_GRAY));
            }
            // Phase 6: Ort nennen, wenn ein Hotspot einen großen Teil der Last ausmacht
            if (p.world() != null && !p.world().hotspots().isEmpty() && p.world().hotspots().get(0).share() >= 0.15) {
                var h = p.world().hotspots().get(0);
                msg.append(Component.literal(" " + L.tr("ticksleuth.chat.place", h.x(), h.y(), h.z(), h.dimension(), percent(h.share()),
                        h.mainType() + (h.firstPattern() != null ? " – " + h.firstPattern() : ""))).withStyle(ChatFormatting.YELLOW));
            }
        } else if ("Server".equals(e.side())) {
            msg.append(Component.literal(" " + L.tr("ticksleuth.chat.no_attribution")).withStyle(ChatFormatting.DARK_GRAY));
        }
        if (withCommandLink) {
            String cmd = p != null ? "/ticksleuth mods" : "/ticksleuth spikes";
            msg.append(Component.literal(" [" + cmd + "]").withStyle(s -> s.withColor(ChatFormatting.AQUA)
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, cmd))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(
                            L.tr(p != null ? "ticksleuth.chat.show_mods" : "ticksleuth.chat.show_spikes"))))));
        }
        return msg;
    }

    /** Formatiert einen Anteil 0..1 als Prozent ("61 %" bzw. "61%"). */
    public static String percent(double share) {
        return L.pct(share);
    }

    /** Kurzbeschreibung der Messwerte eines Ereignisses. */
    public static String details(LagEvent e) {
        if (e.type() == LagType.CLIENT_RENDER || "Client".equals(e.side())) {
            return L.tr("ticksleuth.details.fps", e.avgFps(), e.minFps())
                    + (e.baselineFps() > 0 ? L.tr("ticksleuth.details.fps_normal", e.baselineFps()) : "")
                    + L.tr("ticksleuth.details.longest_frame", e.maxFrameMs());
        }
        return L.tr("ticksleuth.details.mspt", e.avgMspt())
                + (e.baselineMspt() > 0 ? L.tr("ticksleuth.details.mspt_normal", e.baselineMspt()) : "")
                + L.tr("ticksleuth.details.tick_tps", e.maxTickMs(), e.minTps())
                + (e.gcCount() > 0 ? L.tr("ticksleuth.details.gc", e.gcPauseMs()) : "");
    }
}
