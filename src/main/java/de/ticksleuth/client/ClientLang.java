package de.ticksleuth.client;

import de.ticksleuth.client.gui.TickSleuthClientConfig;
import de.ticksleuth.gui.GuiNetwork;
import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Lang;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Phase 10, Teil B: Sprache von TickSleuth auf dem Client. Standard ist die Spielsprache; mit /ticksleuth language bzw. im Fenster
 * (Einstellungen) wählt der Spieler eine eigene TickSleuth-Sprache (config/ticksleuth-client.toml, general.language).
 * <p>
 * Der Render-Thread übersetzt Fenster, HUD und lokale Chat-Meldungen in diese Sprache – sie wird einmal pro Client-Tick an den
 * Thread gebunden ({@link L#bindThread}). Minecrafts eigene Übersetzung der TickSleuth-Schlüssel (Tastennamen, Einstellungs-
 * bildschirm) stellt {@link LanguageOverride} um, auch im Hauptmenü. Mit einem Server, der TickSleuth hat, wird die Wahl
 * abgeglichen: der Client schickt sie beim Beitritt und bei jeder Änderung im Fenster, der Server schickt Änderungen per Befehl.
 */
public final class ClientLang {

    public static final String AUTO = "auto";

    /** Zuletzt mit dem Server abgeglichene Wahl (null = noch nicht in dieser Verbindung). */
    private static String lastSynced;

    private ClientLang() {
    }

    /** @return Spielsprache (Minecraft-Code, z. B. "de_de") */
    public static String gameCode() {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return Lang.EN.code();
        }
        return mc.getLanguageManager() != null ? mc.getLanguageManager().getSelected() : mc.options.languageCode;
    }

    /** @return gewählte TickSleuth-Sprache ("auto" oder ein Sprachcode) */
    public static String preference() {
        String p = TickSleuthClientConfig.get(TickSleuthClientConfig.LANGUAGE);
        return p == null || p.isBlank() ? AUTO : p;
    }

    /** @return Sprache, in der TickSleuth auf diesem Client erscheint (eigene Wahl, sonst Spielsprache) */
    public static Lang current() {
        String pref = preference();
        if (!AUTO.equals(pref)) {
            Lang l = Lang.byCode(pref);
            if (l != null) {
                return l;
            }
        }
        return Lang.fromCode(gameCode());
    }

    /** Jeder Client-Tick (Render-Thread, auch im Hauptmenü): Sprache an den Thread binden – auch nach einem Wechsel. */
    static void onClientTick(ClientTickEvent.Pre event) {
        Lang lang = current();
        L.bindThread(lang);
        de.ticksleuth.report.ReportLang.setClientLang(lang);
        LanguageOverride.update(lang, gameCode());
        // Änderung über den Config-Bildschirm oder die Datei: dem Server mitteilen
        String pref = preference();
        if (!pref.equals(lastSynced) && sendToServer(pref)) {
            lastSynced = pref;
        }
    }

    /** Render-Thread: Wahl im Fenster (Einstellungen) – lokal speichern und dem Server mitteilen. */
    public static void choose(String code) {
        String c = normalize(code);
        if (c == null) {
            return;
        }
        TickSleuthClientConfig.set(TickSleuthClientConfig.LANGUAGE, c);
        L.bindThread(current()); // sofort, nicht erst im nächsten Tick (das Fenster baut gleich neu)
        if (sendToServer(c)) {
            lastSynced = c; // vor der nächsten Seiten-Anfrage, damit die Server-Seiten schon in der neuen Sprache kommen
        }
        de.ticksleuth.client.gui.GuiClient.clear(); // Server-Seiten in der neuen Sprache neu anfordern
    }

    /** Render-Thread (Paket vom Server nach /ticksleuth language): nur lokal speichern, nicht zurückschicken. */
    public static void fromServer(String code) {
        String c = normalize(code);
        if (c != null) {
            TickSleuthClientConfig.set(TickSleuthClientConfig.LANGUAGE, c);
            lastSynced = c; // kommt vom Server – nicht zurückschicken
            L.bindThread(current());
            de.ticksleuth.client.gui.GuiClient.clear();
        }
    }

    /** Beim Betreten eines Servers: die lokale Wahl mitteilen (der Client mit TickSleuth ist maßgeblich). */
    static void onLoggingIn(ClientPlayerNetworkEvent.LoggingIn event) {
        lastSynced = null;
        String pref = preference();
        if (sendToServer(pref)) {
            lastSynced = pref;
        }
    }

    /** @return true, wenn gesendet (Server hat TickSleuth mit Sprach-Paketen) */
    private static boolean sendToServer(String code) {
        ClientPacketListener c = Minecraft.getInstance().getConnection();
        if (c != null && c.hasChannel(GuiNetwork.LanguageToServer.TYPE)) {
            PacketDistributor.sendToServer(new GuiNetwork.LanguageToServer(code));
            return true;
        }
        return false;
    }

    /** @return "auto" oder der Code einer verfügbaren Sprache, sonst null */
    private static String normalize(String code) {
        if (code == null) {
            return null;
        }
        if (AUTO.equalsIgnoreCase(code.trim())) {
            return AUTO;
        }
        Lang l = Lang.byCode(code);
        return l != null ? l.code() : null;
    }
}
