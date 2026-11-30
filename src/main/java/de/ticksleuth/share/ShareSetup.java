package de.ticksleuth.share;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.core.TickSleuthWorker;
import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Lang;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.security.SecureRandom;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Server-Seite der Einrichtung: Anfrage an den Client (mit Einmal-Nummer), Annahme der Adresse nur als Antwort auf
 * eine eigene Anfrage, nur mit Berechtigung, Format erneut prüfen, speichern, Testnachricht senden.
 */
public final class ShareSetup {

    private static final SecureRandom RANDOM = new SecureRandom();
    /** Spieler → {Einmal-Nummer, Ablaufzeit}. */
    private static final Map<UUID, long[]> PENDING = new ConcurrentHashMap<>();

    private ShareSetup() {
    }

    /** Darf diese Quelle Discord einrichten/senden? OP-Stufe aus der Config, im Einzelspieler der Spieler selbst. */
    public static boolean allowed(CommandSourceStack src) {
        if (src.hasPermission(TickSleuthConfig.SPEC.isLoaded() ? TickSleuthConfig.DISCORD_PERMISSION_LEVEL.get() : 2)) {
            return true;
        }
        ServerPlayer p = src.getPlayer();
        return p != null && src.getServer().isSingleplayerOwner(p.getGameProfile());
    }

    /** Darf dieser Spieler Discord sehen und bedienen? (Phase 9: auch für das Fenster) */
    public static boolean allowed(ServerPlayer p) {
        return p.hasPermissions(TickSleuthConfig.get(TickSleuthConfig.DISCORD_PERMISSION_LEVEL)) || p.server.isSingleplayerOwner(p.getGameProfile());
    }

    /** @return true, wenn der Client TickSleuth hat (optionaler Kanal ausgehandelt) */
    public static boolean clientCanAnswer(ServerPlayer player) {
        return player.connection.hasChannel(ShareNetwork.RequestClipboard.TYPE);
    }

    /** @return true, wenn der Client TickSleuth hat und die Anfrage gesendet wurde */
    public static boolean request(ServerPlayer player) {
        if (!clientCanAnswer(player)) {
            return false;
        }
        int nonce = RANDOM.nextInt(Integer.MAX_VALUE);
        PENDING.put(player.getUUID(), new long[]{nonce, System.currentTimeMillis() + 60_000});
        net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player, new ShareNetwork.RequestClipboard(nonce));
        return true;
    }

    /** Server-Thread: Adresse vom Client. */
    static void onUrlFromClient(ServerPlayer player, String url, int nonce) {
        long[] pending = PENDING.remove(player.getUUID());
        if (pending == null || pending[0] != nonce || System.currentTimeMillis() > pending[1]) {
            TickSleuth.LOGGER.warn("[TickSleuth] Unexpected webhook address from {} ignored (no open request).", player.getGameProfile().getName());
            return;
        }
        store(player, url);
    }

    /**
     * Server-Thread: Adresse aus dem verdeckten Eingabefeld des TickSleuth-Fensters (Phase 9) oder aus der Zwischenablage
     * (nach geprüfter Einmal-Nummer) – Berechtigung prüfen, Format prüfen, speichern, Testnachricht senden.
     */
    public static void store(ServerPlayer player, String url) {
        Lang lang = L.of(player);
        if (!allowed(player)) {
            player.sendSystemMessage(Component.literal(L.tr(lang, "ticksleuth.share.setup.denied")).withStyle(ChatFormatting.RED));
            return;
        }
        if (!DiscordSecrets.isValid(url)) {
            player.sendSystemMessage(Component.literal(L.tr(lang, "ticksleuth.share.setup.invalid")).withStyle(ChatFormatting.RED));
            return;
        }
        var server = player.server;
        TickSleuthWorker.submit("Discord setup", () -> {
            try {
                DiscordSecrets.setUrl(url);
            } catch (Exception e) {
                server.execute(() -> player.sendSystemMessage(Component.literal(L.tr(lang, "ticksleuth.share.setup.save_failed",
                        e.getClass().getSimpleName())).withStyle(ChatFormatting.RED)));
                return;
            }
            DiscordShare.sendTest(url).thenAccept(r -> server.execute(() -> player.sendSystemMessage(r.ok()
                    ? Component.literal(L.tr(lang, "ticksleuth.share.setup.done", DiscordSecrets.mask(url))).withStyle(ChatFormatting.GREEN)
                    : Component.literal(L.tr(lang, "ticksleuth.share.setup.test_failed", DiscordSecrets.mask(url), r.message().get(lang)))
                    .withStyle(ChatFormatting.GOLD))));
        });
    }
}
