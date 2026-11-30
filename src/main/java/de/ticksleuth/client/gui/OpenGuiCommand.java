package de.ticksleuth.client.gui;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

/**
 * Phase 9: Client-Befehl /ticksleuthgui [tab] – öffnet das TickSleuth-Fenster (benutzt von den Links "[Fenster]" in
 * Chat-Meldungen). Läuft nur im eigenen Client; Rechte prüft der Server bei jeder Datenanfrage.
 */
public final class OpenGuiCommand {

    private OpenGuiCommand() {
    }

    public static void register(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("ticksleuthgui")
                .executes(ctx -> open(null))
                .then(Commands.argument("tab", StringArgumentType.word())
                        .suggests((ctx, b) -> {
                            for (String t : TickSleuthScreen.TABS) {
                                b.suggest(t);
                            }
                            return b.buildFuture();
                        })
                        .executes(ctx -> open(StringArgumentType.getString(ctx, "tab")))));
    }

    private static int open(String tab) {
        Minecraft mc = Minecraft.getInstance();
        // erst im nächsten Durchlauf öffnen – der Chat schließt sich nach dem Befehl selbst
        mc.tell(() -> mc.setScreen(new TickSleuthScreen(tab, null)));
        return 1;
    }
}
