# TickSleuth glossary (English ↔ German)

All player-facing texts live in `src/main/resources/assets/ticksleuth/lang/en_us.json` and `de_de.json`.
Use these terms consistently in both languages. English is the default and the fallback for every other game language.

## Style

- English: sentence case, short sentences, no exclamation marks. Percent without a space (`61%`).
- German: informal "du" (as in the rest of the mod), percent with a space (`61 %`), decimal comma (`1,5 ms`).
- Units are not translated: ms, µs, MSPT, TPS, FPS, GB, MB.
- Command words and arguments are English in both languages (`/ticksleuth mods caused`).
- Mod names, mod IDs, registry IDs, file names and setting names from other mods are never translated.
- Minecraft menu paths quote the exact Minecraft wording of that language (checked against Minecraft's own `en_us.json` / `de_de.json`).

## Terms

| English | German | Notes |
|---|---|---|
| lag | Lag | |
| lag spike | Lag-Spike | single very long tick (> 250 ms) |
| tick | Tick | server tick, 50 ms budget at 20 TPS |
| frame | Bild | client frame |
| tick time | Tick-Zeit | |
| server thread time | Server-Thread-Zeit | tick time + work/waiting between ticks |
| analysis | Analyse | profiling window after a detected lag or `/ticksleuth start` |
| manual analysis | manuelle Analyse | |
| client analysis | Client-Analyse | FPS analysis on the client |
| normal sample | Normal-Stichprobe | short quiet measurement used as the comparison baseline per mod |
| baseline | Basislinie | learned normal MSPT / FPS |
| warm-up | Aufwärmzeit | |
| report | Bericht | JSON/HTML file |
| health score | Gesundheitswert | 0–100 |
| rating | Bewertung | |
| rating (traffic light) | Ampel | UI label "Rating"; levels OK / Notable / Critical |
| OK / Notable / Critical | OK / Auffällig / Kritisch | rating levels |
| instances | Stück / Instanzen | "16 instances" for entities and block entities, not "pieces" |
| problem | Problem | |
| recommendation | Empfehlung | |
| main cause | Hauptursache | |
| most important note | Wichtigster Hinweis | when the top item has no time share |
| lag types | Lag-Arten | |
| server tick load | Server-Tick-Last | |
| dimensions without players | Dimensionen ohne Spieler | "empty dimensions" |
| world generation | Weltgenerierung | |
| chunk loading/saving | Chunk-Laden/-Speichern | |
| garbage collection | Garbage Collection | GC |
| client rendering | Client-Rendering | |
| caused | verursacht | time attributed to the topmost mod in the stack |
| own time | eigene Zeit | time in the mod's own methods |
| total time | Gesamtzeit | own + called code |
| instrumented | instrumentiert | [I], measured directly |
| sampled | gesampelt | [S], from stack samples |
| via mixin | über Mixin | |
| wrapped | umhüllt | pass-through mixin wrapper |
| not attributed | nicht zugeordnet | |
| confirmed / likely / suspected | gesichert / wahrscheinlich / Verdacht | confidence |
| inefficient | ineffizient | high cost per instance |
| too many | zu viel davon | normal cost per instance, but many |
| only in spikes | nur bei Spitzen | |
| expected | normal und erwartbar | performance mods |
| general load | allgemeine Last | |
| per instance | pro Instanz | |
| hotspot | Hotspot | |
| mob farm | Mob-Farm | |
| item pile | Item-Haufen | |
| villager crowd | Villager-Ansammlung | |
| hopper chain | Trichter-Kette | |
| forced chunks | erzwungen geladene Chunks | `/forceload` |
| permanently loaded chunks | dauerhaft geladene Chunks | |
| spawn chunks | Spawn-Chunks | |
| chunk ticket | Ticket | |
| wait reason | Wartegrund | |
| stack sampler | Stack-Sampler | |
| call tree | Aufrufbaum | |
| flame graph | Flamegraph | |
| overhead | Messaufwand | |
| self-test | Selbsttest | |
| mob diagnosis | Mob-Diagnose | `/ticksleuth mob` |
| highlight | hervorheben | |
| pathfinding | Pfadfindung | |
| workstation / job site | Arbeitsplatz / Arbeitsblock | villagers |
| render distance | Sichtweite | Minecraft term (en: Render Distance) |
| simulation distance | Simulationsweite | Minecraft term |
| entity distance | Objektweite | Minecraft term |
| graphics | Grafikmodus | |
| particles | Partikel | |
| shader pack | Shaderpaket | Iris/Oculus |
| window (TickSleuth window) | Fenster | F7 |
| HUD | HUD | F6 |
| webhook | Webhook | Discord |
| share | teilen | `/ticksleuth share` |
| admin | Admin | permission level, singleplayer owner |
| compare | Vergleich | `/ticksleuth compare` |
| export | Export | |
