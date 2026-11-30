# Changelog

## 1.0.0 – first public release

TickSleuth – automatic lag profiler for Minecraft 1.21.1 (NeoForge 21.1.267 or newer).

- Automatic lag detection: MSPT, TPS, tick spikes, garbage collection, heap pressure and client FPS, with a learned baseline per world and server.
- Automatic 30-second analysis after a lag, with report (JSON + self-contained HTML) and a short chat message to operators.
- Lag types: server tick load, lag spike, world generation, garbage collection / RAM, chunk loading and saving, dimensions without players, network, client rendering.
- Cost per mod: entities, block entities, random/scheduled ticks and a built-in stack sampler (Java Flight Recorder, fallback ThreadMXBean) that also attributes mixins; vanilla load explained as understandable subsystems.
- Hotspots with coordinates (mob farms, item piles, villager crowds, hopper chains, machine networks, redstone clocks), dimensions and chunk tickets, world generation features and structures, client renderers and particles.
- Mob diagnosis (`/ts mob`) for villagers and other mobs.
- Recommendations that only name settings which really exist (vanilla menu paths, options found in the mod's own config files).
- Health score, traffic-light rating per mod, report comparison, English report for mod authors.
- In-game window (F7) and HUD (F6).
- English and German, per player; TickSleuth language independent of the game language (`/ts language`).
- Monitor modes `auto`, `manual`, `off` and `pause` (`/ts monitor`), FPS monitoring per player (`/ts client monitor`); `/ts status` shows the cost of the continuous monitor.
- Optional Discord sharing via webhook (off by default, admins only, one-time consent, anonymized by default).
- Self-test for TickSleuth's own overhead (`/ts selftest`).
