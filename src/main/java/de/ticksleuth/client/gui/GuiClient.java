package de.ticksleuth.client.gui;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.ticksleuth.TickSleuth;
import de.ticksleuth.gui.GuiNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Phase 9: Client-Seite der Fenster-Pakete. Fragt Seiten nur an, solange das Fenster offen bzw. das HUD aktiv ist,
 * und merkt sich die letzte Antwort pro Seite.
 */
public final class GuiClient {

    private static final Map<String, JsonObject> PAGES = new ConcurrentHashMap<>();
    private static volatile JsonObject live;
    private static volatile long liveAtMillis;
    private static volatile long version;

    private GuiClient() {
    }

    /** Render-Thread (Paket-Handler). */
    public static void onPage(String tab, String arg, String json) {
        try {
            JsonObject o = JsonParser.parseString(json).getAsJsonObject();
            if ("live".equals(tab)) {
                live = o;
                liveAtMillis = System.currentTimeMillis();
            } else {
                PAGES.put(tab + "|" + arg, o);
                version++;
            }
        } catch (RuntimeException e) {
            TickSleuth.LOGGER.debug("[TickSleuth] Cannot read window page: {}", e.toString());
        }
    }

    /** @return true, wenn der Server TickSleuth hat (sonst gibt es nur Client-Daten) */
    public static boolean serverAvailable() {
        ClientPacketListener c = Minecraft.getInstance().getConnection();
        return c != null && c.hasChannel(GuiNetwork.Request.TYPE);
    }

    public static void request(String tab, String arg) {
        if (serverAvailable()) {
            PacketDistributor.sendToServer(new GuiNetwork.Request(tab, arg == null ? "" : arg));
        }
    }

    public static JsonObject page(String tab, String arg) {
        return PAGES.get(tab + "|" + (arg == null ? "" : arg));
    }

    /** Ändert sich bei jeder neuen Seite (zum Neu-Layouten). */
    public static long version() {
        return version;
    }

    /** @return letzte Live-Werte (MSPT/TPS) oder null, wenn älter als 5 s */
    public static JsonObject live() {
        JsonObject l = live;
        return l != null && System.currentTimeMillis() - liveAtMillis < 5000 ? l : null;
    }

    public static void setting(String key, String value) {
        if (serverAvailable()) {
            PacketDistributor.sendToServer(new GuiNetwork.Setting(key, value));
        }
    }

    /** Discord-Adresse aus dem verdeckten Feld – nur per Paket, nie über Chat oder Befehlsverlauf. */
    public static void webhook(String url) {
        if (serverAvailable()) {
            PacketDistributor.sendToServer(new GuiNetwork.Webhook(url));
        }
    }

    /** Beim Verlassen der Welt: alte Seiten verwerfen (anderer Server = andere Rechte). */
    public static void clear() {
        PAGES.clear();
        live = null;
    }
}
