**TickSleuth notices by itself when your game or server lags, finds out what kind of lag it is and which mod, mob farm, chunk or setting causes it – and tells you in plain words what to do about it.** No setup, no commands needed: install it and play.

## What TickSleuth does

- **Detects lags automatically.** A very light monitor watches MSPT, TPS, tick spikes, garbage collection and heap pressure (on the client also FPS and frame times) and learns what "normal" looks like for your world. When performance drops, it analyses the lag for 30 seconds, writes a report and sends operators a short chat message like: *"Lag detected (MSPT 62 ms): Server tick load 85%. Main cause: Mob farm (minecraft:pig) (61%) at 120 64 -340. Reduce the number of mobs at this spot."*
- **Names the kind of lag:** server tick load, lag spike, world generation while exploring, garbage collection / too little RAM, chunk loading and saving, dimensions without players, network, client rendering (FPS).
- **Finds the cause per mod.** Entities, block entities, block ticks and a built-in stack sampler that also catches mod code running inside vanilla methods via mixins. It tells "this mod is inefficient" (expensive per instance) apart from "there is simply too much of it" (normal cost, but very many).
- **Explains vanilla lag in words**, for example "villager AI: villagers keep searching for a workstation they cannot reach" instead of method names.
- **Shows where it happens:** hotspots with dimension, coordinates and nearest player – mob farms, item piles, villager crowds, hopper chains, machine networks, redstone clocks. Operators can click to teleport.
- **Dimensions and loaded chunks:** which dimensions tick without players, why, and who keeps chunks loaded (forceload, spawn chunks, chunk-loader mods).
- **World generation:** the most expensive features and structures per mod.
- **Client FPS:** block entity renderers, entity renderers and particles per mod, shader pack and GPU share.
- **Mob diagnosis** (`/ts mob`): why a villager or mob is expensive – unreachable beds or workstations, paths that end before the target, mods slowing down the AI.
- **Recommendations you can actually use.** A setting is only suggested if it really exists: vanilla settings with the exact menu path, mod settings only if TickSleuth found the option in that mod's real config file. Otherwise it says so plainly.
- **Health score** (0–100), traffic-light rating per mod.
- **Reports:** JSON with all raw data and a self-contained HTML page that works offline (mod table, flame graph, tick/FPS history, hotspots, recommendations). Compare two reports before and after a change, or create an English report for a mod author.
- **In-game window (F7)** with overview, problems, mods, hotspots, mobs, dimensions, world generation, history, comparison, system and settings – plus an optional **HUD (F6)** with MSPT, TPS and FPS.

## Commands

Everything works without commands. `/ts` is the short form of `/ticksleuth`.

- For operators (permission level 2, configurable): `/ts report`, `/ts status`, `/ts mods`, `/ts mod <modid>`, `/ts hotspots`, `/ts dimensions`, `/ts chunks`, `/ts worldgen`, `/ts spikes`, `/ts system`, `/ts start [seconds]`, `/ts stop`, `/ts mob`, `/ts selftest`, `/ts export`, `/ts compare`, `/ts monitor`, `/ts share`.
- For every player: `/ts language [auto|en|de]` and `/ts client monitor [on|off]`.

## Does TickSleuth cost performance?

Very little – and you can switch it off.

- **Continuous monitor:** about **0.005 ms per tick** (0.01% of the 50 ms tick budget), measured on a test server with 700 mobs. `/ts status` shows the value on your own server.
- **Client FPS monitoring:** about **0.0006 ms per frame**.
- **Detailed analysis:** only for 30 seconds after a lag or when you start it. Measured directly it pauses the server thread for about 0.5% of the tick time or less; the A/B self-test showed 1.4% (0.5–2.6%) on a test server and 1–3% in a 700-mod pack, within the normal load fluctuation. `/ts selftest` measures it in your setup.
- **Don't want any of it?** `/ts monitor manual` (measure only when you ask), `/ts monitor off` (completely idle – no listeners, no measuring, only the commands remain) or `/ts monitor pause 30`. Players can use `/ts client monitor off`.

## Languages

English and German. The server translates for every player in their own language – players without TickSleuth on their client get messages in their language too. **Language independent of game language: `/ts language en`** (or `de`, or `auto`).

## Privacy – what data leaves your server

- **Nothing by default.** No telemetry, no network connections on its own.
- **Optional Discord sharing, off by default.** Only if an admin sets up a Discord webhook (`/ts share setup`) and confirms once which data is sent, TickSleuth posts reports to that channel. Player names, user names, file paths and JVM arguments are removed by default; coordinates can be removed as well. The webhook address is never shown to non-admins and never written to logs or reports.
- **Local files** (reports, baselines, settings) are stored in `config/ticksleuth/`.
- **Stack sampling** (Java Flight Recorder or ThreadMXBean) only looks at the game's own threads and only during an analysis.

## Compatibility

- Minecraft 1.21.1, NeoForge 21.1.267 or newer, Java 21. No dependencies.
- Dedicated servers and clients. Players can join a server with TickSleuth with or without the mod (vanilla clients work; window and HUD need TickSleuth on the client). In singleplayer, install it on the client.
- Tested in a modpack with about 700 mods (including Sodium, Iris, C2ME, Create, Lithium, ModernFix and Sinytra Connector). Independent from spark and works next to it.
- TickSleuth only measures – it never changes game logic.

## How TickSleuth was made

TickSleuth was developed with an AI coding assistant (Claude by Anthropic): the code, the texts and the translations were largely written by the AI from my specifications. I designed the features, decided what goes in and tested every version myself – in a modpack with about 700 mods and on dedicated servers. If something does not work as described, please tell me.

## Bug reports and questions

- **GitHub issues:** https://github.com/deralex280-cyber/ticksleuth/issues
- or a comment here on the CurseForge page.

Please attach the report from `config/ticksleuth/reports/` (or create one with `/ts export`) and your `logs/latest.log`. The log contains your Minecraft name and folder paths – remove them if you like.

## Source code and license

Source code: https://github.com/deralex280-cyber/ticksleuth – license MPL-2.0.

---

## Deutsch

**TickSleuth merkt selbst, wann dein Spiel oder Server laggt, erkennt, was für ein Lag es ist und welche Mod, Mob-Farm, welcher Chunk oder welche Einstellung ihn verursacht – und sagt dir in klaren Worten, was du dagegen tun kannst.** Keine Einrichtung, keine Befehle nötig: installieren und spielen.

- **Erkennt Lags automatisch** (MSPT, TPS, Tick-Spitzen, Garbage Collection, Heap, auf dem Client FPS) mit einer gelernten Normal-Basislinie, analysiert sie 30 Sekunden lang, speichert einen Bericht und meldet sich kurz im Chat bei Operatoren.
- **Benennt die Art des Lags** und **findet die Ursache pro Mod** – auch Mod-Code, der per Mixin in Vanilla-Methoden läuft – und unterscheidet „ineffizient“ von „zu viel davon gebaut“.
- **Zeigt, wo es passiert:** Hotspots mit Koordinaten (Mob-Farmen, Item-Haufen, Villager, Trichter, Maschinen, Redstone), Dimensionen und geladene Chunks, Weltgenerierung, Client-Renderer und Partikel, Mob-Diagnose (`/ts mob`).
- **Empfehlungen, die man umsetzen kann:** Einstellungen nur, wenn es sie wirklich gibt (Menüpfad bzw. Option aus der echten Config-Datei der Mod).
- **Berichte** als JSON und eigenständige HTML-Seite, Vergleich vorher/nachher, Bericht für Mod-Autoren, **Fenster (F7)** und **HUD (F6)**.
- **Leistung:** Dauer-Monitor etwa 0,005 ms pro Tick (0,01 %), FPS-Überwachung etwa 0,0006 ms pro Bild; die genaue Analyse läuft nur nach einem Lag. Abschaltbar mit `/ts monitor manual` bzw. `off` und `/ts client monitor off`.
- **Sprache unabhängig von der Spielsprache:** `/ts language de` (oder `en`, oder `auto`).
- **Datenschutz:** keine Telemetrie. Teilen über Discord nur, wenn ein Admin es einrichtet und bestätigt – standardmäßig anonymisiert.
- Minecraft 1.21.1, NeoForge 21.1.267 oder neuer, Java 21, Server und Client. Lizenz: MPL-2.0.
- **Mit KI-Unterstützung entwickelt:** Code, Texte und Übersetzungen hat größtenteils ein KI-Assistent (Claude von Anthropic) nach meinen Vorgaben geschrieben. Die Funktionen, die Entscheidungen und alle Tests (Modpack mit rund 700 Mods, Dedicated Server) kommen von mir.
- **Fehler melden und Fragen:** GitHub-Issues (https://github.com/deralex280-cyber/ticksleuth/issues) oder ein Kommentar hier auf der CurseForge-Seite – bitte den Bericht aus `config/ticksleuth/reports/` (oder `/ts export`) und `logs/latest.log` mitschicken.
- **Quellcode:** https://github.com/deralex280-cyber/ticksleuth (Lizenz MPL-2.0).
