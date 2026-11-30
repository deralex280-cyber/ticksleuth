# TickSleuth

**Automatic lag profiler for Minecraft 1.21.1 (NeoForge).** TickSleuth notices by itself when your game or server lags, works out what kind of lag it is and which mod, mob farm, chunk or setting causes it, and tells you in plain words what to do about it.

*Deutsche Version: [README.de.md](README.de.md)*

## What it does

- **Detects lags automatically.** A very light monitor watches MSPT, TPS, tick spikes, garbage collection and heap pressure (on the client also FPS and frame times). It learns what "normal" looks like for your world. When performance drops, it starts a detailed analysis for 30 seconds, writes a report and sends a short chat message to operators.
- **Names the kind of lag:** server tick load, lag spike, world generation while exploring, garbage collection / too little RAM, chunk loading and saving, dimensions without players, network, client rendering (FPS).
- **Finds the cause, per mod.** Every measured millisecond is attributed to a mod: entities, block entities, random and scheduled ticks, and a built-in stack sampler that also catches mod code running inside vanilla methods via mixins. TickSleuth distinguishes "this mod is inefficient" (expensive per instance) from "there is simply too much of it" (normal cost, but very many).
- **Explains vanilla lag in words.** Not "PathFinder#findPath", but "villager AI: 340 villagers at x y z keep searching for a workstation".
- **Shows where it happens.** Hotspots with dimension, coordinates and the nearest player: mob farms, item piles, villager crowds, hopper chains, machine networks, redstone clocks. Clickable coordinates for operators.
- **Explains dimensions and loaded chunks:** which dimensions tick without players, why, and who keeps chunks loaded (forceload, spawn chunks, chunk-loader mods).
- **World generation:** the most expensive features and structures per mod.
- **Client FPS:** costs of block entity renderers, entity renderers and particles per mod, shader pack and GPU share.
- **Mob diagnosis** (`/ts mob`): why a villager or mob is expensive – unreachable beds or workstations, paths that end before the target, mods slowing down the AI.
- **Recommendations you can actually use.** A setting is only suggested if it really exists – vanilla settings with the exact menu path, mod settings only if TickSleuth found the option in that mod's real config file. Otherwise it says so plainly.
- **Health score** (0–100) for the modpack, traffic-light rating per mod.
- **Reports:** JSON with all raw data plus a self-contained HTML page (works offline) with mod table, flame graph, tick/FPS history, hotspots and recommendations. Compare two reports (before/after), create an English report for a mod author.
- **In-game window (F7)** with tabs for overview, problems, mods, hotspots, mobs, dimensions, world generation, history, comparison, system and settings – plus an optional **HUD (F6)** with MSPT, TPS and FPS.
- **Optional Discord sharing** of reports via a webhook (off by default, admins only).

## Commands

`/ts` is a short form of `/ticksleuth` (if no other mod uses it). Operators (permission level 2, configurable) can use:

| Command | What it does |
|---|---|
| `/ts report` | Summary: health score, lag types, top problems, top mods, hotspots |
| `/ts status` | Live MSPT/TPS/GC, monitor mode and its cost |
| `/ts mods`, `/ts mod <modid>` | Cost per mod, details for one mod |
| `/ts hotspots`, `/ts dimensions`, `/ts chunks`, `/ts worldgen` | Where the load comes from |
| `/ts spikes` | Latest detected lags |
| `/ts system` | Detected hardware, Java, mods and settings with warnings |
| `/ts start [seconds]`, `/ts stop` | Start or stop an analysis by hand |
| `/ts mob`, `/ts mob at <x y z>` | Detailed mob/villager diagnosis |
| `/ts selftest [seconds]` | Measure TickSleuth's own overhead in your setup |
| `/ts export`, `/ts export mod <modid>` | HTML/JSON export, report for a mod author |
| `/ts compare [before after]` | Compare two reports |
| `/ts monitor [auto\|manual\|off\|pause <min>]` | Monitor mode (see below) |
| `/ts share …` | Discord sharing (setup, test, send) |

Every player, without operator rights:

| Command | What it does |
|---|---|
| `/ts language [auto\|en\|de]` | TickSleuth language for you, independent of the game language |
| `/ts client monitor [on\|off]` | FPS monitoring of your own client (needs TickSleuth on the client) |

## Does TickSleuth cost performance?

Very little – and you can switch it off.

- **Continuous monitor:** about **0.005 ms per tick** (0.01 % of the 50 ms tick budget), measured on a test server with 700 mobs. `/ts status` shows the current value on your server.
- **Client FPS monitoring:** about **0.0006 ms per frame**.
- **Detailed analysis** only runs for 30 seconds after a lag (or when you start it). Measured directly it pauses the server thread for about 0.5 % of the tick time or less; the A/B self-test showed 1.4 % (0.5–2.6 %) on a test server and 1–3 % in a 700-mod pack, within the normal load fluctuation. Run `/ts selftest` to measure it in your own setup.
- Don't want any of it? `/ts monitor manual` (measure only when you ask), `/ts monitor off` (TickSleuth stays completely idle – no listeners, no measuring, only the commands remain) or `/ts monitor pause 30`. Players can use `/ts client monitor off`.

## Languages

English and German. The server translates for every player in their own language, so players without TickSleuth on their client get messages in their language too. **Language independent of the game language: `/ts language en`** (or `de`, or `auto`). Reports and Discord messages use the config option `reports.language`; a report you export yourself uses your TickSleuth language.

## Privacy – what leaves your server

- **Nothing by default.** TickSleuth has no telemetry and makes no network connections on its own.
- **Discord sharing is optional and off by default.** Only if an admin sets up a Discord webhook (`/ts share setup`) and confirms once which data is sent, TickSleuth posts reports to that channel. Player names, user names, file paths and JVM arguments are removed by default; coordinates can be removed too. The webhook address is stored in `config/ticksleuth/discord.properties`, never shown to non-admins, never written to logs or reports.
- **Local files:** reports, baselines and settings are stored under `config/ticksleuth/`.
- **Stack sampling** (Java Flight Recorder or ThreadMXBean) only looks at the game's own threads and only during an analysis.

## Installation and compatibility

- Minecraft **1.21.1**, NeoForge **21.1.267 or newer**, Java 21. No other dependencies.
- Works on **dedicated servers and clients**. On a server, players can join with or without TickSleuth (vanilla clients work; the window and HUD need TickSleuth on the client). In singleplayer, install it on the client.
- Tested in a modpack with about 700 mods (including Sodium, Iris, C2ME, Create, Lithium, ModernFix and Sinytra Connector) and on a server with only TickSleuth. It does not depend on spark and works next to it.
- TickSleuth only measures – it never changes game logic.

## Configuration

`config/ticksleuth-common.toml` (server) and `config/ticksleuth-client.toml` (client), also editable in the in-game config screen and in the TickSleuth window. All values have sensible defaults: thresholds, analysis duration, sampling interval, chat notifications and cooldown, number of stored reports, excluded mods, report language, monitor mode, Discord options.

## How TickSleuth was made

TickSleuth was developed with an AI coding assistant (Claude by Anthropic): the code, the texts and the translations were largely written by the AI from my specifications. I designed the features, decided what goes in and tested every version myself – in a modpack with about 700 mods and on dedicated servers.

## Bug reports and questions

Please open an issue here on GitHub (https://github.com/deralex280-cyber/ticksleuth/issues) or write a comment on the CurseForge page. Attach the report from `config/ticksleuth/reports/` (or `/ts export`) and your `logs/latest.log` – the log contains your Minecraft name and folder paths, remove them if you like.

## Building from source

```
gradlew build
```

The mod JAR is written to `build/libs/ticksleuth-<version>.jar`.

## License

TickSleuth is licensed under the [Mozilla Public License 2.0](LICENSE).

This Source Code Form is subject to the terms of the Mozilla Public License, v. 2.0. If a copy of the MPL was not distributed with this file, You can obtain one at https://mozilla.org/MPL/2.0/.

Minecraft is a trademark of Mojang Synergies AB. TickSleuth is not an official Minecraft product and is not approved by or associated with Mojang or Microsoft.
