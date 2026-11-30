package de.ticksleuth.mob;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Hebt einen Mob für EINEN Spieler hervor: Leuchten (Glowing-Flag nur im Paket an diesen Spieler) und
 * eine Partikelsäule, die nur er sieht. Am Mob und in der Welt ändert sich nichts – der Server schickt
 * nach Ablauf die echten Werte erneut. Funktioniert auch mit Vanilla-Clients.
 */
public final class MobHighlight {

    private static final int GLOWING_BIT = 1 << 6; // Entity.FLAG_GLOWING
    private static final List<Entry> ACTIVE = new ArrayList<>();

    private record Entry(ServerPlayer player, Entity entity, int[] ticksLeft) {
    }

    private MobHighlight() {
    }

    /** Hebt den Mob für {@code seconds} Sekunden hervor (Server-Thread). */
    public static void show(ServerPlayer player, Entity entity, int seconds) {
        ACTIVE.removeIf(e -> e.player() == player && e.entity() == entity);
        ACTIVE.add(new Entry(player, entity, new int[]{seconds * 20}));
        sendGlow(player, entity, true);
    }

    /** Jeden Server-Tick: Leuchten auffrischen, Partikel zeigen, nach Ablauf zurücksetzen. */
    static void tick() {
        if (ACTIVE.isEmpty()) {
            return;
        }
        Iterator<Entry> it = ACTIVE.iterator();
        while (it.hasNext()) {
            Entry e = it.next();
            int left = --e.ticksLeft()[0];
            boolean gone = e.entity().isRemoved() || e.player().hasDisconnected() || e.player().level() != e.entity().level();
            if (left <= 0 || gone) {
                if (!e.player().hasDisconnected()) {
                    sendGlow(e.player(), e.entity(), false);
                }
                it.remove();
                continue;
            }
            if (left % 10 == 0) {
                sendGlow(e.player(), e.entity(), true); // falls der Server die Flags zwischendurch neu geschickt hat
                if (e.entity().level() instanceof ServerLevel sl) {
                    sl.sendParticles(e.player(), ParticleTypes.END_ROD, true, e.entity().getX(), e.entity().getY() + e.entity().getBbHeight() + 0.5,
                            e.entity().getZ(), 6, 0.05, 0.6, 0.05, 0.01);
                }
            }
        }
    }

    private static void sendGlow(ServerPlayer player, Entity entity, boolean glow) {
        byte flags = entity.getEntityData().get(Entity.DATA_SHARED_FLAGS_ID);
        byte value = glow ? (byte) (flags | GLOWING_BIT) : flags; // false = echte Werte des Servers
        player.connection.send(new ClientboundSetEntityDataPacket(entity.getId(),
                List.of(SynchedEntityData.DataValue.create(Entity.DATA_SHARED_FLAGS_ID, value))));
    }
}
