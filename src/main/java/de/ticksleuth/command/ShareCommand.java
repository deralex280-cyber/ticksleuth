package de.ticksleuth.command;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.core.TickSleuthWorker;
import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Lang;
import de.ticksleuth.share.DiscordClient;
import de.ticksleuth.share.DiscordSecrets;
import de.ticksleuth.share.DiscordShare;
import de.ticksleuth.share.ShareSetup;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.function.Consumer;

/**
 * /ticksleuth share – Berichte über einen Discord-Webhook teilen (Phase 8b). Standardmäßig aus.
 * help · setup · test · off · status · copy · compare · (ohne Zusatz: letzte Analyse senden, beim ersten Mal mit Bestätigung).
 */
public final class ShareCommand {

    /** Offizielle Discord-Hilfeseite "Intro to Webhooks" (geprüft am 26.11.2026). */
    private static final String HELP_URL = "https://support.discord.com/hc/en-us/articles/228383668-Intro-to-Webhooks";

    private ShareCommand() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> share() {
        return Commands.literal("share")
                .requires(ShareSetup::allowed)
                .executes(ctx -> send(ctx.getSource(), false))
                .then(Commands.literal("send").executes(ctx -> send(ctx.getSource(), true)))
                .then(Commands.literal("help").executes(ctx -> help(ctx.getSource())))
                .then(Commands.literal("setup").executes(ctx -> setup(ctx.getSource())))
                .then(Commands.literal("test").executes(ctx -> test(ctx.getSource())))
                .then(Commands.literal("off").executes(ctx -> off(ctx.getSource())))
                .then(Commands.literal("status").executes(ctx -> status(ctx.getSource())))
                .then(Commands.literal("copy").executes(ctx -> copy(ctx.getSource())))
                .then(Commands.literal("compare").executes(ctx -> compare(ctx.getSource())));
    }

    // ------------------------------------------------------------------ help

    private static int help(CommandSourceStack src) {
        DiscordSecrets.ensureFile();
        line(src, Component.literal(L.tr("ticksleuth.share.help.title")).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        line(src, Component.literal(L.tr("ticksleuth.share.help.1")).withStyle(ChatFormatting.WHITE));
        line(src, Component.literal(L.tr("ticksleuth.share.help.2")).withStyle(ChatFormatting.WHITE));
        line(src, Component.literal(L.tr("ticksleuth.share.help.3")).withStyle(ChatFormatting.WHITE));
        line(src, Component.literal(L.tr("ticksleuth.share.help.4")).withStyle(ChatFormatting.WHITE));
        line(src, Component.literal(L.tr("ticksleuth.share.help.5a")).withStyle(ChatFormatting.WHITE)
                .append(Component.literal("/ticksleuth share setup").withStyle(ChatFormatting.AQUA).withStyle(s -> s
                        .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/ticksleuth share setup"))))
                .append(Component.literal(L.tr("ticksleuth.share.help.5b")).withStyle(ChatFormatting.WHITE)));
        line(src, Component.literal(L.tr("ticksleuth.share.help.discord")).withStyle(ChatFormatting.GRAY)
                .append(Component.literal("[Intro to Webhooks]").withStyle(ChatFormatting.AQUA, ChatFormatting.UNDERLINE).withStyle(s -> s
                        .withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, HELP_URL))
                        .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(HELP_URL))))));
        line(src, Component.literal(L.tr("ticksleuth.share.help.manual", DiscordSecrets.urlLine())).withStyle(ChatFormatting.GRAY));
        line(src, Component.literal(L.tr("ticksleuth.share.help.secret")).withStyle(ChatFormatting.GOLD));
        line(src, Component.literal(L.tr("ticksleuth.share.help.send")).withStyle(ChatFormatting.GRAY));
        return 1;
    }

    // ------------------------------------------------------------------ setup

    private static int setup(CommandSourceStack src) {
        ServerPlayer player = src.getPlayer();
        if (player == null) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.share.setup.console")));
            return 0;
        }
        if (!ShareSetup.clientCanAnswer(player)) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.share.setup.no_client")));
            return 0;
        }
        // 8c: erst die Zeile, dann die Anfrage – sonst kam die Antwort des Clients im Chat vor "Lese …"
        line(src, Component.literal(L.tr("ticksleuth.share.setup.reading")).withStyle(ChatFormatting.GRAY));
        ShareSetup.request(player);
        return 1;
    }

    // ------------------------------------------------------------------ test / off / status

    private static int test(CommandSourceStack src) {
        String url = DiscordSecrets.url();
        if (url == null) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.share.not_set_up")));
            return 0;
        }
        line(src, Component.literal(L.tr("ticksleuth.share.test.sending", DiscordSecrets.mask(url))).withStyle(ChatFormatting.GRAY));
        DiscordShare.sendTest(url).thenAccept(reply(src, "ticksleuth.share.test.ok"));
        return 1;
    }

    private static int off(CommandSourceStack src) {
        Lang lang = L.lang();
        TickSleuthWorker.submit("Discord remove", () -> {
            try {
                DiscordSecrets.setUrl(null);
                src.getServer().execute(() -> line(src, Component.literal(L.tr(lang, "ticksleuth.share.off.done")).withStyle(ChatFormatting.GREEN)));
            } catch (Exception e) {
                src.getServer().execute(() -> src.sendFailure(Component.literal(L.tr(lang, "ticksleuth.share.off.failed",
                        e.getClass().getSimpleName()))));
            }
        });
        return 1;
    }

    private static int status(CommandSourceStack src) {
        String url = DiscordSecrets.url();
        var msg = Component.literal(L.tr("ticksleuth.share.status.line",
                url == null ? L.tr("ticksleuth.share.status.not_set_up") : L.tr("ticksleuth.share.status.set_up", DiscordSecrets.mask(url)),
                onOff(TickSleuthConfig.get(TickSleuthConfig.DISCORD_ANONYMIZE)),
                onOff(TickSleuthConfig.get(TickSleuthConfig.DISCORD_REMOVE_COORDINATES)),
                onOff(TickSleuthConfig.get(TickSleuthConfig.DISCORD_AUTO_SEND)),
                L.tr(DiscordSecrets.consentGiven() ? "ticksleuth.share.status.consent_yes" : "ticksleuth.share.status.consent_no")))
                .withStyle(ChatFormatting.GRAY);
        if (url != null && src.getPlayer() != null) {
            // Der Knopf enthält NICHT die Adresse – er führt /ticksleuth share copy aus (nur Admins), der Server schickt sie dann
            // per eigenem Paket direkt in die Zwischenablage dieses Admins.
            msg.append(Component.literal(" " + L.tr("ticksleuth.share.status.copy")).withStyle(ChatFormatting.AQUA).withStyle(s -> s
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ticksleuth share copy"))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                            Component.literal(L.tr("ticksleuth.share.status.copy_hover"))))));
        }
        line(src, msg);
        return 1;
    }

    /** Nur Admins (siehe {@link ShareSetup#allowed}), nur Spieler: vollständige Adresse in die eigene Zwischenablage. */
    private static int copy(CommandSourceStack src) {
        ServerPlayer player = src.getPlayer();
        String url = DiscordSecrets.url();
        if (player == null) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.share.copy.console")));
            return 0;
        }
        if (url == null) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.share.not_set_up")));
            return 0;
        }
        if (ShareSetup.clientCanAnswer(player)) {
            net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player, new de.ticksleuth.share.ShareNetwork.CopyWebhook(url));
        } else {
            // Client ohne TickSleuth: Vanilla-Kopierfunktion. Die Adresse steckt nur im Klick-Ereignis, wird nicht angezeigt und
            // nicht geloggt (die Nachricht geht nur an diesen Spieler, nicht an die Konsole).
            player.sendSystemMessage(Component.literal("[TickSleuth] ").withStyle(ChatFormatting.GRAY)
                    .append(Component.literal(L.tr("ticksleuth.share.copy.click", DiscordSecrets.mask(url)))
                            .withStyle(ChatFormatting.AQUA).withStyle(s -> s
                                    .withClickEvent(new ClickEvent(ClickEvent.Action.COPY_TO_CLIPBOARD, url)))));
        }
        return 1;
    }

    // ------------------------------------------------------------------ senden

    private static int send(CommandSourceStack src, boolean confirm) {
        if (DiscordSecrets.url() == null) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.share.not_set_up")));
            return 0;
        }
        if (!DiscordSecrets.consentGiven() && !confirm) {
            line(src, Component.literal(L.tr("ticksleuth.share.consent.title")).withStyle(ChatFormatting.AQUA));
            for (String s : DiscordShare.dataDescription()) {
                line(src, Component.literal(" • " + s).withStyle(ChatFormatting.GRAY));
            }
            line(src, Component.literal(L.tr("ticksleuth.share.consent.ask")).withStyle(ChatFormatting.WHITE)
                    .append(Component.literal(L.tr("ticksleuth.share.consent.send")).withStyle(ChatFormatting.GREEN, ChatFormatting.BOLD).withStyle(s -> s
                            .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ticksleuth share send"))
                            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT,
                                    Component.literal(L.tr("ticksleuth.share.consent.hover")))))));
            return 1;
        }
        if (!DiscordSecrets.consentGiven()) {
            TickSleuthWorker.submit("Discord: consent", () -> {
                try {
                    DiscordSecrets.setConsent(true);
                } catch (Exception e) {
                    TickSleuth.LOGGER.warn("[TickSleuth] Consent not saved: {}", e.toString());
                }
            });
        }
        line(src, Component.literal(L.tr("ticksleuth.share.sending_report")).withStyle(ChatFormatting.GRAY));
        DiscordShare.sendLatest(reply(src, "ticksleuth.share.report_ok"));
        return 1;
    }

    private static int compare(CommandSourceStack src) {
        var last = ExportCommands.lastCompare();
        if (last == null) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.share.compare.none")));
            return 0;
        }
        if (DiscordSecrets.url() == null) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.share.not_set_up")));
            return 0;
        }
        if (!DiscordSecrets.consentGiven()) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.share.compare.consent")));
            return 0;
        }
        line(src, Component.literal(L.tr("ticksleuth.share.compare.sending")).withStyle(ChatFormatting.GRAY));
        DiscordShare.sendCompare(last.json(), last.label(), reply(src, "ticksleuth.share.compare.ok"));
        return 1;
    }

    /** @param okKey Schlüssel der Erfolgsmeldung; die Antwort kommt später (anderer Thread) in der Sprache des Befehlsgebers */
    private static Consumer<DiscordClient.Result> reply(CommandSourceStack src, String okKey) {
        MinecraftServer server = src.getServer();
        Lang lang = L.lang();
        return r -> server.execute(() -> {
            // auch ins Log (Konsole/RCON sehen die späte Antwort sonst nicht); enthält nie die Adresse
            TickSleuth.LOGGER.info("[TickSleuth] Discord: {}", r.ok() ? L.tr(Lang.EN, okKey) : r.logText());
            try (L.Scope ignored = L.use(lang)) {
                if (r.ok()) {
                    line(src, Component.literal("[TickSleuth] " + L.tr(okKey)).withStyle(ChatFormatting.GREEN));
                } else {
                    src.sendFailure(Component.literal("[TickSleuth] " + r.message().get()));
                }
            }
        });
    }

    private static String onOff(boolean b) {
        return L.tr(b ? "ticksleuth.on" : "ticksleuth.off");
    }

    private static void line(CommandSourceStack src, Component c) {
        src.sendSuccess(() -> c, false);
    }
}
