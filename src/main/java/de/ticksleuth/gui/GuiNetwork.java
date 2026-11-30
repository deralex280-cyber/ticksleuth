package de.ticksleuth.gui;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.share.DiscordSecrets;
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
 * Phase 9: optionale Pakete für das TickSleuth-Fenster und das HUD. Clients ohne TickSleuth können weiter beitreten (optional),
 * der Server schickt ihnen nie etwas davon.
 * <ul>
 *   <li>Client → Server {@link Request}: Seite anfordern (nur bei geöffnetem Fenster bzw. aktivem HUD, höchstens ~1×/s)</li>
 *   <li>Server → Client {@link Page}: Seite als JSON (nur, was dieser Spieler sehen darf)</li>
 *   <li>Client → Server {@link Setting}: Server-Einstellung ändern (nur Admins, Liste erlaubter Schlüssel)</li>
 *   <li>Client → Server {@link Webhook}: Discord-Adresse aus dem verdeckten Eingabefeld (nur Discord-Berechtigte)</li>
 *   <li>{@link LanguageToServer} / {@link LanguageToClient}: TickSleuth-Sprache des Spielers abgleichen (Teil B)</li>
 * </ul>
 */
public final class GuiNetwork {

    /** Obergrenze einer Seite (der Server kürzt Listen vorher deutlich darunter). */
    static final int MAX_PAGE_CHARS = 900_000;

    private GuiNetwork() {
    }

    public record Request(String tab, String arg) implements CustomPacketPayload {
        public static final Type<Request> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(TickSleuth.MODID, "gui_request"));
        public static final StreamCodec<ByteBuf, Request> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(32), Request::tab, ByteBufCodecs.stringUtf8(256), Request::arg, Request::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    public record Page(String tab, String arg, String json) implements CustomPacketPayload {
        public static final Type<Page> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(TickSleuth.MODID, "gui_page"));
        public static final StreamCodec<ByteBuf, Page> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(32), Page::tab, ByteBufCodecs.stringUtf8(256), Page::arg,
                ByteBufCodecs.stringUtf8(MAX_PAGE_CHARS), Page::json, Page::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        @Override
        public String toString() {
            return "Page[" + tab + "/" + arg + ", " + json.length() + " Zeichen]";
        }
    }

    public record Setting(String key, String value) implements CustomPacketPayload {
        public static final Type<Setting> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(TickSleuth.MODID, "gui_setting"));
        public static final StreamCodec<ByteBuf, Setting> CODEC = StreamCodec.composite(
                ByteBufCodecs.stringUtf8(64), Setting::key, ByteBufCodecs.stringUtf8(64), Setting::value, Setting::new);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Die Adresse ist geheim: nie ausgeben, auch nicht über toString. */
    public record Webhook(String url) implements CustomPacketPayload {
        public static final Type<Webhook> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(TickSleuth.MODID, "gui_webhook"));
        public static final StreamCodec<ByteBuf, Webhook> CODEC = ByteBufCodecs.stringUtf8(512).map(Webhook::new, Webhook::url);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }

        @Override
        public String toString() {
            return "Webhook[" + DiscordSecrets.mask(url) + "]";
        }
    }

    /** Teil B: TickSleuth-Sprache des Spielers ("auto" oder ein Sprachcode), Client → Server (Wahl im Fenster bzw. beim Beitritt). */
    public record LanguageToServer(String code) implements CustomPacketPayload {
        public static final Type<LanguageToServer> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(TickSleuth.MODID, "language_to_server"));
        public static final StreamCodec<ByteBuf, LanguageToServer> CODEC = ByteBufCodecs.stringUtf8(16).map(LanguageToServer::new, LanguageToServer::code);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Teil B: Server → Client nach /ticksleuth language, damit der Client die Wahl auch lokal speichert (Fenster, Config-Bildschirm). */
    public record LanguageToClient(String code) implements CustomPacketPayload {
        public static final Type<LanguageToClient> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(TickSleuth.MODID, "language_to_client"));
        public static final StreamCodec<ByteBuf, LanguageToClient> CODEC = ByteBufCodecs.stringUtf8(16).map(LanguageToClient::new, LanguageToClient::code);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** Mod-Bus. */
    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar r = event.registrar("1").optional();
        r.playToServer(Request.TYPE, Request.CODEC, GuiNetwork::onRequest);
        r.playToClient(Page.TYPE, Page.CODEC, GuiNetwork::onPage);
        r.playToServer(Setting.TYPE, Setting.CODEC, GuiNetwork::onSetting);
        r.playToServer(Webhook.TYPE, Webhook.CODEC, GuiNetwork::onWebhook);
        r.playToServer(LanguageToServer.TYPE, LanguageToServer.CODEC, GuiNetwork::onLanguageToServer);
        r.playToClient(LanguageToClient.TYPE, LanguageToClient.CODEC, GuiNetwork::onLanguageToClient);
    }

    private static void onRequest(Request p, IPayloadContext ctx) {
        if (ctx.player() instanceof ServerPlayer sp) {
            GuiServer.onRequest(sp, p.tab(), p.arg());
        }
    }

    private static void onPage(Page p, IPayloadContext ctx) {
        if (FMLEnvironment.dist.isClient()) {
            de.ticksleuth.client.gui.GuiClient.onPage(p.tab(), p.arg(), p.json());
        }
    }

    private static void onSetting(Setting p, IPayloadContext ctx) {
        if (ctx.player() instanceof ServerPlayer sp) {
            GuiServer.onSetting(sp, p.key(), p.value());
        }
    }

    private static void onWebhook(Webhook p, IPayloadContext ctx) {
        if (ctx.player() instanceof ServerPlayer sp) {
            GuiServer.onWebhook(sp, p.url());
        }
    }

    private static void onLanguageToServer(LanguageToServer p, IPayloadContext ctx) {
        if (ctx.player() instanceof ServerPlayer sp) {
            de.ticksleuth.command.LanguageCommand.fromClient(sp, p.code());
        }
    }

    private static void onLanguageToClient(LanguageToClient p, IPayloadContext ctx) {
        if (FMLEnvironment.dist.isClient()) {
            de.ticksleuth.client.ClientLang.fromServer(p.code());
        }
    }

    /** @return true, wenn der Client des Spielers die Sprach-Pakete versteht (TickSleuth mit Teil B) */
    public static boolean hasLanguageChannel(ServerPlayer player) {
        return player.connection.hasChannel(LanguageToClient.TYPE);
    }

    /** @return true, wenn der Client des Spielers TickSleuth hat (Kanal ausgehandelt) */
    public static boolean hasTickSleuth(ServerPlayer player) {
        return player.connection.hasChannel(Page.TYPE);
    }
}
