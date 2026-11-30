package de.ticksleuth.command;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.i18n.L;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/**
 * Registriert den Befehl /ticksleuth.
 * <p>
 * Alle Texte übersetzt der Server selbst in die Sprache des Absenders (Phase 10, Teil B): Jeder Befehl dieses Baums läuft
 * unter {@link L#use(CommandSourceStack)} ({@link #localize}). So lesen auch Spieler ohne TickSleuth auf dem Client die
 * Antworten in ihrer Spielsprache (Englisch als Rückfall).
 */
public final class TickSleuthCommand {

    private TickSleuthCommand() {
    }

    /** Listener für {@link RegisterCommandsEvent} (NeoForge-Spiel-Bus). */
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        register(event.getDispatcher());
    }

    private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        // Teil B: /ticksleuth selbst darf jeder (wegen "language" – betrifft nur die eigene Anzeige); alle anderen Unterbefehle
        // nur Admins (Berechtigungsstufe commands.permissionLevel bzw. Einzelspieler-Besitzer). Nicht-Admins sehen im Befehlsbaum
        // nur "language".
        var node = dispatcher.register(Commands.literal("ticksleuth")
                .executes(ctx -> about(ctx.getSource()))
                .then(LanguageCommand.language())
                .then(admin(SystemCommand.build()))
                .then(admin(MonitorCommands.status()))
                .then(admin(MonitorCommands.spikes()))
                .then(admin(MonitorCommands.start()))
                .then(admin(MonitorCommands.stop()))
                .then(admin(MonitorModeCommand.monitor()))
                .then(admin(ModsCommands.mods()))
                .then(admin(ModsCommands.mod()))
                .then(admin(WorldCommands.dimensions()))
                .then(admin(WorldCommands.hotspots()))
                .then(admin(WorldCommands.worldgen()))
                .then(admin(WorldCommands.chunks()))
                .then(admin(ReportCommand.report()))
                .then(admin(SelfTestCommand.selftest()))
                .then(admin(de.ticksleuth.mob.MobCommand.mob()))
                .then(admin(ExportCommands.export()))
                .then(admin(ExportCommands.compare()))
                .then(admin(ShareCommand.share())));
        localize(node, new java.util.HashSet<>());
    }

    /** Zugriff auf das (nicht finale) Feld CommandNode.command – Brigadier hat keine öffentliche Möglichkeit zum Umhüllen. */
    private static final java.lang.reflect.Field COMMAND_FIELD = commandField();

    private static java.lang.reflect.Field commandField() {
        try {
            java.lang.reflect.Field f = CommandNode.class.getDeclaredField("command");
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException | RuntimeException e) {
            TickSleuth.LOGGER.warn("[TickSleuth] Cannot localize commands (answers will be English): {}", e.toString());
            return null;
        }
    }

    /** Befehl, der in der Sprache seines Absenders läuft. */
    private record Localized(Command<CommandSourceStack> inner) implements Command<CommandSourceStack> {
        @Override
        public int run(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
            try (L.Scope ignored = L.use(ctx.getSource())) {
                return inner.run(ctx);
            }
        }
    }

    /** Umhüllt alle Befehle des Baums, damit Antworten in der Sprache des Absenders entstehen. */
    private static void localize(CommandNode<CommandSourceStack> node, java.util.Set<CommandNode<CommandSourceStack>> seen) {
        if (COMMAND_FIELD == null || !seen.add(node)) {
            return;
        }
        Command<CommandSourceStack> c = node.getCommand();
        if (c != null && !(c instanceof Localized)) {
            try {
                COMMAND_FIELD.set(node, new Localized(c));
            } catch (IllegalAccessException e) {
                return;
            }
        }
        for (CommandNode<CommandSourceStack> child : node.getChildren()) {
            localize(child, seen);
        }
    }

    /** true, wenn die Kurzform /ts angemeldet werden konnte (sie war noch frei). */
    private static volatile boolean aliasActive;

    /**
     * Kurzform /ts – als letzter Listener (EventPriority.LOWEST) und nur, wenn noch keine andere Mod einen Befehl "ts"
     * angemeldet hat. Leitet auf /ticksleuth um (gleiche Berechtigung, gleiche Unterbefehle).
     */
    public static void registerAlias(RegisterCommandsEvent event) {
        CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
        var main = dispatcher.getRoot().getChild("ticksleuth");
        if (main == null) {
            aliasActive = false;
            return;
        }
        if (dispatcher.getRoot().getChild("ts") != null) {
            aliasActive = false;
            TickSleuth.LOGGER.info("[TickSleuth] The command /ts is already used by another mod – TickSleuth is only available as /ticksleuth.");
            return;
        }
        dispatcher.register(Commands.literal("ts")
                .requires(main.getRequirement())
                .executes(main.getCommand())
                .redirect(main));
        aliasActive = true;
    }

    /** @return true, wenn der Absender TickSleuth bedienen darf (alles außer /ticksleuth language) */
    public static boolean isAdmin(CommandSourceStack src) {
        return src.hasPermission(TickSleuthConfig.commandPermissionLevel()) || singleplayerOwner(src);
    }

    /** Unterbefehl nur für Admins; eine eigene Bedingung des Unterbefehls (z. B. Discord-Berechtigung) gilt zusätzlich. */
    private static <T extends com.mojang.brigadier.builder.ArgumentBuilder<CommandSourceStack, T>> T admin(T builder) {
        java.util.function.Predicate<CommandSourceStack> own = builder.getRequirement();
        return builder.requires(src -> isAdmin(src) && own.test(src));
    }

    /** Im Einzelspieler darf der Spieler selbst TickSleuth immer bedienen (auch ohne Cheats). */
    private static boolean singleplayerOwner(CommandSourceStack src) {
        var p = src.getPlayer();
        return p != null && src.getServer().isSingleplayerOwner(p.getGameProfile());
    }

    /** /ticksleuth ohne Argumente: kurze Info über die Mod. */
    private static int about(CommandSourceStack source) {
        if (!isAdmin(source)) {
            // Nicht-Admins: nur die Sprachwahl (die übrigen Befehle sehen und dürfen sie nicht)
            source.sendSuccess(() -> Component.literal("[TickSleuth] ").withStyle(ChatFormatting.AQUA)
                    .append(Component.literal(L.tr("ticksleuth.cmd.about.player", TickSleuth.version(), String.join("|", LanguageCommand.values()))).withStyle(ChatFormatting.GRAY)), false);
            return 1;
        }
        String version = L.tr("ticksleuth.cmd.about.version", TickSleuth.version()) + (aliasActive ? L.tr("ticksleuth.cmd.about.alias") : "");
        String commands = L.tr("ticksleuth.cmd.about.commands");
        source.sendSuccess(() -> Component.literal("[TickSleuth] ").withStyle(ChatFormatting.AQUA)
                .append(Component.literal(version).withStyle(ChatFormatting.GRAY)), false);
        source.sendSuccess(() -> Component.literal(commands).withStyle(ChatFormatting.DARK_GRAY), false);
        return 1;
    }
}
