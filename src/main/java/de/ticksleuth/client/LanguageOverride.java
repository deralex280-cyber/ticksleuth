package de.ticksleuth.client;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.i18n.L;
import de.ticksleuth.i18n.Lang;
import net.minecraft.locale.Language;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.util.FormattedCharSequence;

import java.util.Map;

/**
 * Phase 10, Teil B: Minecraft übersetzt TickSleuth-Schlüssel (Tastennamen, NeoForge-Einstellungsbildschirm mit Tooltips) selbst –
 * immer in die Spielsprache. Weicht die TickSleuth-Sprache davon ab (eigene Wahl, oder Spielsprache ohne eigene Datei wie de_at),
 * legt diese Klasse eine dünne Hülle um Minecrafts {@link Language}: nur Schlüssel von TickSleuth ("ticksleuth.…",
 * "key.ticksleuth.…", "key.categories.ticksleuth") kommen aus der gewählten Sprache, alles andere unverändert von Minecraft.
 * <p>
 * Kein Mixin: {@link Language#inject} ist die öffentliche Schnittstelle, über die Minecraft selbst die Sprache setzt. Nach jedem
 * Neuladen der Ressourcen setzt Minecraft eine neue Sprache ein – {@link #update} legt die Hülle beim nächsten Tick wieder darum.
 */
final class LanguageOverride {

    /** Schutz gegen ein Wettrennen mit einer anderen Mod, die ebenfalls ständig eine Hülle einsetzt. */
    private static final int MAX_WRAPS_PER_MINUTE = 20;

    private static long windowStart;
    private static int wrapsInWindow;
    private static boolean gaveUp;

    private LanguageOverride() {
    }

    /** Render-Thread, jeder Client-Tick. */
    static void update(Lang lang, String gameCode) {
        if (gaveUp) {
            return;
        }
        Language current = Language.getInstance();
        boolean needed = !lang.code().equals(gameCode);
        if (current instanceof Wrapper w) {
            if (!needed) {
                Language.inject(w.delegate);
            } else if (w.lang != lang) {
                Language.inject(new Wrapper(w.delegate, lang)); // neue Instanz → Minecraft übersetzt zwischengespeicherte Texte neu
            }
            return;
        }
        if (!needed || current == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - windowStart > 60_000) {
            windowStart = now;
            wrapsInWindow = 0;
        }
        if (++wrapsInWindow > MAX_WRAPS_PER_MINUTE) {
            gaveUp = true;
            TickSleuth.LOGGER.warn("[TickSleuth] Another mod keeps replacing the game language – key names and the config screen "
                    + "stay in the game language; TickSleuth's own window, HUD and chat use the chosen language.");
            return;
        }
        Language.inject(new Wrapper(current, lang));
    }

    private static boolean ours(String key) {
        return key.startsWith("ticksleuth.") || key.startsWith("key.ticksleuth.") || key.equals("key.categories.ticksleuth");
    }

    /** Hülle um Minecrafts Sprache: TickSleuth-Schlüssel aus der gewählten Sprache, alles andere unverändert. */
    private static final class Wrapper extends Language {
        final Language delegate;
        final Lang lang;
        final Map<String, String> table;

        Wrapper(Language delegate, Lang lang) {
            this.delegate = delegate;
            this.lang = lang;
            this.table = L.rawTable(lang);
        }

        @Override
        public String getOrDefault(String key, String defaultValue) {
            if (ours(key)) {
                String v = table.get(key);
                if (v != null) {
                    return v;
                }
            }
            return delegate.getOrDefault(key, defaultValue);
        }

        @Override
        public boolean has(String id) {
            return (ours(id) && table.containsKey(id)) || delegate.has(id);
        }

        @Override
        public boolean isDefaultRightToLeft() {
            return delegate.isDefaultRightToLeft();
        }

        @Override
        public FormattedCharSequence getVisualOrder(FormattedText text) {
            return delegate.getVisualOrder(text);
        }

        @Override
        public Map<String, String> getLanguageData() {
            return delegate.getLanguageData();
        }

        @Override
        public Component getComponent(String key) {
            return ours(key) ? null : delegate.getComponent(key);
        }
    }
}
