package de.ticksleuth.gui;

import de.ticksleuth.i18n.L;
import com.google.gson.JsonObject;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.config.TickSleuthConfig;
import de.ticksleuth.share.ShareSetup;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Phase 9: Server-Seite des TickSleuth-Fensters (Server-Thread). Prüft bei JEDER Anfrage die Rechte:
 * <ul>
 *   <li>Admin (Berechtigungsstufe der Befehle bzw. Einzelspieler-Besitzer): alle Server-Daten und Einstellungen</li>
 *   <li>Discord nur mit der Discord-Berechtigung (wie /ticksleuth share)</li>
 *   <li>alle anderen: höchstens MSPT/TPS, und nur wenn gui.serverStatsForAll an ist</li>
 * </ul>
 * Anfragen werden gedrosselt (pro Seite höchstens alle 0,4 s, insgesamt höchstens 8 pro Sekunde und Spieler) – das Fenster
 * darf selbst keinen Lag erzeugen.
 */
public final class GuiServer {

    /** Spieler → {Sekunden-Start, Anfragen in dieser Sekunde}. */
    private static final Map<UUID, long[]> RATE = new ConcurrentHashMap<>();
    /** Spieler → (Seite → letzte Anfrage in ms). */
    private static final Map<UUID, Map<String, Long>> LAST = new ConcurrentHashMap<>();

    private GuiServer() {
    }

    /** Was dieser Spieler sehen darf. */
    public record Access(boolean admin, boolean discord, boolean live, int adminLevel) {
    }

    public static Access access(ServerPlayer p) {
        boolean owner = p.server.isSingleplayerOwner(p.getGameProfile());
        int level = TickSleuthConfig.commandPermissionLevel();
        boolean admin = owner || p.hasPermissions(level);
        boolean discord = admin && ShareSetup.allowed(p);
        boolean live = admin || TickSleuthConfig.get(TickSleuthConfig.GUI_SERVER_STATS_FOR_ALL);
        return new Access(admin, discord, live, level);
    }

    static void onRequest(ServerPlayer player, String tab, String arg) {
        long now = System.currentTimeMillis();
        long[] r = RATE.computeIfAbsent(player.getUUID(), k -> new long[2]);
        if (now - r[0] >= 1000) {
            r[0] = now;
            r[1] = 0;
        }
        if (++r[1] > 8) {
            return;
        }
        Map<String, Long> last = LAST.computeIfAbsent(player.getUUID(), k -> new HashMap<>());
        String key = tab + "|" + arg;
        Long prev = last.get(key);
        if (prev != null && now - prev < 400) {
            return;
        }
        last.put(key, now);
        if (last.size() > 64) {
            last.clear();
        }
        JsonObject page;
        String json;
        // Phase 10, Teil B: jede Seite in der Sprache des anfragenden Spielers
        try (L.Scope ignored = L.use(player)) {
            try {
                page = ServerViews.build(tab, arg == null ? "" : arg, player, access(player));
            } catch (RuntimeException e) {
                TickSleuth.LOGGER.warn("[TickSleuth] Window page '{}' failed: {}", tab, e.toString(), e);
                page = new View(tab, L.tr("ticksleuth.gui.error")).p(L.tr("ticksleuth.gui.error.page", e.getClass().getSimpleName()), View.RED).build();
            }
            json = page.toString();
            if (json.length() > GuiNetwork.MAX_PAGE_CHARS) {
                json = new View(tab, L.tr("ticksleuth.gui.too_big")).p(L.tr("ticksleuth.gui.too_big.text"), View.RED).build().toString();
            }
        }
        PacketDistributor.sendToPlayer(player, new GuiNetwork.Page(tab, arg == null ? "" : arg, json));
    }

    static void onSetting(ServerPlayer player, String key, String value) {
        Access a = access(player);
        if (key.equals("monitor.mode")) {
            // Teil B2: Modus des Server-Monitors – wie /ticksleuth monitor (mit Erklärung im Chat)
            de.ticksleuth.monitor.MonitorMode m = de.ticksleuth.monitor.MonitorMode.parse(value);
            if (!a.admin() || m == null) {
                player.sendSystemMessage(Component.literal("[TickSleuth] " + L.tr(L.of(player),
                        "ticksleuth.gui.setting.denied")).withStyle(ChatFormatting.RED));
                return;
            }
            de.ticksleuth.monitor.MonitorControl.setMode(m);
            try (L.Scope ignored = L.use(player)) {
                de.ticksleuth.command.MonitorModeCommand.explainTo(player, m);
            }
            TickSleuth.LOGGER.info("[TickSleuth] Setting changed via the window by {}: monitor.mode = {}", player.getGameProfile().getName(), m.id);
            return;
        }
        GuiSettings.Entry e = GuiSettings.entries().get(key);
        if (e == null || !a.admin() || (e.discord() && !a.discord())) {
            player.sendSystemMessage(Component.literal("[TickSleuth] " + L.tr(L.of(player),
                    "ticksleuth.gui.setting.denied")).withStyle(ChatFormatting.RED));
            return;
        }
        String error;
        try (L.Scope ignored = L.use(player)) {
            error = GuiSettings.apply(e, value);
        }
        if (error != null) {
            player.sendSystemMessage(Component.literal("[TickSleuth] " + error).withStyle(ChatFormatting.RED));
            return;
        }
        TickSleuth.LOGGER.info("[TickSleuth] Setting changed via the window by {}: {} = {}", player.getGameProfile().getName(), key,
                GuiSettings.current(e));
    }

    static void onWebhook(ServerPlayer player, String url) {
        if (!access(player).discord()) {
            player.sendSystemMessage(Component.literal("[TickSleuth] " + L.tr(L.of(player), "ticksleuth.gui.webhook.denied")).withStyle(ChatFormatting.RED));
            return;
        }
        try (L.Scope ignored = L.use(player)) {
            ShareSetup.store(player, url == null ? "" : url.trim());
        }
    }
}
