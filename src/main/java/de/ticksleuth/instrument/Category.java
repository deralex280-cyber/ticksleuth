package de.ticksleuth.instrument;

/** Art der gemessenen Arbeit. */
public enum Category implements de.ticksleuth.i18n.Localized {
    ENTITY("ticksleuth.category.entity"),
    BLOCK_ENTITY("ticksleuth.category.block_entity"),
    BLOCK_RANDOM_TICK("ticksleuth.category.random_tick"),
    BLOCK_SCHEDULED_TICK("ticksleuth.category.scheduled_tick"),
    FLUID_TICK("ticksleuth.category.fluid_tick"),
    // Phase 9: Client-Rendering (nur in Client-Analysen, Werte pro Bild)
    BLOCK_ENTITY_RENDER("ticksleuth.category.block_entity_render"),
    ENTITY_RENDER("ticksleuth.category.entity_render"),
    PARTICLE("ticksleuth.category.particle");

    private final String key;

    Category(String key) {
        this.key = key;
    }

    /** @return Anzeigename in der aktuellen Sprache */
    public String displayName() {
        return de.ticksleuth.i18n.L.tr(key);
    }

    /** @return true für Render-Kategorien (Client) */
    public boolean render() {
        return this == BLOCK_ENTITY_RENDER || this == ENTITY_RENDER || this == PARTICLE;
    }

    @Override
    public String localized() {
        return displayName();
    }
}
