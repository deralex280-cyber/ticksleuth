package de.ticksleuth.i18n;

/**
 * Etwas mit einem Anzeigenamen in der aktuellen Sprache (Enums wie Lag-Art, Kategorie, Ampel). Als Argument von
 * {@link L#tr} oder {@link Txt} wird {@link #localized()} eingesetzt, nicht {@code toString()}.
 */
public interface Localized {
    String localized();
}
