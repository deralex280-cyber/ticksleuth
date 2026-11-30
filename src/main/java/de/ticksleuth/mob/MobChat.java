package de.ticksleuth.mob;

import de.ticksleuth.i18n.L;
import de.ticksleuth.command.WorldCommands;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;

import java.util.Locale;
import java.util.Map;

/** Chat-Ausgabe einer Mob-Diagnose: kurz, Details im Hover, Klick zum Hervorheben bzw. Teleportieren. */
final class MobChat {

    private MobChat() {
    }

    static void send(CommandSourceStack src, MobReport r) {
        if (r.mobCount() == 0) {
            line(src, Component.literal("[TickSleuth] " + L.tr("ticksleuth.mob.chat.no_ticks")).withStyle(ChatFormatting.YELLOW));
            return;
        }
        line(src, Component.literal(L.tr("ticksleuth.mob.chat.title", r.seconds(), MobAnalyzer.describeTypes(r.types())))
                .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        line(src, Component.literal(L.tr("ticksleuth.mob.chat.mobs_at", r.mobCount()) + " ").withStyle(ChatFormatting.GRAY)
                .append(WorldCommands.coords(src, r.dimension(), r.x(), r.y(), r.z()))
                .append(Component.literal(L.tr("ticksleuth.mob.chat.cost", r.msPerTick(), r.avgMicrosPerMob())).withStyle(ChatFormatting.WHITE)));

        // KI-Teile
        StringBuilder parts = new StringBuilder();
        StringBuilder hover = new StringBuilder(L.tr("ticksleuth.mob.chat.parts_hover"));
        int n = 0;
        for (MobReport.Part p : r.parts()) {
            if (n < 4 && p.share() >= 0.03) {
                parts.append(parts.length() > 0 ? " · " : "").append(p.label()).append(' ').append(L.pct(p.share()));
            }
            if (n < 15) {
                hover.append('\n').append(L.tr("ticksleuth.mob.chat.part_line", p.label(), L.pct(p.share()),
                        p.name().equals(p.label()) ? "" : p.name() + ", ", p.mod()));
            }
            n++;
        }
        line(src, Component.literal(L.tr("ticksleuth.mob.chat.parts")).withStyle(ChatFormatting.GOLD)
                .append(Component.literal(parts.toString()).withStyle(ChatFormatting.WHITE))
                .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover.toString())))));

        // Mods
        if (!Double.isNaN(r.vanillaShare())) {
            StringBuilder mods = new StringBuilder();
            StringBuilder mh = new StringBuilder(r.samplerNote() + "\n" + L.tr("ticksleuth.mob.chat.mods_legend"));
            for (MobReport.ModShare m : r.mods()) {
                if (m.causedShare() >= 0.03 && mods.length() < 120) {
                    mods.append(mods.length() > 0 ? " · " : "").append(m.mod()).append(' ').append(L.pct(m.causedShare()));
                }
                mh.append('\n').append(L.tr("ticksleuth.mob.chat.mod_line", m.mod(), L.pct(m.causedShare()), L.pct(m.involvedShare()),
                        m.topMethods().isEmpty() ? "" : " – " + m.topMethods()));
            }
            line(src, Component.literal("Mods: ").withStyle(ChatFormatting.GOLD)
                    .append(Component.literal((mods.length() > 0 ? mods + " · " : L.tr("ticksleuth.mob.chat.no_mods") + " · ")
                            + "Vanilla " + L.pct(r.vanillaShare())).withStyle(ChatFormatting.WHITE))
                    .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(mh.toString())))));
        } else {
            line(src, Component.literal("Mods: " + r.samplerNote()).withStyle(ChatFormatting.DARK_GRAY));
        }
        if (r.poi() != null) {
            MobReport.Poi p = r.poi();
            line(src, Component.literal(L.tr("ticksleuth.gui.mob.poi", p.beds(), p.freeBeds(), p.jobSites(), p.freeJobSites(), p.bells()) + ".")
                    .withStyle(ChatFormatting.GRAY));
        }

        // Befunde
        line(src, Component.literal(L.tr("ticksleuth.mob.chat.findings")).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD));
        n = 0;
        for (MobReport.Finding f : r.findings()) {
            if (++n > 6) {
                line(src, Component.literal(" " + L.tr("ticksleuth.mob.chat.more")).withStyle(ChatFormatting.DARK_GRAY));
                break;
            }
            ChatFormatting c = f.severity().equals(MobAnalyzer.HIGH) ? ChatFormatting.RED : f.severity().equals(MobAnalyzer.MEDIUM) ? ChatFormatting.GOLD
                    : ChatFormatting.GREEN;
            StringBuilder fh = new StringBuilder(f.text());
            for (String a : f.actions()) {
                fh.append("\n ➜ ").append(a);
            }
            MutableComponent l = Component.literal(" • ").withStyle(c)
                    .append(Component.literal(f.title()).withStyle(ChatFormatting.WHITE)
                            .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(fh.toString())))));
            if (f.entityId() >= 0) {
                l.append(Component.literal(" ")).append(highlight(f.entityId()));
            }
            l.append(Component.literal(" ")).append(WorldCommands.coords(src, r.dimension(), f.x(), f.y(), f.z()));
            line(src, l);
            if (!f.actions().isEmpty()) {
                line(src, Component.literal("    ➜ " + f.actions().get(0)).withStyle(ChatFormatting.YELLOW));
            }
        }

        // Teuerste Mobs
        line(src, Component.literal(L.tr("ticksleuth.mob.chat.top_mobs")).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD));
        n = 0;
        for (MobReport.MobEntry m : r.mobs()) {
            if (++n > 5) {
                break;
            }
            StringBuilder mh = new StringBuilder(m.name() + " (" + m.type() + ")");
            for (Map.Entry<String, String> e : m.state().entrySet()) {
                mh.append('\n').append(e.getKey()).append(": ").append(e.getValue());
            }
            mh.append('\n').append(L.tr("ticksleuth.mob.chat.path", m.pathCalls(), m.pathFails(),
                    m.lastPathFail() != null ? L.tr("ticksleuth.mob.chat.path_last", m.lastPathFail()) : ""));
            mh.append('\n').append(L.tr("ticksleuth.mob.chat.top_parts"));
            for (MobReport.Part p : m.topParts()) {
                mh.append("\n  ").append(p.label()).append(" – ").append(L.num(p.msPerTick() * 1000, 0)).append(" µs");
            }
            line(src, Component.literal(" " + n + ". ").withStyle(ChatFormatting.GRAY)
                    .append(Component.literal(m.name()).withStyle(ChatFormatting.WHITE)
                            .withStyle(s -> s.withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(mh.toString())))))
                    .append(Component.literal(" " + L.num(m.microsPerTick(), 0) + " µs/" + L.tr("ticksleuth.unit.tick")
                            + (m.findings().isEmpty() ? "" : " – " + String.join(", ", m.findings())) + " ").withStyle(ChatFormatting.GRAY))
                    .append(highlight(m.entityId())));
        }
        line(src, Component.literal(L.tr("ticksleuth.chat.report_file", "config/ticksleuth/mobs/mob_" + r.time() + ".json")).withStyle(ChatFormatting.DARK_GRAY));
    }

    private static Component highlight(int entityId) {
        String hover = L.tr("ticksleuth.mob.chat.highlight.hover");
        return Component.literal("[" + L.tr("ticksleuth.gui.btn.highlight") + "]").withStyle(ChatFormatting.LIGHT_PURPLE).withStyle(s -> s
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, "/ticksleuth mob highlight " + entityId))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
    }

    private static void line(CommandSourceStack src, Component c) {
        src.sendSuccess(() -> c, false);
    }
}
