package de.ticksleuth.client.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientTickEvent;


/**
 * Phase 9: [Hervorheben] im TickSleuth-Fenster – zeigt eine Stelle 15 s lang mit Partikeln an. Rein clientseitig: die
 * Partikel entstehen nur im eigenen Client, die Welt und andere Spieler merken nichts davon.
 */
public final class HighlightMarker {

    private static String dimension;
    private static int x;
    private static int y;
    private static int z;
    private static int ticksLeft;

    private HighlightMarker() {
    }

    /** @param spec "dimension x y z" */
    public static void show(String spec) {
        String[] p = spec.trim().split(" ");
        if (p.length != 4) {
            return;
        }
        try {
            dimension = p[0];
            x = Integer.parseInt(p[1]);
            y = Integer.parseInt(p[2]);
            z = Integer.parseInt(p[3]);
            ticksLeft = 15 * 20;
        } catch (NumberFormatException e) {
            ticksLeft = 0;
        }
    }

    /** Spiel-Bus: alle 4 Ticks eine Partikelsäule und ein Hinweis in der Aktionsleiste. */
    public static void onClientTick(ClientTickEvent.Post event) {
        if (ticksLeft <= 0) {
            return;
        }
        ticksLeft--;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            ticksLeft = 0;
            return;
        }
        boolean here = mc.level.dimension().location().toString().equals(dimension);
        if (ticksLeft % 20 == 0) {
            String text = here
                    ? de.ticksleuth.i18n.L.tr("ticksleuth.highlight.here", x, y, z, Math.sqrt(mc.player.distanceToSqr(x + 0.5, y + 0.5, z + 0.5)))
                    : de.ticksleuth.i18n.L.tr("ticksleuth.highlight.elsewhere", dimension, x, y, z);
            mc.gui.setOverlayMessage(Component.literal(text), false);
        }
        if (!here || ticksLeft % 4 != 0) {
            return;
        }
        for (int i = 0; i < 24; i++) {
            mc.level.addParticle(ParticleTypes.END_ROD, x + 0.5, y + 0.5 + i * 0.75, z + 0.5, 0, 0.01, 0);
        }
        for (int a = 0; a < 16; a++) {
            double ang = a * Math.PI / 8;
            mc.level.addParticle(ParticleTypes.HAPPY_VILLAGER, x + 0.5 + Math.cos(ang) * 2, y + 1, z + 0.5 + Math.sin(ang) * 2, 0, 0, 0);
        }
    }
}
