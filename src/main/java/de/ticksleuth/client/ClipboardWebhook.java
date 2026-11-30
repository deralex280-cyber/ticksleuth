package de.ticksleuth.client;

import de.ticksleuth.share.DiscordSecrets;
import de.ticksleuth.share.ShareNetwork;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Client-Seite von /ticksleuth share setup: liest die Zwischenablage, prüft das Format und schickt nur eine echte
 * Discord-Webhook-Adresse an den Server. Der Inhalt der Zwischenablage wird nie angezeigt oder geloggt.
 */
public final class ClipboardWebhook {

    private ClipboardWebhook() {
    }

    /** Render-Thread: vom Server geschickte Adresse in die Zwischenablage legen (/ticksleuth share copy, nur Admins). */
    public static void copy(String url) {
        Minecraft mc = Minecraft.getInstance();
        if (!DiscordSecrets.isValid(url)) {
            return;
        }
        mc.keyboardHandler.setClipboard(url);
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal(de.ticksleuth.i18n.L.tr("ticksleuth.clip.copied", DiscordSecrets.mask(url))).withStyle(ChatFormatting.GREEN), false);
        }
    }

    /** Render-Thread (Paket-Handler). */
    public static void handle(int nonce) {
        Minecraft mc = Minecraft.getInstance();
        String clip = mc.keyboardHandler.getClipboard();
        String url = clip == null ? "" : clip.trim();
        if (!DiscordSecrets.isValid(url)) {
            if (mc.player != null) {
                mc.player.displayClientMessage(Component.literal(de.ticksleuth.i18n.L.tr("ticksleuth.clip.none")).withStyle(ChatFormatting.RED), false);
            }
            return;
        }
        PacketDistributor.sendToServer(new ShareNetwork.WebhookUrl(url, nonce));
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal(de.ticksleuth.i18n.L.tr("ticksleuth.clip.sent", DiscordSecrets.mask(url))).withStyle(ChatFormatting.GRAY), false);
        }
    }
}
