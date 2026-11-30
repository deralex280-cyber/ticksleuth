package de.ticksleuth.mob;

import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Txt;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import de.ticksleuth.monitor.SelfTest;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;

/**
 * /ticksleuth mob – Diagnose für Mobs:
 * <ul>
 *   <li>{@code /ticksleuth mob}: angeschauter Mob und alle Mobs gleichen Typs im Umkreis von 16 Blöcken
 *       (schaut man auf keinen Mob: alle Mobs im Umkreis von 16 Blöcken um den Spieler)</li>
 *   <li>{@code /ticksleuth mob <ziele>}: z. B. {@code @e[type=villager,distance=..20]}</li>
 *   <li>{@code /ticksleuth mob at <x y z> [radius]}: alle Mobs im Bereich</li>
 *   <li>{@code /ticksleuth mob highlight <id>}: Mob 15 s nur für dich leuchten lassen</li>
 * </ul>
 * Misst 20 s und ändert nichts an den Mobs.
 */
public final class MobCommand {

    private static final int MAX_MOBS = 64;
    private static final int SECONDS = 20;
    private static final int GROUP_RADIUS = 16;

    private MobCommand() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> mob() {
        return Commands.literal("mob")
                .executes(ctx -> looked(ctx.getSource()))
                .then(Commands.literal("at")
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .executes(ctx -> area(ctx.getSource(), BlockPosArgument.getLoadedBlockPos(ctx, "pos"), GROUP_RADIUS))
                                .then(Commands.argument("radius", IntegerArgumentType.integer(1, 64))
                                        .executes(ctx -> area(ctx.getSource(), BlockPosArgument.getLoadedBlockPos(ctx, "pos"),
                                                IntegerArgumentType.getInteger(ctx, "radius"))))))
                .then(Commands.literal("highlight")
                        .then(Commands.argument("id", IntegerArgumentType.integer(0))
                                .executes(ctx -> mark(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "id")))))
                .then(Commands.argument("targets", EntityArgument.entities())
                        .executes(ctx -> selected(ctx.getSource(), EntityArgument.getEntities(ctx, "targets"))));
    }

    private static int looked(CommandSourceStack src) throws CommandSyntaxException {
        ServerPlayer player = src.getPlayerOrException();
        Vec3 eye = player.getEyePosition();
        Vec3 end = eye.add(player.getViewVector(1.0F).scale(48));
        EntityHitResult hit = ProjectileUtil.getEntityHitResult(player, eye, end,
                player.getBoundingBox().expandTowards(player.getViewVector(1.0F).scale(48)).inflate(1),
                e -> e instanceof Mob && !e.isSpectator(), 48 * 48);
        if (hit != null && hit.getEntity() instanceof Mob target) {
            List<Mob> group = new ArrayList<>(target.level().getEntitiesOfClass(Mob.class,
                    target.getBoundingBox().inflate(GROUP_RADIUS), m -> m.getType() == target.getType()));
            return start(src, group, target.blockPosition(), target.level().dimension().location().toString(),
                    Txt.of("ticksleuth.mob.req.looked", target.getName().getString(), GROUP_RADIUS), target);
        }
        return area(src, player.blockPosition(), GROUP_RADIUS);
    }

    private static int area(CommandSourceStack src, BlockPos pos, int radius) {
        ServerLevel level = src.getLevel();
        List<Mob> mobs = new ArrayList<>(level.getEntitiesOfClass(Mob.class, new AABB(pos).inflate(radius)));
        return start(src, mobs, pos, level.dimension().location().toString(), Txt.of("ticksleuth.mob.req.area", radius), null);
    }

    private static int selected(CommandSourceStack src, Collection<? extends Entity> entities) {
        List<Mob> mobs = new ArrayList<>();
        for (Entity e : entities) {
            if (e instanceof Mob m) {
                mobs.add(m);
            }
        }
        if (mobs.isEmpty()) {
            src.sendFailure(Component.literal("[TickSleuth] " + L.tr("ticksleuth.mob.cmd.no_ai")));
            return 0;
        }
        Mob first = mobs.get(0);
        return start(src, mobs, first.blockPosition(), first.level().dimension().location().toString(), Txt.of("ticksleuth.mob.req.selected"), null);
    }

    private static int start(CommandSourceStack src, List<Mob> mobs, BlockPos center, String dim, Txt description, Entity focus) {
        if (de.ticksleuth.command.MonitorModeCommand.refuseWhenOff(src)) {
            return 0;
        }
        if (MobDiag.running()) {
            src.sendFailure(Component.literal("[TickSleuth] " + L.tr("ticksleuth.mob.cmd.running")));
            return 0;
        }
        if (SelfTest.running()) {
            src.sendFailure(Component.literal("[TickSleuth] " + L.tr("ticksleuth.mob.cmd.selftest")));
            return 0;
        }
        mobs.removeIf(m -> m.isRemoved() || !m.level().dimension().location().toString().equals(dim));
        if (mobs.isEmpty()) {
            src.sendFailure(Component.literal("[TickSleuth] " + L.tr("ticksleuth.mob.cmd.none")));
            return 0;
        }
        int found = mobs.size();
        if (mobs.size() > MAX_MOBS) {
            Vec3 c = Vec3.atCenterOf(center);
            mobs.sort(Comparator.comparingDouble(m -> m.position().distanceToSqr(c)));
            mobs = new ArrayList<>(mobs.subList(0, MAX_MOBS));
        }
        MobDiag.start(src, mobs, new MobDiag.MobRequest(dim, center, description, SECONDS, focus));
        int n = mobs.size();
        String msg = L.tr("ticksleuth.mob.cmd.started", SECONDS, n, found > n ? L.tr("ticksleuth.mob.cmd.nearest", n, found) : "", description);
        src.sendSuccess(() -> Component.literal("[TickSleuth] " + msg).withStyle(ChatFormatting.AQUA), false);
        if (focus != null && src.getPlayer() != null) {
            MobHighlight.show(src.getPlayer(), focus, 5);
        }
        return 1;
    }

    private static int mark(CommandSourceStack src, int id) throws CommandSyntaxException {
        ServerPlayer player = src.getPlayerOrException();
        Entity e = player.serverLevel().getEntity(id);
        if (e == null) {
            src.sendFailure(Component.literal("[TickSleuth] " + L.tr("ticksleuth.mob.cmd.not_found")));
            return 0;
        }
        MobHighlight.show(player, e, 15);
        double d = Math.sqrt(e.distanceToSqr(player));
        String msg = L.tr("ticksleuth.mob.cmd.glows", e.getName().getString(), d, e.getBlockX(), e.getBlockY(), e.getBlockZ());
        src.sendSuccess(() -> Component.literal("[TickSleuth] " + msg).withStyle(ChatFormatting.LIGHT_PURPLE), false);
        return 1;
    }
}
