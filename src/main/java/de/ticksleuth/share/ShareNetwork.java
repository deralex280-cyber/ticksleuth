package de.ticksleuth.share;

import de.ticksleuth.TickSleuth;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/**
 * Eigene Netzwerkpakete für /ticksleuth share setup (optional – Vanilla-Clients können weiter beitreten):
 * Server → Client "Zwischenablage lesen", Client → Server "Webhook-Adresse". Die Adresse läuft so nie über Chat
 * oder Befehlsverlauf. Handler laufen auf dem Hauptthread (Render- bzw. Server-Thread).
 */
public final class ShareNetwork {

    private ShareNetwork() {
    }

    /** Server bittet den Client, die Zwischenablage zu lesen. */
    public record RequestClipboard(int nonce) implements CustomPacketPayload {
        public static final Type<RequestClipboard> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(TickSleuth.MODID, "request_clipboard"));
        public static final StreamCodec<ByteBuf, RequestClipboard> CODEC = ByteBufCodecs.VAR_INT.map(RequestClipboard::new, RequestClipboard::nonce);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Client schickt die Adresse aus der Zwischenablage (nur wenn sie wie ein Discord-Webhook aussieht). */
    public record WebhookUrl(String url, int nonce) implements CustomPacketPayload {
        public static final Type<WebhookUrl> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(TickSleuth.MODID, "webhook_url"));
        public static final StreamCodec<ByteBuf, WebhookUrl> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(512), WebhookUrl::url, ByteBufCodecs.VAR_INT, WebhookUrl::nonce, WebhookUrl::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        /** Nie die Adresse ausgeben (falls ein Paket je geloggt wird). */
        @Override
        public String toString() {
            return "WebhookUrl[" + DiscordSecrets.mask(url) + "]";
        }
    }

    /** Server → Client eines Admins: Adresse direkt in seine Zwischenablage legen (nie in den Chat). */
    public record CopyWebhook(String url) implements CustomPacketPayload {
        public static final Type<CopyWebhook> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(TickSleuth.MODID, "copy_webhook"));
        public static final StreamCodec<ByteBuf, CopyWebhook> CODEC = ByteBufCodecs.stringUtf8(512).map(CopyWebhook::new, CopyWebhook::url);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        @Override
        public String toString() {
            return "CopyWebhook[" + DiscordSecrets.mask(url) + "]";
        }
    }

    /** Mod-Bus: Pakete registrieren. */
    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar r = event.registrar("1").optional();
        r.playToClient(RequestClipboard.TYPE, RequestClipboard.CODEC, ShareNetwork::onRequest);
        r.playToServer(WebhookUrl.TYPE, WebhookUrl.CODEC, ShareNetwork::onWebhook);
        r.playToClient(CopyWebhook.TYPE, CopyWebhook.CODEC, ShareNetwork::onCopy);
    }

    private static void onCopy(CopyWebhook p, IPayloadContext ctx) {
        if (FMLEnvironment.dist.isClient()) {
            de.ticksleuth.client.ClipboardWebhook.copy(p.url());
        }
    }

    private static void onRequest(RequestClipboard p, IPayloadContext ctx) {
        if (FMLEnvironment.dist.isClient()) {
            de.ticksleuth.client.ClipboardWebhook.handle(p.nonce());
        }
    }

    private static void onWebhook(WebhookUrl p, IPayloadContext ctx) {
        if (ctx.player() instanceof ServerPlayer sp) {
            ShareSetup.onUrlFromClient(sp, p.url(), p.nonce());
        }
    }
}
