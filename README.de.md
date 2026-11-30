# TickSleuth

**Automatischer Lag-Profiler für Minecraft 1.21.1 (NeoForge).** TickSleuth merkt selbst, wann dein Spiel oder Server laggt, erkennt, was für ein Lag es ist und welche Mod, Mob-Farm, welcher Chunk oder welche Einstellung ihn verursacht – und sagt dir in klaren Worten, was du dagegen tun kannst.

*English version: [README.md](README.md)*

## Was TickSleuth kann

- **Erkennt Lags automatisch.** Ein sehr leichter Monitor beobachtet MSPT, TPS, Tick-Spitzen, Garbage Collection und Heap-Druck (auf dem Client auch FPS und Bildzeiten). Er lernt, wie „normal“ in deiner Welt aussieht. Wird es schlechter, startet er für 30 Sekunden eine genaue Analyse, schreibt einen Bericht und schickt Operatoren eine kurze Chat-Meldung.
- **Benennt die Art des Lags:** Server-Tick-Last, Lag-Spike, Weltgenerierung beim Erkunden, Garbage Collection / zu wenig RAM, Chunk-Laden und -Speichern, Dimensionen ohne Spieler, Netzwerk, Client-Rendering (FPS).
- **Findet die Ursache pro Mod.** Jede gemessene Millisekunde wird einer Mod zugeordnet: Entities, Block Entities, Random- und Scheduled-Ticks sowie ein eigener Stack-Sampler, der auch Mod-Code findet, der per Mixin in Vanilla-Methoden läuft. TickSleuth unterscheidet „Mod ist ineffizient“ (teuer pro Instanz) von „zu viel davon gebaut“ (normale Kosten, aber sehr viele).
- **Erklärt Vanilla-Lags in Worten.** Nicht „PathFinder#findPath“, sondern „Villager-KI: 340 Villager bei x y z suchen ständig ihren Arbeitsplatz“.
- **Zeigt, wo es passiert.** Hotspots mit Dimension, Koordinaten und nächstem Spieler: Mob-Farmen, Item-Haufen, Villager-Ansammlungen, Trichter-Ketten, Maschinen-Netze, Redstone-Uhren. Anklickbare Koordinaten für Operatoren.
- **Erklärt Dimensionen und geladene Chunks:** welche Dimensionen ohne Spieler ticken, warum, und wer Chunks geladen hält (Forceload, Spawn-Chunks, Chunk-Loader-Mods).
- **Weltgenerierung:** die teuersten Features und Strukturen pro Mod.
- **Client-FPS:** Kosten von Block-Entity-Renderern, Entity-Renderern und Partikeln pro Mod, Anteil von Shaderpack und Grafikkarte.
- **Mob-Diagnose** (`/ts mob`): warum ein Villager oder Mob teuer ist – unerreichbare Betten oder Arbeitsplätze, Wege, die vor dem Ziel enden, Mods, die die KI verlangsamen.
- **Empfehlungen, die man wirklich umsetzen kann.** Eine Einstellung wird nur empfohlen, wenn es sie gibt – Vanilla-Einstellungen mit genauem Menüpfad, Mod-Einstellungen nur, wenn TickSleuth die Option in der echten Config-Datei der Mod gefunden hat. Sonst sagt es das klar.
- **Gesundheitswert** (0–100) für das Modpack, Ampel pro Mod.
- **Berichte:** JSON mit allen Rohdaten plus eine eigenständige HTML-Seite (funktioniert offline) mit Mod-Tabelle, Flamegraph, Tick-/FPS-Verlauf, Hotspots und Empfehlungen. Vergleich zweier Berichte (vorher/nachher), englischer Bericht für Mod-Autoren.
- **Fenster im Spiel (F7)** mit Tabs für Übersicht, Probleme, Mods, Hotspots, Mobs, Dimensionen, Weltgenerierung, Verlauf, Vergleich, System und Einstellungen – dazu ein optionales **HUD (F6)** mit MSPT, TPS und FPS.
- **Optionales Teilen über Discord** per Webhook (standardmäßig aus, nur für Admins).

## Befehle

`/ts` ist die Kurzform von `/ticksleuth` (wenn keine andere Mod sie belegt). Operatoren (Berechtigungsstufe 2, einstellbar) können nutzen:

| Befehl | Was er tut |
|---|---|
| `/ts report` | Zusammenfassung: Gesundheitswert, Lag-Arten, wichtigste Probleme, teuerste Mods, Hotspots |
| `/ts status` | Live-MSPT/TPS/GC, Monitor-Modus und seine Kosten |
| `/ts mods`, `/ts mod <modid>` | Kosten pro Mod, Details zu einer Mod |
| `/ts hotspots`, `/ts dimensions`, `/ts chunks`, `/ts worldgen` | Woher die Last kommt |
| `/ts spikes` | Zuletzt erkannte Lags |
| `/ts system` | Erkannte Hardware, Java, Mods und Einstellungen mit Warnungen |
| `/ts start [Sekunden]`, `/ts stop` | Analyse von Hand starten oder beenden |
| `/ts mob`, `/ts mob at <x y z>` | Genaue Mob-/Villager-Diagnose |
| `/ts selftest [Sekunden]` | Messaufwand von TickSleuth in deiner Umgebung messen |
| `/ts export`, `/ts export mod <modid>` | HTML/JSON-Export, Bericht für einen Mod-Autor |
| `/ts compare [vorher nachher]` | Zwei Berichte vergleichen |
| `/ts monitor [auto\|manual\|off\|pause <min>]` | Monitor-Modus (siehe unten) |
| `/ts share …` | Teilen über Discord (einrichten, testen, senden) |

Jeder Spieler, ohne Operator-Rechte:

| Befehl | Was er tut |
|---|---|
| `/ts language [auto\|en\|de]` | TickSleuth-Sprache für dich, unabhängig von der Spielsprache |
| `/ts client monitor [on\|off]` | FPS-Überwachung deines eigenen Clients (braucht TickSleuth auf dem Client) |

## Kostet TickSleuth Leistung?

Sehr wenig – und man kann es abschalten.

- **Dauer-Monitor:** etwa **0,005 ms pro Tick** (0,01 % des 50-ms-Tick-Budgets), gemessen auf einem Testserver mit 700 Mobs. `/ts status` zeigt den aktuellen Wert auf deinem Server.
- **FPS-Überwachung des Clients:** etwa **0,0006 ms pro Bild**.
- **Genaue Analyse** läuft nur 30 Sekunden nach einem Lag (oder wenn du sie startest). Direkt gemessen hält sie den Server-Thread für etwa 0,5 % der Tick-Zeit oder weniger an; der A/B-Selbsttest ergab 1,4 % (0,5–2,6 %) auf einem Testserver und 1–3 % in einem Modpack mit 700 Mods, im Rahmen der normalen Lastschwankung. Mit `/ts selftest` misst du es in deiner eigenen Umgebung.
- Willst du nichts davon? `/ts monitor manual` (nur messen, wenn du willst), `/ts monitor off` (TickSleuth bleibt komplett ruhig – keine Listener, keine Messung, nur die Befehle bleiben) oder `/ts monitor pause 30`. Spieler können `/ts client monitor off` nutzen.

## Sprachen

Englisch und Deutsch. Der Server übersetzt für jeden Spieler in dessen Sprache, auch Spieler ohne TickSleuth auf dem Client bekommen Meldungen in ihrer Sprache. **Sprache unabhängig von der Spielsprache: `/ts language de`** (oder `en`, oder `auto`). Berichte und Discord-Nachrichten richten sich nach der Config-Option `reports.language`; einen Bericht, den du selbst exportierst, bekommst du in deiner TickSleuth-Sprache.

## Datenschutz – was deinen Server verlässt

- **Standardmäßig nichts.** TickSleuth hat keine Telemetrie und baut von sich aus keine Netzwerkverbindungen auf.
- **Teilen über Discord ist optional und standardmäßig aus.** Nur wenn ein Admin einen Discord-Webhook einrichtet (`/ts share setup`) und einmal bestätigt, welche Daten gesendet werden, schickt TickSleuth Berichte in diesen Kanal. Spielernamen, Benutzernamen, Dateipfade und JVM-Argumente werden standardmäßig entfernt; Koordinaten lassen sich auch entfernen. Die Webhook-Adresse steht in `config/ticksleuth/discord.properties`, wird Nicht-Admins nie gezeigt und nie in Logs oder Berichte geschrieben.
- **Lokale Dateien:** Berichte, Basislinien und Einstellungen liegen unter `config/ticksleuth/`.
- **Stack-Sampling** (Java Flight Recorder oder ThreadMXBean) betrachtet nur die Threads des Spiels selbst und nur während einer Analyse.

## Installation und Kompatibilität

- Minecraft **1.21.1**, NeoForge **21.1.267 oder neuer**, Java 21. Keine weiteren Abhängigkeiten.
- Läuft auf **Dedicated Servern und Clients**. Auf einem Server können Spieler mit oder ohne TickSleuth beitreten (Vanilla-Clients funktionieren; Fenster und HUD brauchen TickSleuth auf dem Client). Im Einzelspieler auf dem Client installieren.
- Getestet in einem Modpack mit rund 700 Mods (u. a. Sodium, Iris, C2ME, Create, Lithium, ModernFix und Sinytra Connector) und auf einem Server nur mit TickSleuth. Unabhängig von spark und läuft auch daneben.
- TickSleuth misst nur – es verändert nie die Spiellogik.

## Einstellungen

`config/ticksleuth-common.toml` (Server) und `config/ticksleuth-client.toml` (Client), auch im Einstellungsbildschirm und im TickSleuth-Fenster änderbar. Alle Werte haben sinnvolle Standardwerte: Schwellwerte, Analysedauer, Sampling-Intervall, Chat-Meldungen und Abklingzeit, Anzahl gespeicherter Berichte, ausgeschlossene Mods, Berichtssprache, Monitor-Modus, Discord-Optionen.

## Mit KI-Unterstützung entwickelt

TickSleuth wurde mit einem KI-Programmierassistenten (Claude von Anthropic) entwickelt: Code, Texte und Übersetzungen hat größtenteils die KI nach meinen Vorgaben geschrieben. Die Funktionen, die Entscheidungen und alle Tests (Modpack mit rund 700 Mods, Dedicated Server) kommen von mir.

## Fehler melden und Fragen

Bitte ein Issue hier auf GitHub eröffnen (https://github.com/deralex280-cyber/ticksleuth/issues) oder einen Kommentar auf der CurseForge-Seite schreiben. Den Bericht aus `config/ticksleuth/reports/` (oder `/ts export`) und `logs/latest.log` mitschicken – das Log enthält deinen Minecraft-Namen und Ordnerpfade, die kannst du entfernen.

## Aus dem Quellcode bauen

```
gradlew build
```

Die Mod-JAR liegt danach unter `build/libs/ticksleuth-<version>.jar`.

## Lizenz

TickSleuth steht unter der [Mozilla Public License 2.0](LICENSE).

This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.

Minecraft ist eine Marke von Mojang Synergies AB. TickSleuth ist kein offizielles Minecraft-Produkt und weder von Mojang noch von Microsoft genehmigt oder mit ihnen verbunden.
