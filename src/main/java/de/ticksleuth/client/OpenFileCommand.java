package de.ticksleuth.client;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Client-Befehl /ticksleuthopen &lt;datei&gt;: öffnet einen TickSleuth-Bericht im Browser. Wird von den Links im Chat
 * benutzt (Server dürfen kein OPEN_FILE senden). Öffnet ausschließlich .html/.json-Dateien innerhalb von
 * config/ticksleuth/ – nichts anderes.
 */
public final class OpenFileCommand {

    private OpenFileCommand() {
    }

    public static void register(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("ticksleuthopen")
                .then(Commands.argument("file", StringArgumentType.greedyString()).executes(ctx -> {
                    String arg = StringArgumentType.getString(ctx, "file");
                    Path base = FMLPaths.CONFIGDIR.get().resolve("ticksleuth").toAbsolutePath().normalize();
                    Path file = base.resolve(arg).toAbsolutePath().normalize();
                    String n = file.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                    if (!file.startsWith(base) || !(n.endsWith(".html") || n.endsWith(".json")) || !Files.isRegularFile(file)) {
                        ctx.getSource().sendFailure(Component.literal(de.ticksleuth.i18n.L.tr("ticksleuth.open.not_found", arg)));
                        return 0;
                    }
                    Util.getPlatform().openFile(file.toFile());
                    ctx.getSource().sendSuccess(() -> Component.literal(de.ticksleuth.i18n.L.tr("ticksleuth.open.opening", arg))
                            .withStyle(ChatFormatting.GRAY), false);
                    return 1;
                })));
    }
}
