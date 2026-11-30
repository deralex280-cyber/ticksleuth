package de.ticksleuth.monitor;

/**
 * Art eines erkannten Lags. Der Detektor legt beim Ende des Fensters eine vorläufige Art fest;
 * die Bewertung (Phase 7, {@code analysis/Assessor}) bestimmt alle beteiligten Arten mit Anteil
 * und übernimmt die größte als Hauptart.
 */
public enum LagType implements de.ticksleuth.i18n.Localized {
    SERVER_TICK("ticksleuth.lagtype.server_tick"),
    SPIKE("ticksleuth.lagtype.spike"),
    GC("ticksleuth.lagtype.gc"),
    OUTSIDE_TICK("ticksleuth.lagtype.outside_tick"),
    WORLDGEN("ticksleuth.lagtype.worldgen"),
    CHUNK_IO("ticksleuth.lagtype.chunk_io"),
    NETWORK("ticksleuth.lagtype.network"),
    EMPTY_DIMENSIONS("ticksleuth.lagtype.empty_dimensions"),
    CLIENT_RENDER("ticksleuth.lagtype.client_render");

    private final String key;

    LagType(String key) {
        this.key = key;
    }

    /** @return Anzeigename in der aktuellen Sprache */
    public String displayName() {
        return de.ticksleuth.i18n.L.tr(key);
    }

    /** @return kurze Erklärung in der aktuellen Sprache */
    public String description() {
        return de.ticksleuth.i18n.L.tr(key + ".desc");
    }

    @Override
    public String localized() {
        return displayName();
    }
}
