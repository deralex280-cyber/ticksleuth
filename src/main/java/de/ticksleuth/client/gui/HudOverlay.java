package de.ticksleuth.client.gui;

import com.google.gson.JsonObject;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.monitor.ClientPerformance;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.client.event.RegisterGuiLayersEvent;

import java.util.Locale;

/**
 * Phase 9: kleines HUD mit MSPT, TPS und FPS (standardmäßig aus). Kostet praktisch nichts: der Text wird nur alle
 * 500 ms neu gebaut, MSPT/TPS fragt der Client höchstens einmal pro Sekunde beim Server an (nur wenn der Server TickSleuth
 * hat und es dem Spieler erlaubt). Bei F1 (GUI aus) und im F3-Menü ausgeblendet.
 */
public final class HudOverlay {

    private static final ResourceLocation ID = ResourceLocation.fromNamespaceAndPath(TickSleuth.MODID, "hud");
    private static Component text = Component.empty();
    private static long builtAt;
    private static long requestedAt;

    private HudOverlay() {
    }

    /** Mod-Bus. */
    public static void register(RegisterGuiLayersEvent event) {
        event.registerAboveAll(ID, HudOverlay::render);
    }

    private static void render(GuiGraphics g, DeltaTracker delta) {
        Minecraft mc = Minecraft.getInstance();
        if (!TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_ENABLED) || mc.options.hideGui || mc.getDebugOverlay().showDebugScreen()
                || mc.player == null) {
            return;
        }
        long now = System.currentTimeMillis();
        boolean server = TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_SHOW_MSPT) || TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_SHOW_TPS);
        if (server && now - requestedAt >= 1000 && !(mc.screen instanceof TickSleuthScreen)) {
            requestedAt = now;
            GuiClient.request("live", "");
        }
        if (now - builtAt >= 500) {
            builtAt = now;
            text = build(mc);
        }
        Font font = mc.font;
        float scale = TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_SCALE).floatValue();
        int w = font.width(text) + 6;
        int h = font.lineHeight + 3;
        int sw = (int) (g.guiWidth() / scale);
        int sh = (int) (g.guiHeight() / scale);
        TickSleuthClientConfig.Corner c = TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_CORNER);
        int x = c == TickSleuthClientConfig.Corner.TOP_LEFT || c == TickSleuthClientConfig.Corner.BOTTOM_LEFT ? 2 : sw - w - 2;
        int y = c == TickSleuthClientConfig.Corner.TOP_LEFT || c == TickSleuthClientConfig.Corner.TOP_RIGHT ? 2 : sh - h - 2;
        g.pose().pushPose();
        g.pose().scale(scale, scale, 1);
        g.fill(x, y, x + w, y + h, 0x90000000);
        g.drawString(font, text, x + 3, y + 2, 0xFFFFFFFF, false);
        g.pose().popPose();
    }

    private static Component build(Minecraft mc) {
        MutableComponent out = Component.empty();
        JsonObject live = GuiClient.live();
        boolean allowed = live != null && live.has("allowed") && live.get("allowed").getAsBoolean() && live.has("mspt");
        if (allowed && TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_SHOW_MSPT)) {
            double mspt = live.get("mspt").getAsDouble();
            part(out, "MSPT ", String.format(Locale.GERMANY, "%.1f", mspt), mspt <= 40 ? 0x55FF55 : mspt <= 50 ? 0xFFFF55 : 0xFF5555);
        }
        if (allowed && TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_SHOW_TPS)) {
            double tps = live.get("tps").getAsDouble();
            part(out, "TPS ", de.ticksleuth.i18n.L.num(tps, 1), tps >= 19.5 ? 0x55FF55 : tps >= 15 ? 0xFFFF55 : 0xFF5555);
        }
        if (TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_SHOW_FPS)) {
            int fps = mc.getFps();
            double base = ClientPerformance.baselineLearned ? ClientPerformance.baselineFps : 0;
            int color = base > 0 ? (fps >= base * 0.8 ? 0x55FF55 : fps >= base * 0.5 ? 0xFFFF55 : 0xFF5555)
                    : (fps >= 60 ? 0x55FF55 : fps >= 30 ? 0xFFFF55 : 0xFF5555);
            part(out, "FPS ", String.valueOf(fps), color);
        }
        if (allowed && live.has("analysis") && live.get("analysis").getAsLong() >= 0) {
            part(out, "", "● " + de.ticksleuth.i18n.L.tr("ticksleuth.hud.analysis"), 0x55FFFF);
        }
        return out;
    }

    private static void part(MutableComponent out, String label, String value, int color) {
        if (!out.getSiblings().isEmpty()) {
            out.append(Component.literal("  "));
        }
        out.append(Component.literal(label).withStyle(s -> s.withColor(TextColor.fromRgb(0xAAAAAA))));
        out.append(Component.literal(value).withStyle(s -> s.withColor(TextColor.fromRgb(color))));
    }
}
