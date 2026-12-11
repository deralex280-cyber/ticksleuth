# Changelog

## 1.0.1 – fairer blame

Fixes cases where TickSleuth blamed a mod for work that was not its own.

- Mixin wrappers: a mod that wraps a vanilla method (`@WrapOperation` / `@WrapMethod`) and runs the original code through its own helper or lambda is no longer blamed for that original code. The wrapped work now goes to vanilla or to the mod that really runs it. The wrapping mod is listed as "wrapped" and only counts for its own code.
- Garbage collection pauses: a single slow call that overlapped a GC pause (stop-the-world) no longer shows the pause as that mod's cost. The pause is subtracted from the maximum time of entities, block entities and world generation features. GC pauses still show up as their own lag type.
- World generation: if another mod's mixin runs or waits inside a feature or structure placement (for example, loading or waiting for a neighbouring chunk), that time now counts for that mod, not for the feature's mod. Libraries that the feature itself uses (feature types, structure processors) still count as the feature's work. Reports, the world generation table and `/ts worldgen` show it as "in other mod".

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
