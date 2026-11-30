package de.ticksleuth.client.gui;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import org.lwjgl.glfw.GLFW;

/**
 * Phase 9: Tastenkürzel (änderbar unter Optionen … > Steuerung … > Tastenbelegung … > TickSleuth).
 * Standard F7 (Fenster) und F6 (HUD): Vanilla belegt beide nicht, im Test-Modpack (~700 Mods) sind sie ebenfalls frei.
 */
public final class TickSleuthKeys {

    public static final KeyMapping OPEN = new KeyMapping("key.ticksleuth.open", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F7, "key.categories.ticksleuth");
    public static final KeyMapping HUD = new KeyMapping("key.ticksleuth.hud", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F6, "key.categories.ticksleuth");

    private TickSleuthKeys() {
    }

    /** Mod-Bus. */
    public static void register(RegisterKeyMappingsEvent event) {
        event.register(OPEN);
        event.register(HUD);
    }

    /** Spiel-Bus. */
    public static void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        while (OPEN.consumeClick()) {
            if (mc.player != null && mc.screen == null) {
                mc.setScreen(new TickSleuthScreen(null, null));
            }
        }
        while (HUD.consumeClick()) {
            boolean on = !TickSleuthClientConfig.get(TickSleuthClientConfig.HUD_ENABLED);
            TickSleuthClientConfig.set(TickSleuthClientConfig.HUD_ENABLED, on);
            mc.gui.setOverlayMessage(Component.literal("TickSleuth-HUD " + (on ? "an" : "aus")), false);
        }
    }
}
