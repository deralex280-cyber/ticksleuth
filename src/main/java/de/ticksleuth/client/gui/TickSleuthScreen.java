package de.ticksleuth.client.gui;

import de.ticksleuth.i18n.L;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.ticksleuth.client.ClientFrameMonitor;
import de.ticksleuth.share.DiscordSecrets;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Phase 9: das TickSleuth-Fenster. Links die Tabs (bei schmalen Fenstern oben ein Umschalter), rechts die Seite.
 * <p>
 * Eine Seite besteht aus Blöcken (siehe {@code de.ticksleuth.gui.View}) – vom Server (nur, was der Spieler sehen darf) und
 * vom eigenen Client (FPS, Render-Kosten, HUD). Daraus wird bei jeder Änderung einmal eine einfache Anzeigeliste
 * (Texte, Flächen, Knöpfe, Klickbereiche) gebaut; das Zeichnen pro Bild geht nur diese Liste durch. Daten fragt das
 * Fenster höchstens einmal pro Sekunde an, und nur solange es offen ist.
 */
public final class TickSleuthScreen extends Screen {

    static final String[] TABS = {"overview", "problems", "mods", "hotspots", "mobs", "dims", "worldgen", "history", "compare", "system", "settings"};
    /** @return Anzeigename eines Tabs in der Spielsprache (Teil B: Schlüssel ticksleuth.gui.tab.&lt;id&gt;) */
    static String tabName(int i) {
        return L.tr("ticksleuth.gui.tab." + TABS[i]);
    }
    /** Tabs, die (fast) nur Server-Daten haben – für Nicht-Admins ausgegraut. */
    private static final java.util.Set<String> SERVER_ONLY = java.util.Set.of("hotspots", "mobs", "dims", "worldgen", "compare");

    private static final int HEADER = 18;
    private static final int LINE = 10;
    private static final int BTN_H = 13;

    private static int rememberedTab;
    static String cmpA;
    static String cmpB;

    private int tab;
    private String arg;
    private boolean compact;
    private int sideW;
    private int cx;
    private int cy;
    private int cw;
    private int ch;

    private final List<Op> ops = new ArrayList<>();
    private int contentHeight;
    private double scroll;
    private JsonObject serverPage;
    private JsonObject clientPage;
    private long seenVersion = -1;
    private long lastServerRequest;
    private long lastClientBuild;
    private long lastLive;
    private boolean dirty = true;
    private boolean hasSearch;
    private EditBox search;
    private EditBox secret;
    private Op secretOp;
    private String status;
    private long statusUntil;
    private final Map<String, int[]> sorts = new HashMap<>();
    private boolean admin;

    /**
     * @param tab Tab-ID oder null (zuletzt benutzter)
     * @param arg Detail (z. B. Mod-ID) oder null
     */
    public TickSleuthScreen(String tab, String arg) {
        super(Component.literal("TickSleuth"));
        this.tab = rememberedTab;
        if (tab != null) {
            for (int i = 0; i < TABS.length; i++) {
                if (TABS[i].equals(tab) || tabName(i).equalsIgnoreCase(tab)) {
                    this.tab = i;
                }
            }
        }
        this.arg = arg;
    }

    @Override
    public boolean isPauseScreen() {
        return false; // im Einzelspieler läuft das Spiel weiter – sonst wären MSPT/FPS bedeutungslos
    }

    @Override
    protected void init() {
        compact = width < 360;
        sideW = compact ? 0 : Math.max(70, Math.min(110, maxTabWidth() + 14));
        cx = sideW + 8;
        cy = HEADER + (compact ? 16 : 4);
        cw = Math.max(60, width - cx - 14);
        ch = Math.max(20, height - cy - 6);
        String oldSearch = search != null ? search.getValue() : "";
        search = new EditBox(font, cx, cy, Math.min(160, cw), 12, Component.literal(L.tr("ticksleuth.screen.search")));
        search.setHint(Component.literal(L.tr("ticksleuth.screen.search_hint")).withStyle(s -> s.withColor(0x808080)));
        search.setValue(oldSearch);
        search.setResponder(s -> dirty = true);
        addWidget(search);
        String oldSecret = secret != null ? secret.getValue() : "";
        secret = new EditBox(font, cx, cy, 120, 12, Component.literal(L.tr("ticksleuth.screen.webhook")));
        secret.setMaxLength(512);
        // verdeckt: jedes Zeichen als * (der Inhalt wird nie angezeigt, geloggt oder in den Chat geschrieben)
        secret.setFormatter((s, pos) -> FormattedCharSequence.forward("*".repeat(s.length()), Style.EMPTY));
        secret.setHint(Component.literal(L.tr("ticksleuth.screen.webhook_hint")).withStyle(s -> s.withColor(0x808080)));
        secret.setValue(oldSecret);
        secret.visible = false;
        addWidget(secret);
        dirty = true;
        requestNow();
    }

    private int maxTabWidth() {
        int m = 0;
        for (int i = 0; i < TABS.length; i++) {
            String n = tabName(i);
            m = Math.max(m, font.width(n));
        }
        return m;
    }

    // ------------------------------------------------------------------ Daten

    private void requestNow() {
        lastServerRequest = 0;
        lastClientBuild = 0;
        lastLive = 0;
    }

    @Override
    public void tick() {
        long now = System.currentTimeMillis();
        if (now - lastLive >= 1000) {
            lastLive = now;
            GuiClient.request("live", "");
        }
        int refresh = serverPage != null && serverPage.has("refresh") ? serverPage.get("refresh").getAsInt() : 5;
        if (lastServerRequest == 0 || (refresh > 0 && now - lastServerRequest >= refresh * 1000L)) {
            lastServerRequest = now;
            GuiClient.request(TABS[tab], serverArg());
        }
        if (now - lastClientBuild >= 1000) {
            lastClientBuild = now;
            try {
                clientPage = ClientViews.build(TABS[tab], arg);
            } catch (RuntimeException e) {
                clientPage = null;
            }
            dirty = true;
        }
        if (GuiClient.version() != seenVersion) {
            seenVersion = GuiClient.version();
            JsonObject p = GuiClient.page(TABS[tab], serverArg());
            if (p != serverPage) {
                serverPage = p;
                dirty = true;
            }
        }
        JsonObject live = GuiClient.live();
        admin = live != null && live.has("admin") && live.get("admin").getAsBoolean();
    }

    /** Detail für die Server-Anfrage ("client:…" sind Client-Details → Server-Seite ohne Detail). */
    private String serverArg() {
        return arg == null || arg.startsWith("client:") ? "" : arg;
    }

    private void switchTab(int t, String a) {
        if (t != tab) {
            search.setValue("");
        }
        tab = t;
        rememberedTab = t;
        arg = a;
        scroll = 0;
        serverPage = GuiClient.page(TABS[tab], serverArg());
        clientPage = null;
        dirty = true;
        requestNow();
    }

    /** Für den UI-Test: Tab und Detail setzen. */
    void open(String tabId, String detail) {
        for (int i = 0; i < TABS.length; i++) {
            if (TABS[i].equals(tabId)) {
                switchTab(i, detail);
            }
        }
    }

    // ------------------------------------------------------------------ Anzeigeliste

    /** Ein Element der Anzeigeliste (Koordinaten relativ zum Inhaltsbereich). */
    private static final class Op {
        final int kind; // 0 Text, 1 Fläche, 2 Knopf, 3 Klickbereich, 4 Diagramm, 5 Geheimfeld
        int x;
        int y;
        int w;
        int h;
        FormattedCharSequence text;
        int color;
        String label;
        Runnable action;
        String tip;
        boolean enabled = true;
        int[] bars;
        int[] barColors;
        int[] marks;
        String[] markTips;
        int[] values;
        String unit;
        int limitY = -1;

        Op(int kind, int x, int y, int w, int h) {
            this.kind = kind;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }

        boolean contains(double mx, double my) {
            return mx >= x && mx < x + w && my >= y && my < y + h;
        }
    }

    private int argb(int rgb) {
        return 0xFF000000 | rgb;
    }

    private void layout() {
        dirty = false;
        ops.clear();
        secretOp = null;
        hasSearch = false;
        int y = 0;
        List<JsonObject> pages = new ArrayList<>();
        boolean settings = TABS[tab].equals("settings");
        boolean server = GuiClient.serverAvailable();
        if (settings && clientPage != null) {
            pages.add(clientPage);
        }
        if (server && serverPage != null && (arg == null || !arg.startsWith("client:"))) {
            pages.add(serverPage);
        }
        if (!settings && clientPage != null) {
            pages.add(clientPage);
        }
        for (JsonObject p : pages) {
            for (JsonElement el : p.getAsJsonArray("blocks")) {
                if (el.getAsJsonObject().has("search") && el.getAsJsonObject().get("search").getAsBoolean()) {
                    hasSearch = true;
                }
            }
        }
        if (hasSearch) {
            y += 16;
        }
        if (!server) {
            y = text(y, 0, cw, L.tr("ticksleuth.screen.no_server_mod"), 0x808080);
            y += 4;
        } else if (serverPage == null && !SERVER_ONLY.contains(TABS[tab]) && clientPage == null) {
            y = text(y, 0, cw, L.tr("ticksleuth.screen.loading"), 0x808080);
        } else if (serverPage == null && SERVER_ONLY.contains(TABS[tab])) {
            y = text(y, 0, cw, L.tr("ticksleuth.screen.loading"), 0x808080);
        }
        boolean first = true;
        for (JsonObject p : pages) {
            if (!first) {
                y += 6;
                ops.add(fill(0, y, cw, 1, 0xFF404040));
                y += 6;
            }
            first = false;
            for (JsonElement el : p.getAsJsonArray("blocks")) {
                y = block(el.getAsJsonObject(), y);
            }
        }
        contentHeight = y + 6;
        scroll = Math.max(0, Math.min(scroll, Math.max(0, contentHeight - ch)));
    }

    private Op fill(int x, int y, int w, int h, int color) {
        Op o = new Op(1, x, y, w, h);
        o.color = color;
        return o;
    }

    /** Text mit Zeilenumbruch; @return neues y */
    private int text(int y, int x, int w, String s, int color) {
        for (FormattedCharSequence line : font.split(Component.literal(s), Math.max(20, w))) {
            Op o = new Op(0, x, y, w, LINE);
            o.text = line;
            o.color = argb(color);
            ops.add(o);
            y += LINE;
        }
        return y;
    }

    private int block(JsonObject b, int y) {
        String t = b.get("t").getAsString();
        switch (t) {
            case "h" -> {
                y += 3;
                y = text(y, 0, cw, s(b, "x"), b.has("c") ? b.get("c").getAsInt() : 0x55FFFF);
                ops.add(fill(0, y, Math.min(cw, 160), 1, 0xFF303030));
                y += 3;
            }
            case "p" -> y = text(y, b.has("i") ? b.get("i").getAsInt() : 0, cw - (b.has("i") ? b.get("i").getAsInt() : 0), s(b, "x"),
                    b.has("c") ? b.get("c").getAsInt() : 0xFFFFFF);
            case "sep" -> {
                y += 4;
                ops.add(fill(0, y, cw, 1, 0xFF404040));
                y += 5;
            }
            case "kv" -> y = kv(b.getAsJsonArray("r"), y);
            case "btn" -> y = buttons(b.getAsJsonArray("b"), 0, y, cw) + 2;
            case "table" -> y = table(b, y);
            case "graph" -> y = graph(b, y);
            case "set" -> y = setting(b, y);
            case "prob" -> y = problem(b, y);
            case "secret" -> y = secretBlock(b, y);
            case "cmpsel" -> y = compareSelection(y);
            default -> {
            }
        }
        return y;
    }

    private static String s(JsonObject o, String k) {
        return o.has(k) && o.get(k).isJsonPrimitive() ? o.get(k).getAsString() : "";
    }

    private int kv(JsonArray rows, int y) {
        int keyW = 0;
        for (JsonElement r : rows) {
            keyW = Math.max(keyW, font.width(r.getAsJsonArray().get(0).getAsString()));
        }
        keyW = Math.min(keyW + 8, Math.max(50, cw * 2 / 5));
        boolean stacked = cw - keyW < 80; // sehr schmal: Wert unter den Schlüssel
        for (JsonElement r : rows) {
            JsonArray a = r.getAsJsonArray();
            String k = a.get(0).getAsString();
            String v = a.size() > 1 ? a.get(1).getAsString() : "";
            int color = a.size() > 2 ? Integer.parseInt(a.get(2).getAsString()) : 0xFFFFFF;
            Op ko = new Op(0, 0, y, keyW, LINE);
            ko.text = Component.literal(font.plainSubstrByWidth(k, keyW - 4)).getVisualOrderText();
            ko.color = argb(0xAAAAAA);
            ops.add(ko);
            if (stacked) {
                y = text(y + LINE, 6, cw - 6, v, color);
            } else {
                y = Math.max(y + LINE, text(y, keyW, cw - keyW, v, color));
            }
        }
        return y + 2;
    }

    /** Knöpfe mit Zeilenumbruch; @return y unter den Knöpfen */
    private int buttons(JsonArray items, int x0, int y, int w) {
        int x = x0;
        for (JsonElement e : items) {
            JsonObject b = e.getAsJsonObject();
            String label = s(b, "l");
            int bw = font.width(label) + 10;
            if (x > x0 && x + bw > x0 + w) {
                x = x0;
                y += BTN_H + 2;
            }
            Op o = new Op(2, x, y, Math.min(bw, w), BTN_H);
            o.label = label;
            o.tip = b.has("tip") ? s(b, "tip") : b.has("cmd") ? "/" + s(b, "cmd") : null;
            o.action = action(b);
            ops.add(o);
            x += bw + 4;
        }
        return y + BTN_H + 2;
    }

    private Runnable action(JsonObject b) {
        if (b.has("cmd")) {
            String cmd = s(b, "cmd");
            return () -> runCommand(cmd);
        }
        if (b.has("open")) {
            String t = s(b, "open");
            String a = b.has("arg") ? s(b, "arg") : null;
            return () -> open(t, a);
        }
        String act = s(b, "act");
        String a = b.has("arg") ? s(b, "arg") : null;
        return switch (act) {
            case "back" -> () -> switchTab(tab, null);
            case "highlight" -> () -> {
                HighlightMarker.show(a);
                setStatus(L.tr("ticksleuth.screen.highlighted"));
            };
            case "clientAnalysis" -> () -> {
                int sec = a != null ? Integer.parseInt(a) : 30;
                if (!ClientFrameMonitor.startManual(sec)) {
                    setStatus(L.tr("ticksleuth.screen.analysis_running"));
                    return;
                }
                // Phase 9b: Fenster schließen – Sekunden mit offenem Menü zählen nicht (es soll das Spiel gemessen werden)
                if (minecraft != null && minecraft.player != null) {
                    minecraft.player.displayClientMessage(Component.literal(L.tr("ticksleuth.screen.analysis_started", sec)).withStyle(ChatFormatting.AQUA), false);
                }
                onClose();
            };
            case "compareA" -> () -> {
                cmpA = a;
                dirty = true;
            };
            case "compareB" -> () -> {
                cmpB = a;
                dirty = true;
            };
            default -> null;
        };
    }

    private void runCommand(String cmd) {
        if (minecraft == null || minecraft.player == null) {
            return;
        }
        minecraft.player.connection.sendCommand(cmd);
        setStatus(L.tr("ticksleuth.screen.executed", cmd));
        lastServerRequest = System.currentTimeMillis() - 4000; // in ~1 s neu laden
    }

    private void setStatus(String s) {
        status = s;
        statusUntil = System.currentTimeMillis() + 5000;
    }

    // ------------------------------------------------------------------ Tabelle

    private int table(JsonObject b, int y) {
        String id = s(b, "id");
        JsonArray cols = b.getAsJsonArray("cols");
        int n = cols.size();
        int[] sort = sorts.computeIfAbsent(id, k -> new int[]{b.has("sort") ? b.get("sort").getAsInt() : -1,
                b.has("desc") && b.get("desc").getAsBoolean() ? 1 : 0});
        // Zeilen filtern und sortieren
        String f = search.getValue().trim().toLowerCase(Locale.ROOT);
        List<JsonObject> rows = new ArrayList<>();
        boolean anyButtons = false;
        for (JsonElement e : b.getAsJsonArray("rows")) {
            JsonObject r = e.getAsJsonObject();
            if (!f.isEmpty() && b.has("search") && b.get("search").getAsBoolean() && !r.get("c").toString().toLowerCase(Locale.ROOT).contains(f)) {
                continue;
            }
            rows.add(r);
            anyButtons |= r.has("b");
        }
        if (sort[0] >= 0 && sort[0] < n) {
            int c = sort[0];
            boolean num = cols.get(c).getAsJsonObject().get("num").getAsBoolean() || hasNumericSortKey(rows, c);
            Comparator<JsonObject> cmp = num ? Comparator.comparingDouble(r -> number(sortKey(r, c)))
                    : Comparator.comparing(r -> sortKey(r, c).toLowerCase(Locale.ROOT));
            rows.sort(sort[1] == 1 ? cmp.reversed() : cmp);
        }
        // Spalten auswählen: niedrige Priorität fällt bei schmalem Fenster weg
        int btnW = 0;
        if (anyButtons) {
            for (JsonObject r : rows) {
                if (r.has("b")) {
                    int w = 0;
                    for (JsonElement be : r.getAsJsonArray("b")) {
                        w += font.width(s(be.getAsJsonObject(), "l")) + 14;
                    }
                    btnW = Math.max(btnW, w);
                }
            }
        }
        boolean buttonsBelow = anyButtons && cw - btnW < 90;
        int avail = cw - (anyButtons && !buttonsBelow ? btnW : 0);
        // Spalten: Mindestbreite = Kopf (mit Sortierpfeil), Wunschbreite = breiteste Zelle (erste 60 Zeilen).
        // Bei schmalem Fenster fallen Spalten mit niedriger Priorität weg; Platz wird nach Wunschbreite verteilt.
        int[] minW = new int[n];
        int[] wantW = new int[n];
        for (int i = 0; i < n; i++) {
            JsonObject c = cols.get(i).getAsJsonObject();
            minW[i] = font.width(s(c, "n") + " ▼") + 6;
            int want = minW[i];
            int k = 0;
            for (JsonObject r : rows) {
                if (++k > 60) {
                    break;
                }
                JsonArray cells = r.getAsJsonArray("c");
                if (i < cells.size()) {
                    want = Math.max(want, font.width(cells.get(i).getAsString()) + 8);
                }
            }
            boolean primary = c.get("p").getAsInt() >= 9;
            wantW[i] = Math.min(want, primary ? Math.max(minW[i], avail / 2) : 150);
            if (primary) {
                minW[i] = Math.max(minW[i], Math.min(wantW[i], Math.max(70, avail * 2 / 5)));
            }
        }
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            order.add(i);
        }
        order.sort(Comparator.comparingInt((Integer i) -> cols.get(i).getAsJsonObject().get("p").getAsInt()).reversed());
        List<Integer> shown = new ArrayList<>();
        int minSum = 0;
        for (int i : order) {
            if (shown.isEmpty() || minSum + minW[i] <= avail) {
                shown.add(i);
                minSum += minW[i];
            }
        }
        shown.sort(Integer::compare);
        int extra = Math.max(0, avail - minSum);
        int wantExtra = 0;
        for (int i : shown) {
            wantExtra += Math.max(0, wantW[i] - minW[i]);
        }
        int[] colX = new int[n];
        int[] colW = new int[n];
        int x = 0;
        for (int i : shown) {
            int add = wantExtra > 0 ? Math.min(Math.max(0, wantW[i] - minW[i]), (int) ((long) extra * Math.max(0, wantW[i] - minW[i]) / wantExtra)) : 0;
            colX[i] = x;
            colW[i] = minW[i] + add;
            x += colW[i];
        }
        // Kopfzeile (Klick sortiert)
        ops.add(fill(0, y, cw, LINE + 2, 0xFF262626));
        for (int i : shown) {
            JsonObject c = cols.get(i).getAsJsonObject();
            String name = s(c, "n") + (sort[0] == i ? (sort[1] == 1 ? " ▼" : " ▲") : "");
            boolean num = c.get("num").getAsBoolean();
            String head = font.plainSubstrByWidth(name, colW[i] - 4);
            Op o = new Op(0, colX[i] + (num ? Math.max(2, colW[i] - 3 - font.width(head)) : 2), y + 2, colW[i], LINE);
            o.text = Component.literal(head).getVisualOrderText();
            o.color = argb(0xFFFFAA);
            ops.add(o);
            int col = i;
            Op hit = new Op(3, colX[i], y, colW[i], LINE + 2);
            hit.tip = L.tr("ticksleuth.screen.sort_by", s(c, "n"));
            hit.action = () -> {
                if (sort[0] == col) {
                    sort[1] = 1 - sort[1];
                } else {
                    sort[0] = col;
                    sort[1] = num ? 1 : 0;
                }
                dirty = true;
            };
            ops.add(hit);
        }
        y += LINE + 3;
        if (rows.isEmpty()) {
            y = text(y, 2, cw, f.isEmpty() ? L.tr("ticksleuth.screen.no_entries") : L.tr("ticksleuth.screen.no_hits", f), 0x808080);
        }
        int shownRows = 0;
        for (JsonObject r : rows) {
            if (++shownRows > 300) {
                y = text(y, 2, cw, L.tr("ticksleuth.screen.more_via_search"), 0x808080);
                break;
            }
            JsonArray cells = r.getAsJsonArray("c");
            int color = r.has("col") ? r.get("col").getAsInt() : 0xFFFFFF;
            int rowH = LINE + 1;
            Op hit = new Op(3, 0, y, avail, rowH);
            hit.tip = r.has("tip") ? s(r, "tip") : null;
            if (r.has("open")) {
                String t = s(r, "open");
                String a = s(r, "arg");
                hit.action = () -> open(t, a);
                hit.tip = (hit.tip != null ? hit.tip + "\n" : "") + L.tr("ticksleuth.screen.click_details");
            }
            ops.add(hit);
            for (int i : shown) {
                String cell = i < cells.size() ? cells.get(i).getAsString() : "";
                boolean num = cols.get(i).getAsJsonObject().get("num").getAsBoolean();
                String clipped = font.plainSubstrByWidth(cell, colW[i] - 4);
                if (clipped.length() < cell.length() && clipped.length() > 1) {
                    clipped = font.plainSubstrByWidth(cell, colW[i] - 4 - font.width("…")) + "…";
                }
                Op o = new Op(0, colX[i] + (num ? Math.max(2, colW[i] - 3 - font.width(clipped)) : 2), y + 1, colW[i], LINE);
                o.text = Component.literal(clipped).getVisualOrderText();
                o.color = argb(i == shown.get(0) || i == 1 ? color : (num ? 0xFFFFFF : 0xBBBBBB));
                ops.add(o);
            }
            y += rowH;
            if (r.has("b")) {
                if (buttonsBelow) {
                    y = buttons(r.getAsJsonArray("b"), 8, y, cw - 8);
                } else {
                    buttons(r.getAsJsonArray("b"), avail + 4, y - rowH - 1, btnW);
                    y += 3;
                }
            }
        }
        return y + 4;
    }

    private static boolean hasNumericSortKey(List<JsonObject> rows, int c) {
        for (JsonObject r : rows) {
            if (!r.has("s")) {
                return false;
            }
            try {
                Double.parseDouble(sortKey(r, c));
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return !rows.isEmpty();
    }

    private static String sortKey(JsonObject r, int c) {
        JsonArray a = r.has("s") ? r.getAsJsonArray("s") : r.getAsJsonArray("c");
        return c < a.size() ? a.get(c).getAsString() : "";
    }

    private static double number(String s) {
        try {
            return Double.parseDouble(s.replace(',', '.').replaceAll("[^0-9.eE+\\-]", ""));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ------------------------------------------------------------------ Diagramm

    private int graph(JsonObject b, int y) {
        JsonArray v = b.getAsJsonArray("v");
        int n = v.size();
        int gh = Math.max(40, Math.min(90, ch / 3));
        int gw = cw;
        if (n == 0) {
            return text(y, 0, cw, L.tr("ticksleuth.screen.no_data"), 0x808080);
        }
        int[] values = new int[n];
        int max = 1;
        for (int i = 0; i < n; i++) {
            values[i] = v.get(i).getAsInt();
            max = Math.max(max, values[i]);
        }
        double limit = b.get("limit").getAsDouble();
        boolean hib = b.get("hib").getAsBoolean();
        double warn = b.get("warn").getAsDouble();
        double bad = b.get("bad").getAsDouble();
        double scaleMax = Math.max(max, limit * 1.3);
        int[] bars = new int[gw];
        int[] colors = new int[gw];
        int[] idx = new int[gw];
        for (int px = 0; px < gw; px++) {
            int from = (int) ((long) px * n / gw);
            int to = Math.max(from + 1, (int) ((long) (px + 1) * n / gw));
            int val = hib ? Integer.MAX_VALUE : 0;
            for (int i = from; i < Math.min(n, to); i++) {
                val = hib ? Math.min(val, values[i]) : Math.max(val, values[i]); // schlechtesten Wert zeigen
            }
            if (val == Integer.MAX_VALUE) {
                val = 0;
            }
            bars[px] = (int) Math.round(Math.min(1.0, val / scaleMax) * (gh - 2));
            colors[px] = hib ? (val >= warn ? 0xFF55AA55 : val >= bad ? 0xFFBBAA33 : 0xFFCC4444)
                    : (val <= warn ? 0xFF55AA55 : val <= bad ? 0xFFBBAA33 : 0xFFCC4444);
            idx[px] = Math.min(n - 1, from);
        }
        Op g = new Op(4, 0, y, gw, gh);
        g.bars = bars;
        g.barColors = colors;
        g.values = values;
        g.unit = s(b, "unit");
        g.limitY = limit > 0 ? gh - 1 - (int) Math.round(Math.min(1.0, limit / scaleMax) * (gh - 2)) : -1;
        g.marks = idx; // Zuordnung Pixel → Index (für Tooltip)
        // Markierungen als Streifen unter dem Diagramm
        JsonArray m = b.getAsJsonArray("m");
        String[] tips = new String[gw];
        List<Op> strips = new ArrayList<>();
        for (JsonElement e : m) {
            JsonObject mk = e.getAsJsonObject();
            int i = mk.get("i").getAsInt();
            int w = mk.get("w").getAsInt();
            int x0 = (int) ((long) Math.max(0, i) * gw / n);
            int x1 = Math.max(x0 + 1, (int) ((long) Math.min(n, i + w) * gw / n));
            strips.add(fill(x0, y + gh + 1, x1 - x0, 3, argb(mk.get("c").getAsInt())));
            for (int px = x0; px < Math.min(gw, x1); px++) {
                tips[px] = tips[px] == null ? s(mk, "l") : tips[px] + "\n" + s(mk, "l");
            }
        }
        g.markTips = tips;
        ops.add(g);
        ops.addAll(strips);
        y += gh + 6;
        Op left = new Op(0, 0, y, 60, LINE);
        left.text = Component.literal(L.tr("ticksleuth.screen.minutes_ago", Math.max(1, n / 60))).getVisualOrderText();
        left.color = argb(0x808080);
        ops.add(left);
        String now = L.tr("ticksleuth.screen.now");
        Op right = new Op(0, gw - font.width(now), y, 40, LINE);
        right.text = Component.literal(now).getVisualOrderText();
        right.color = argb(0x808080);
        ops.add(right);
        return y + LINE + 2;
    }

    // ------------------------------------------------------------------ Einstellungen

    private int setting(JsonObject b, int y) {
        String scope = s(b, "scope");
        String key = s(b, "k");
        String type = s(b, "type");
        String value = s(b, "v");
        List<String[]> controls = new ArrayList<>(); // {Beschriftung, neuer Wert}
        String shown;
        switch (type) {
            case "bool" -> {
                boolean on = Boolean.parseBoolean(value);
                shown = L.tr(on ? "ticksleuth.on_cap" : "ticksleuth.off_cap");
                controls.add(new String[]{shown, String.valueOf(!on)});
            }
            case "enum" -> {
                JsonArray opts = b.getAsJsonArray("opts");
                JsonArray labels = b.getAsJsonArray("labels");
                int cur = 0;
                for (int i = 0; i < opts.size(); i++) {
                    if (opts.get(i).getAsString().equals(value)) {
                        cur = i;
                    }
                }
                shown = labels.get(cur).getAsString();
                controls.add(new String[]{"◀", opts.get((cur + opts.size() - 1) % opts.size()).getAsString()});
                controls.add(new String[]{shown, null});
                controls.add(new String[]{"▶", opts.get((cur + 1) % opts.size()).getAsString()});
            }
            default -> {
                double v = number(value);
                double step = b.get("step").getAsDouble();
                double min = b.get("min").getAsDouble();
                double max = b.get("max").getAsDouble();
                boolean isInt = type.equals("int");
                shown = isInt ? String.valueOf((long) v) : String.format(L.locale(), step < 1 ? "%.2f" : "%.1f", v);
                controls.add(new String[]{"−", fmt(Math.max(min, v - step), isInt)});
                controls.add(new String[]{shown, null});
                controls.add(new String[]{"+", fmt(Math.min(max, v + step), isInt)});
            }
        }
        int ctrlW = 0;
        for (String[] c : controls) {
            ctrlW += font.width(c[0]) + 14;
        }
        boolean below = cw - ctrlW < 90;
        int labelW = below ? cw : cw - ctrlW - 6;
        Op label = new Op(0, 0, y + 2, labelW, LINE);
        label.text = Component.literal(font.plainSubstrByWidth(s(b, "x"), labelW - 2)).getVisualOrderText();
        label.color = argb(0xFFFFFF);
        ops.add(label);
        if (b.has("help")) {
            Op hit = new Op(3, 0, y, labelW, BTN_H);
            hit.tip = s(b, "help");
            ops.add(hit);
        }
        int x = below ? 8 : cw - ctrlW;
        int by = below ? y + LINE + 1 : y;
        for (String[] c : controls) {
            int bw = font.width(c[0]) + 10;
            Op o = new Op(c[1] == null ? 0 : 2, x, c[1] == null ? by + 3 : by, bw, c[1] == null ? LINE : BTN_H);
            if (c[1] == null) {
                o.text = Component.literal(c[0]).getVisualOrderText();
                o.color = argb(0xFFFFAA);
                o.x = x + 5;
            } else {
                o.label = c[0];
                String nv = c[1];
                o.action = () -> changeSetting(scope, key, nv, b);
                if (type.equals("bool")) {
                    o.color = Boolean.parseBoolean(value) ? 0xFF2E6B2E : 0xFF6B2E2E;
                }
            }
            ops.add(o);
            x += bw + 4;
        }
        return (below ? by + BTN_H : y + BTN_H) + 3;
    }

    private static String fmt(double v, boolean isInt) {
        return isInt ? String.valueOf(Math.round(v)) : String.format(Locale.ROOT, "%.2f", v);
    }

    private void changeSetting(String scope, String key, String value, JsonObject block) {
        block.addProperty("v", value); // sofort anzeigen, der Server bestätigt beim nächsten Laden
        if (scope.equals("client")) {
            ClientViews.applyClientSetting(key, value);
            lastClientBuild = 0;
            if (key.equals("language")) {
                dirty = true; // Suchfeld-Hinweis, Kopfzeile und Server-Seiten in der neuen Sprache
                lastServerRequest = 0;
            }
        } else {
            GuiClient.setting(key, value);
            lastServerRequest = System.currentTimeMillis() - 4500;
        }
        dirty = true;
    }

    // ------------------------------------------------------------------ Problem

    private int problem(JsonObject b, int y) {
        int c = b.has("c") ? b.get("c").getAsInt() : 0xFFFFFF;
        y += 2;
        String head = "[" + s(b, "light") + "] " + (b.has("n") ? b.get("n").getAsInt() + ". " : "") + s(b, "title");
        y = text(y, 0, cw, head, c);
        int in = 8;
        y = text(y, in, cw - in, L.tr("ticksleuth.screen.what", s(b, "what")), 0xFFFFFF);
        if (b.has("who")) {
            y = text(y, in, cw - in, L.tr("ticksleuth.screen.who", s(b, "who")), 0xBBBBBB);
        }
        if (b.has("where")) {
            y = text(y, in, cw - in, L.tr("ticksleuth.screen.where", s(b, "where")), 0xBBBBBB);
        }
        JsonArray acts = b.getAsJsonArray("acts");
        if (!acts.isEmpty()) {
            y = text(y, in, cw - in, L.tr("ticksleuth.screen.todo"), 0xAAAAAA);
            for (JsonElement a : acts) {
                y = text(y, in + 6, cw - in - 6, "➜ " + a.getAsString(), 0xFFFF55);
            }
        }
        if (b.has("warn")) {
            y = text(y, in, cw - in, "⚠ " + s(b, "warn"), s(b, "warn").startsWith(L.tr("ticksleuth.removal.caution")) ? 0xFF5555 : 0xFFAA00);
        }
        y = text(y, in, cw - in, L.tr("ticksleuth.screen.confidence", s(b, "conf")) + (b.has("src") ? " · " + L.tr("ticksleuth.screen.source", s(b, "src")) : ""), 0x808080);
        if (b.has("b") && !b.getAsJsonArray("b").isEmpty()) {
            y = buttons(b.getAsJsonArray("b"), in, y + 1, cw - in);
        }
        return y + 4;
    }

    // ------------------------------------------------------------------ Discord-Feld und Vergleich

    private int secretBlock(JsonObject b, int y) {
        y = text(y, 0, cw, L.tr("ticksleuth.screen.secret_intro"), 0xAAAAAA);
        int fieldW = Math.max(60, Math.min(cw, 300));
        secretOp = new Op(5, 0, y + 1, fieldW, 12);
        ops.add(secretOp);
        y += 16;
        JsonArray btn = new JsonArray();
        JsonObject paste = new JsonObject();
        paste.addProperty("l", L.tr("ticksleuth.screen.paste"));
        btn.add(paste);
        JsonObject save = new JsonObject();
        save.addProperty("l", L.tr("ticksleuth.screen.save_test"));
        btn.add(save);
        int before = ops.size();
        y = buttons(btn, 0, y, cw);
        // eigene Aktionen (nicht über JSON, damit die Adresse nirgends hineingerät)
        for (int i = before; i < ops.size(); i++) {
            Op o = ops.get(i);
            if (L.tr("ticksleuth.screen.paste").equals(o.label)) {
                o.tip = L.tr("ticksleuth.screen.paste_tip");
                o.action = () -> {
                    String clip = minecraft != null ? minecraft.keyboardHandler.getClipboard() : "";
                    secret.setValue(clip == null ? "" : clip.trim());
                    setStatus(DiscordSecrets.isValid(secret.getValue()) ? L.tr("ticksleuth.screen.pasted", DiscordSecrets.mask(secret.getValue()))
                            : L.tr("ticksleuth.screen.no_webhook_in_clipboard"));
                };
            } else if (L.tr("ticksleuth.screen.save_test").equals(o.label)) {
                o.tip = L.tr("ticksleuth.screen.save_tip");
                o.action = () -> {
                    String url = secret.getValue().trim();
                    if (!DiscordSecrets.isValid(url)) {
                        setStatus(L.tr("ticksleuth.screen.invalid_webhook"));
                        return;
                    }
                    GuiClient.webhook(url);
                    secret.setValue("");
                    setStatus(L.tr("ticksleuth.screen.webhook_sent", DiscordSecrets.mask(url)));
                    lastServerRequest = System.currentTimeMillis() - 2000;
                };
            }
        }
        return y + 2;
    }

    private int compareSelection(int y) {
        y = text(y, 0, cw, L.tr("ticksleuth.screen.cmp_selection", cmpA != null ? cmpA : "–", cmpB != null ? cmpB : "–"), 0xFFFFAA);
        JsonArray btn = new JsonArray();
        if (cmpA != null && cmpB != null && !cmpA.equals(cmpB)) {
            JsonObject c = new JsonObject();
            c.addProperty("l", L.tr("ticksleuth.screen.compare"));
            c.addProperty("cmd", "ticksleuth compare " + cmpA + " " + cmpB);
            btn.add(c);
        }
        JsonObject auto = new JsonObject();
        auto.addProperty("l", L.tr("ticksleuth.screen.compare_auto"));
        auto.addProperty("cmd", "ticksleuth compare");
        auto.addProperty("tip", L.tr("ticksleuth.screen.compare_auto_tip"));
        btn.add(auto);
        return buttons(btn, 0, y + 1, cw) + 2;
    }

    // ------------------------------------------------------------------ Zeichnen

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        g.fill(0, 0, width, height, 0xF4101014); // ohne Unschärfe-Effekt: billig und verträglich mit Shader-/Render-Mods
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g, mouseX, mouseY, partialTick);
        if (dirty) {
            layout();
        }
        String tip = null;
        // Seitenleiste bzw. Umschalter
        if (compact) {
            String name = tabName(tab);
            g.fill(0, HEADER, width, HEADER + 14, 0xFF202028);
            g.drawCenteredString(font, "◀  " + name + "  ▶", width / 2, HEADER + 3, 0xFFFFFFFF);
        } else {
            g.fill(0, 0, sideW, height, 0xFF18181E);
            int y = HEADER + 4;
            for (int i = 0; i < TABS.length; i++) {
                boolean sel = i == tab;
                boolean hover = mouseX < sideW && mouseY >= y && mouseY < y + 13;
                if (sel || hover) {
                    g.fill(2, y, sideW - 2, y + 13, sel ? 0xFF2C4A5A : 0xFF2A2A32);
                }
                boolean grey = !admin && SERVER_ONLY.contains(TABS[i]);
                g.drawString(font, tabName(i), 7, y + 3, grey ? 0xFF707070 : sel ? 0xFF55FFFF : 0xFFE0E0E0, false);
                if (hover && grey) {
                    tip = L.tr("ticksleuth.screen.admin_only");
                }
                y += 14;
            }
        }
        // Kopfzeile
        g.drawString(font, "TickSleuth – " + tabName(tab), cx, 5, 0xFF55FFFF, false);
        String liveText = liveText();
        int closeX = width - 12;
        g.drawString(font, liveText, Math.max(cx + font.width("TickSleuth – " + tabName(tab)) + 8, closeX - 6 - font.width(liveText)), 5, 0xFFAAAAAA, false);
        boolean closeHover = mouseX >= closeX - 2 && mouseX < width && mouseY < 16;
        g.drawString(font, "×", closeX, 4, closeHover ? 0xFFFF5555 : 0xFFAAAAAA, false);
        // Suche (fest über dem Inhalt)
        search.visible = hasSearch;
        if (hasSearch) {
            search.setX(cx);
            search.setY(cy);
            search.setWidth(Math.min(160, cw));
            search.render(g, mouseX, mouseY, partialTick);
        }
        int top = cy + (hasSearch ? 16 : 0);
        // Inhalt (abgeschnitten, gescrollt)
        g.enableScissor(cx, top, cx + cw + 1, cy + ch);
        int sy = (int) Math.round(scroll);
        double mx = mouseX - cx;
        double my = mouseY - cy + sy;
        boolean inContent = mouseX >= cx && mouseX < cx + cw && mouseY >= top && mouseY < cy + ch;
        for (Op o : ops) {
            int ry = cy + o.y - sy;
            if (ry + o.h < top || ry > cy + ch) {
                continue;
            }
            int rx = cx + o.x;
            boolean hover = inContent && o.contains(mx, my);
            switch (o.kind) {
                case 0 -> g.drawString(font, o.text, rx, ry, o.color, false);
                case 1 -> g.fill(rx, ry, rx + o.w, ry + o.h, o.color);
                case 2 -> {
                    int bg = o.color != 0 ? o.color : 0xFF33333B;
                    g.fill(rx, ry, rx + o.w, ry + o.h, hover ? 0xFF4A4A58 : bg);
                    g.fill(rx, ry + o.h - 1, rx + o.w, ry + o.h, 0xFF15151A);
                    g.drawCenteredString(font, o.label, rx + o.w / 2, ry + 3, o.enabled ? 0xFFFFFFFF : 0xFF808080);
                    if (hover && o.tip != null) {
                        tip = o.tip;
                    }
                }
                case 3 -> {
                    if (hover) {
                        if (o.action != null) {
                            g.fill(rx, ry, rx + o.w, ry + o.h, 0x30FFFFFF);
                        }
                        if (o.tip != null) {
                            tip = o.tip;
                        }
                    }
                }
                case 4 -> {
                    g.fill(rx, ry, rx + o.w, ry + o.h, 0xFF15151A);
                    for (int px = 0; px < o.bars.length; px++) {
                        if (o.bars[px] > 0) {
                            g.fill(rx + px, ry + o.h - 1 - o.bars[px], rx + px + 1, ry + o.h - 1, o.barColors[px]);
                        }
                    }
                    if (o.limitY >= 0) {
                        for (int px = 0; px < o.w; px += 4) {
                            g.fill(rx + px, ry + o.limitY, rx + px + 2, ry + o.limitY + 1, 0xFFDDDDDD);
                        }
                    }
                    if (hover) {
                        int px = (int) (mx - o.x);
                        if (px >= 0 && px < o.marks.length) {
                            g.fill(rx + px, ry, rx + px + 1, ry + o.h, 0x80FFFFFF);
                            int i = o.marks[px];
                            int secondsAgo = o.values.length - 1 - i;
                            tip = o.values[i] + " " + o.unit + " " + L.tr("ticksleuth.screen.seconds_ago", secondsAgo) + (o.markTips[px] != null ? "\n" + o.markTips[px] : "");
                        }
                    }
                }
                case 5 -> {
                    secret.visible = true;
                    secret.setX(rx);
                    secret.setY(ry);
                    secret.setWidth(o.w);
                    secret.render(g, mouseX, mouseY, partialTick);
                }
                default -> {
                }
            }
        }
        if (secretOp == null) {
            secret.visible = false;
        } else {
            int ry = cy + secretOp.y - sy;
            secret.visible = ry >= top && ry + 12 <= cy + ch;
        }
        g.disableScissor();
        // Scrollbalken
        if (contentHeight > ch) {
            int barH = Math.max(12, ch * ch / contentHeight);
            int barY = cy + (int) ((ch - barH) * (scroll / Math.max(1, contentHeight - ch)));
            g.fill(cx + cw + 4, cy, cx + cw + 7, cy + ch, 0xFF202020);
            g.fill(cx + cw + 4, barY, cx + cw + 7, barY + barH, 0xFF707070);
        }
        // Statuszeile
        if (status != null && System.currentTimeMillis() < statusUntil) {
            int w = Math.min(width - cx - 4, font.width(status) + 8);
            g.fill(cx, height - 14, cx + w, height - 2, 0xE0303040);
            g.drawString(font, font.plainSubstrByWidth(status, w - 6), cx + 4, height - 12, 0xFFFFFFAA, false);
        }
        if (tip != null) {
            List<FormattedCharSequence> lines = new ArrayList<>();
            for (String part : tip.split("\n")) {
                lines.addAll(font.split(Component.literal(part), Math.min(260, Math.max(100, width / 2))));
            }
            g.renderTooltip(font, lines, mouseX, mouseY);
        }
    }

    private String liveText() {
        StringBuilder sb = new StringBuilder();
        var live = GuiClient.live();
        if (live != null && live.has("mspt")) {
            sb.append(String.format(L.locale(), "MSPT %.1f · TPS %.1f · ", live.get("mspt").getAsDouble(), live.get("tps").getAsDouble()));
        }
        sb.append("FPS ").append(minecraft != null ? minecraft.getFps() : 0);
        return sb.toString();
    }

    // ------------------------------------------------------------------ Eingaben

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != 0) {
            return super.mouseClicked(mouseX, mouseY, button);
        }
        if (mouseY < 16 && mouseX >= width - 14) {
            onClose();
            return true;
        }
        if (compact && mouseY >= HEADER && mouseY < HEADER + 14) {
            switchTab((tab + (mouseX < width / 2.0 ? TABS.length - 1 : 1)) % TABS.length, null);
            return true;
        }
        if (!compact && mouseX < sideW) {
            int i = (int) ((mouseY - HEADER - 4) / 14);
            if (i >= 0 && i < TABS.length) {
                switchTab(i, null);
                return true;
            }
        }
        if (super.mouseClicked(mouseX, mouseY, button)) { // Suche/Geheimfeld
            return true;
        }
        setFocused(null);
        int top = cy + (hasSearch ? 16 : 0);
        if (mouseX < cx || mouseX >= cx + cw || mouseY < top || mouseY >= cy + ch) {
            return false;
        }
        double mx = mouseX - cx;
        double my = mouseY - cy + scroll;
        // Knöpfe vor Klickbereichen (Zeilen-Knöpfe liegen über der Zeile)
        for (int pass = 0; pass < 2; pass++) {
            for (Op o : ops) {
                if (o.kind == (pass == 0 ? 2 : 3) && o.action != null && o.enabled && o.contains(mx, my)) {
                    o.action.run();
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (!compact && mouseX < sideW) {
            return false;
        }
        scroll = Math.max(0, Math.min(Math.max(0, contentHeight - ch), scroll - scrollY * 14));
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (getFocused() instanceof EditBox box && box.isFocused() && keyCode != GLFW.GLFW_KEY_ESCAPE) {
            return super.keyPressed(keyCode, scanCode, modifiers);
        }
        switch (keyCode) {
            case GLFW.GLFW_KEY_PAGE_DOWN -> scroll = Math.min(Math.max(0, contentHeight - ch), scroll + ch - 20);
            case GLFW.GLFW_KEY_PAGE_UP -> scroll = Math.max(0, scroll - ch + 20);
            case GLFW.GLFW_KEY_HOME -> scroll = 0;
            case GLFW.GLFW_KEY_END -> scroll = Math.max(0, contentHeight - ch);
            case GLFW.GLFW_KEY_DOWN -> switchTab((tab + 1) % TABS.length, null);
            case GLFW.GLFW_KEY_UP -> switchTab((tab + TABS.length - 1) % TABS.length, null);
            default -> {
                if (TickSleuthKeys.OPEN.matches(keyCode, scanCode)) {
                    onClose();
                    return true;
                }
                return super.keyPressed(keyCode, scanCode, modifiers);
            }
        }
        return true;
    }

    @Override
    public void removed() {
        if (secret != null) {
            secret.setValue(""); // nichts Geheimes im Speicher behalten
        }
        super.removed();
    }

    /** Für den UI-Test: aktuelle Inhaltshöhe. */
    int contentHeight() {
        return contentHeight;
    }
}
