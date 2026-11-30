package de.ticksleuth.command;

import de.ticksleuth.i18n.L;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import de.ticksleuth.monitor.SelfTest;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.network.chat.Component;

import java.util.Arrays;

/**
 * /ticksleuth selftest [sekunden] [voll|instrumentierung|sampler]: misst den Messaufwand von TickSleuth im
 * laufenden Spiel (abwechselnde Runden mit und ohne Analyse, siehe {@link SelfTest}).
 */
public final class SelfTestCommand {

    private SelfTestCommand() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> selftest() {
        return Commands.literal("selftest")
                .executes(ctx -> run(ctx.getSource(), 120, SelfTest.Mode.FULL))
                .then(Commands.argument("seconds", IntegerArgumentType.integer(30, 900))
                        .executes(ctx -> run(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "seconds"), SelfTest.Mode.FULL))
                        .then(Commands.argument("part", StringArgumentType.word())
                                .suggests((ctx, b) -> SharedSuggestionProvider.suggest(
                                        Arrays.stream(SelfTest.Mode.values()).map(m -> m.id), b))
                                .executes(ctx -> {
                                    SelfTest.Mode m = SelfTest.Mode.byId(StringArgumentType.getString(ctx, "part"));
                                    if (m == null) {
                                        ctx.getSource().sendFailure(Component.literal(L.tr("ticksleuth.cmd.selftest.unknown_part")));
                                        return 0;
                                    }
                                    return run(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "seconds"), m);
                                })));
    }

    private static int run(CommandSourceStack src, int seconds, SelfTest.Mode mode) {
        if (MonitorModeCommand.refuseWhenOff(src)) {
            return 0;
        }
        String progress = SelfTest.progress();
        if (progress != null) {
            src.sendFailure(Component.literal("[TickSleuth] " + L.tr("ticksleuth.cmd.selftest.running", progress)));
            return 0;
        }
        String error = SelfTest.start(src, seconds, mode);
        if (error != null) {
            src.sendFailure(Component.literal("[TickSleuth] " + error));
            return 0;
        }
        String started = L.tr("ticksleuth.cmd.selftest.started", mode.description(), seconds + 8);
        src.sendSuccess(() -> Component.literal("[TickSleuth] " + started).withStyle(ChatFormatting.AQUA), false);
        return 1;
    }
}
