package de.ticksleuth.command;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.gui.GuiNetwork;
import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Lang;
import de.ticksleuth.i18n.PlayerLanguages;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;

/**
 * Phase 10, Teil B: /ticksleuth language [auto|en|de|…] – eigene TickSleuth-Sprache je Spieler, unabhängig von der Spielsprache.
 * Darf jeder Spieler (betrifft nur seine eigene Anzeige). Angeboten werden "auto" und alle Sprachen mit Sprachdatei
 * ({@link Lang#available()}). Gespeichert auf dem Server ({@link PlayerLanguages}); hat der Client TickSleuth, bekommt er die Wahl
 * zusätzlich per Paket und speichert sie lokal (Fenster und Config-Bildschirm, auch im Hauptmenü).
 */
public final class LanguageCommand {

    public static final String AUTO = "auto";

    private static final SuggestionProvider<CommandSourceStack> VALUES = (ctx, b) -> SharedSuggestionProvider.suggest(values(), b);

    private LanguageCommand() {
    }

    /** "auto" und die Kurzformen aller verfügbaren Sprachen ("en", "de", …). */
    public static List<String> values() {
        List<String> v = new ArrayList<>();
        v.add(AUTO);
        for (Lang l : Lang.available()) {
            v.add(l.shortCode());
        }
        return v;
    }

    public static LiteralArgumentBuilder<CommandSourceStack> language() {
        return Commands.literal("language")
                .executes(ctx -> show(ctx.getSource()))
                .then(Commands.argument("language", StringArgumentType.word()).suggests(VALUES)
                        .executes(ctx -> set(ctx.getSource(), StringArgumentType.getString(ctx, "language"))));
    }

    private static int show(CommandSourceStack src) {
        ServerPlayer p = src.getPlayer();
        if (p == null) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.lang.players_only")));
            return 0;
        }
        Lang chosen = PlayerLanguages.get(p.getUUID());
        String current = chosen != null ? L.tr("ticksleuth.lang.current_fixed", chosen.nativeName())
                : L.tr("ticksleuth.lang.current_auto", Lang.fromCode(p.getLanguage()).nativeName());
        src.sendSuccess(() -> Component.literal("[TickSleuth] ").withStyle(ChatFormatting.AQUA)
                .append(Component.literal(current).withStyle(ChatFormatting.WHITE)), false);
        src.sendSuccess(() -> choices(), false);
        return 1;
    }

    /** "Ändern: [auto] [en – English] [de – Deutsch]" mit anklickbaren Werten. */
    private static MutableComponent choices() {
        MutableComponent c = Component.literal(L.tr("ticksleuth.lang.change")).withStyle(ChatFormatting.GRAY);
        for (String v : values()) {
            Lang l = Lang.byCode(v);
            String label = l == null ? L.tr("ticksleuth.lang.auto_label") : l.nativeName();
            c.append(Component.literal(" [" + v + "]").withStyle(ChatFormatting.AQUA).withStyle(s -> s
                    .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ticksleuth language " + v))
                    .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(label)))));
        }
        return c;
    }

    private static int set(CommandSourceStack src, String value) {
        ServerPlayer p = src.getPlayer();
        if (p == null) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.lang.players_only")));
            return 0;
        }
        boolean auto = AUTO.equalsIgnoreCase(value.trim());
        Lang lang = auto ? null : Lang.byCode(value);
        if (!auto && lang == null) {
            src.sendFailure(Component.literal(L.tr("ticksleuth.lang.unknown", value, String.join(", ", values()))));
            return 0;
        }
        PlayerLanguages.set(p.getUUID(), lang);
        // Client mit TickSleuth: Wahl auch dort speichern (Fenster, HUD, Config-Bildschirm sofort in dieser Sprache)
        if (GuiNetwork.hasLanguageChannel(p)) {
            PacketDistributor.sendToPlayer(p, new GuiNetwork.LanguageToClient(auto ? AUTO : lang.code()));
        }
        // Bestätigung schon in der neuen Sprache
        try (L.Scope ignored = L.use(p)) {
            String msg = auto ? L.tr("ticksleuth.lang.set_auto", Lang.fromCode(p.getLanguage()).nativeName())
                    : L.tr("ticksleuth.lang.set_fixed", lang.nativeName());
            src.sendSuccess(() -> Component.literal("[TickSleuth] ").withStyle(ChatFormatting.AQUA)
                    .append(Component.literal(msg).withStyle(ChatFormatting.GREEN)), false);
        }
        TickSleuth.LOGGER.debug("[TickSleuth] TickSleuth language of {}: {}", p.getGameProfile().getName(), auto ? AUTO : lang.code());
        return 1;
    }

    /** Server-Thread: Wahl aus dem Fenster bzw. beim Beitritt vom Client (TickSleuth auf dem Client ist dann maßgeblich). */
    public static void fromClient(ServerPlayer p, String code) {
        if (code == null) {
            return;
        }
        if (AUTO.equalsIgnoreCase(code)) {
            PlayerLanguages.set(p.getUUID(), null);
            return;
        }
        Lang l = Lang.byCode(code);
        if (l != null) {
            PlayerLanguages.set(p.getUUID(), l);
        }
    }
}
