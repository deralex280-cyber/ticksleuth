# Changelog

## 1.0.1 – fairer blame

Fixes cases where TickSleuth blamed a mod for work that was not its own.

- Mixin wrappers: a mod that wraps a vanilla method (`@WrapOperation` / `@WrapMethod`) and runs the original code through its own helper or lambda is no longer blamed for that original code. The wrapped work now goes to vanilla or to the mod that really runs it. The wrapping mod is listed as "wrapped" and only counts for its own code.
- Garbage collection pauses: a single slow call that overlapped a GC pause (stop-the-world) no longer shows the pause as that mod's cost. The pause is subtracted from the maximum time of entities, block entities and world generation features. GC pauses still show up as their own lag type.
- World generation: if another mod's mixin runs or waits inside a feature or structure placement (for example, loading or waiting for a neighbouring chunk), that time now counts for that mod, not for the feature's mod. Libraries that the feature itself uses (feature types, structure processors) still count as the feature's work. Reports, the world generation table and `/ts worldgen` show it as "in other mod".
- Bundled libraries: mods that ship another mod inside their JAR (Jar-in-Jar, for example a library like Ponder) no longer get that library's time. When several mods ship the same library, NeoForge loads only one copy, and its time used to go to whichever mod happened to ship that copy. The library is now listed as its own entry, for example "Ponder (bundled with Create)"; if several mods ship it, all of them are named. Sub-modules of the same mod (for example `c2me_opts_math` inside C2ME) still count for that mod. TickSleuth no longer suggests removing a bundled library, because it cannot be removed on its own.
- Most expensive methods: the method list of a mod now only counts time the mod spends in its own code. Wrappers and event dispatchers no longer show the time of everything they call.
- Loading phase after joining a world: the first minutes after joining (chunks, recipes, creative tabs, caches) often have ticks and frames of 50–300 ms. Analyses that start in this phase are now marked "loading phase – not rated": the values are shown, but there is no traffic light, no main cause and no health score, and only one automatic analysis runs per loading phase. The phase ends after 20 calm seconds (at the earliest after the warm-up time, at the latest after 5 minutes). It is not learned into the baseline and is not sent to Discord automatically. `/ts status` shows it, and the comparison warns about it.
- Config advice: "has no setting for this" was easy to read as "the config is broken". It now says "The config of X is fine – it just has no option for this problem". If a config hides more options behind a switch (for example `enabledExtendedConfigs: false`), TickSleuth names that switch.
- Shorter chat lines: mod lists are no longer cut in the middle of a name ("Create: The Factory Must G…"). Long lists end with "+N more", long sentences end at the end of a sentence or word.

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
