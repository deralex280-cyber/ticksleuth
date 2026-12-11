package de.ticksleuth.environment;

import de.ticksleuth.TickSleuth;
import de.ticksleuth.attribution.ModKey;
import de.ticksleuth.attribution.ModResolver;
import de.ticksleuth.instrument.ProfileData;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.Ticket;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.SortedArraySet;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Erstellt eine {@link WorldScan} – <b>nur auf dem Server-Thread aufrufen</b> (liest Ticket- und
 * Chunk-Tabellen, die nur dort konsistent sind). Liest ausschließlich, verändert nichts.
 * <p>
 * Ticket-Level (1.21.1): 31 = Entities ticken, 32 = Blöcke ticken, 33 = voll geladen, darüber nur
 * teilweise (Weltgenerierung). Ein Ticket mit Level L lässt Chunks im Radius 32 − L ticken und im
 * Radius 33 − L geladen sein.
 * <p>
 * Zuordnung der Quelle: Vanilla-Typen (player, forced, start, portal …) fest; NeoForge-Mod-Tickets
 * ({@code neoforge:block}/{@code neoforge:entity}) über die Controller-ID des Besitzers (z. B.
 * "ftbchunks:…" → FTB Chunks); sonstige Ticket-Typen über den Namensraum im Namen oder die Klasse
 * ihres Comparators (die Lambda liegt in der Mod, die den Typ angelegt hat).
 */
public final class WorldScanner {

    private static final int BLOCK_TICKING_LEVEL = 32;
    private static final int FULL_LEVEL = 33;
    private static final int MAX_EXAMPLES = 5;
    private static final int MAX_ENTITIES = 50;

    // NeoForge ForcedChunkManager$TicketOwner (paketprivat): id + owner, einmalig lesbar gemacht
    private static final Field OWNER_ID;
    private static final Field OWNER_OBJ;

    static {
        Field id = null;
        Field owner = null;
        try {
            Class<?> c = Class.forName("net.neoforged.neoforge.common.world.chunk.ForcedChunkManager$TicketOwner");
            id = c.getDeclaredField("id");
            id.setAccessible(true);
            owner = c.getDeclaredField("owner");
            owner.setAccessible(true);
        } catch (Throwable t) {
            TickSleuth.LOGGER.warn("[TickSleuth] NeoForge ticket owner not readable ({}) – mod tickets without controller ID.", t.toString());
        }
        OWNER_ID = id;
        OWNER_OBJ = owner;
    }

    private WorldScanner() {
    }

    /** Zwischenstand einer Quelle während des Scans. */
    private static final class Acc {
        final String key;
        final de.ticksleuth.i18n.Txt label;
        final WorldScan.SourceKind kind;
        final ModKey mod;
        int tickets;
        int bestLevel = Integer.MAX_VALUE;
        final LongOpenHashSet ticking = new LongOpenHashSet();
        final LongOpenHashSet loaded = new LongOpenHashSet();
        final List<String> examples = new ArrayList<>();

        Acc(String key, de.ticksleuth.i18n.Txt label, WorldScan.SourceKind kind, ModKey mod) {
            this.key = key;
            this.label = label;
            this.kind = kind;
            this.mod = mod;
        }
    }

    /**
     * @param data Analysefenster (für teure Einzel-Entities) oder null
     */
    public static WorldScan scan(MinecraftServer server, ProfileData data) {
        List<WorldScan.Dimension> dims = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            try {
                dims.add(scanLevel(level));
            } catch (Throwable t) {
                TickSleuth.LOGGER.debug("[TickSleuth] Cannot evaluate dimension {}", level.dimension().location(), t);
            }
        }
        List<WorldScan.EntityInfo> entities = data != null ? describeEntities(data) : List.of();
        long dayEnd = -1;
        try {
            dayEnd = server.overworld().getDayTime();
        } catch (RuntimeException ignored) {
            // ohne Overworld keine Spielzeit
        }
        return new WorldScan(System.currentTimeMillis(), List.copyOf(dims), entities, data != null ? data.dayTimeStart : -1, dayEnd);
    }

    private static WorldScan.Dimension scanLevel(ServerLevel level) {
        List<WorldScan.PlayerPos> players = new ArrayList<>();
        for (ServerPlayer p : level.players()) {
            players.add(new WorldScan.PlayerPos(p.getGameProfile().getName(), p.getX(), p.getY(), p.getZ()));
        }
        int ticking = 0;
        for (ChunkHolder holder : level.getChunkSource().chunkMap.getChunks()) {
            if (holder.getTickingChunk() != null) {
                ticking++;
            }
        }
        int entities = 0;
        for (Entity ignored : level.getAllEntities()) {
            entities++;
        }
        int spawnRadius = level.dimension() == Level.OVERWORLD
                ? level.getGameRules().getInt(GameRules.RULE_SPAWN_CHUNK_RADIUS) : -1;

        Map<String, Acc> sources = new LinkedHashMap<>();
        var tickets = level.getChunkSource().chunkMap.getDistanceManager().tickets;
        for (Long2ObjectMap.Entry<SortedArraySet<Ticket<?>>> e : tickets.long2ObjectEntrySet()) {
            long pos = e.getLongKey();
            for (Ticket<?> t : e.getValue()) {
                Acc acc = sourceFor(t, sources);
                acc.tickets++;
                int lvl = t.getTicketLevel();
                acc.bestLevel = Math.min(acc.bestLevel, lvl);
                addArea(acc.ticking, pos, BLOCK_TICKING_LEVEL - lvl);
                addArea(acc.loaded, pos, FULL_LEVEL - lvl);
                if (acc.examples.size() < MAX_EXAMPLES && acc.kind != WorldScan.SourceKind.PLAYER) {
                    acc.examples.add(example(pos, t));
                }
            }
        }
        List<WorldScan.TicketSource> out = new ArrayList<>();
        for (Acc a : sources.values()) {
            long[] tick = a.ticking.toLongArray();
            Arrays.sort(tick);
            out.add(new WorldScan.TicketSource(a.key, a.label, a.kind, a.mod, a.tickets,
                    a.bestLevel == Integer.MAX_VALUE ? -1 : a.bestLevel, tick, a.loaded.size(), List.copyOf(a.examples)));
        }
        out.sort(Comparator.comparingInt((WorldScan.TicketSource s) -> -s.tickingChunks().length));
        return new WorldScan.Dimension(level.dimension().location().toString(), List.copyOf(players),
                level.getChunkSource().getLoadedChunksCount(), ticking, entities, level.blockEntityTickers.size(),
                level.getForcedChunks().size(), spawnRadius, List.copyOf(out));
    }

    /** Fügt alle Chunks im quadratischen Radius r um pos hinzu (r < 0: keine). */
    private static void addArea(LongOpenHashSet set, long pos, int r) {
        if (r < 0) {
            return;
        }
        int cx = ChunkPos.getX(pos);
        int cz = ChunkPos.getZ(pos);
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                set.add(ChunkPos.asLong(cx + dx, cz + dz));
            }
        }
    }

    private static Acc sourceFor(Ticket<?> t, Map<String, Acc> sources) {
        TicketType<?> type = t.getType();
        String name = type.toString();
        String key;
        de.ticksleuth.i18n.Txt label;
        WorldScan.SourceKind kind;
        ModKey mod;
        if (type == TicketType.PLAYER) {
            key = "player"; label = de.ticksleuth.i18n.Txt.of("ticksleuth.source.player"); kind = WorldScan.SourceKind.PLAYER; mod = ModKey.MINECRAFT;
        } else if (type == TicketType.FORCED) {
            key = "forced"; label = de.ticksleuth.i18n.Txt.of("ticksleuth.source.forced"); kind = WorldScan.SourceKind.FORCED; mod = ModKey.MINECRAFT;
        } else if (type == TicketType.START) {
            key = "start"; label = de.ticksleuth.i18n.Txt.of("ticksleuth.source.spawn"); kind = WorldScan.SourceKind.SPAWN; mod = ModKey.MINECRAFT;
        } else if (type == TicketType.PORTAL) {
            key = "portal"; label = de.ticksleuth.i18n.Txt.of("ticksleuth.source.portal"); kind = WorldScan.SourceKind.PORTAL; mod = ModKey.MINECRAFT;
        } else if (name.startsWith("neoforge:")) {
            String controller = controllerId(t.key);
            key = name + "|" + controller;
            mod = controller.contains(":") ? ModResolver.byNamespace(controller.substring(0, controller.indexOf(':')))
                    : ModKey.NEOFORGE;
            label = de.ticksleuth.i18n.Txt.of(name.endsWith("_ticking") ? "ticksleuth.source.mod_ticket_ticking" : "ticksleuth.source.mod_ticket", controller);
            kind = WorldScan.SourceKind.MOD;
        } else {
            key = name;
            mod = modOfType(type, t.key, name);
            boolean temporary = type.timeout() != 0L;
            kind = temporary ? WorldScan.SourceKind.TEMPORARY
                    : mod.isPlatform() ? WorldScan.SourceKind.OTHER : WorldScan.SourceKind.MOD;
            de.ticksleuth.i18n.Txt base = temporary ? de.ticksleuth.i18n.Txt.of("ticksleuth.source.temporary", name)
                    : mod.isPlatform() ? de.ticksleuth.i18n.Txt.literal(name) : de.ticksleuth.i18n.Txt.of("ticksleuth.source.mod_ticket", name);
            label = !temporary && t.getTicketLevel() >= FULL_LEVEL ? de.ticksleuth.i18n.Txt.of("ticksleuth.source.loaded_only", base) : base;
        }
        final de.ticksleuth.i18n.Txt fLabel = label;
        final WorldScan.SourceKind fKind = kind;
        final ModKey fMod = mod;
        return sources.computeIfAbsent(key, k -> new Acc(k, fLabel, fKind, fMod));
    }

    /** Controller-ID eines NeoForge-Tickets ("ftbchunks:chunks") oder "?". */
    private static String controllerId(Object key) {
        if (OWNER_ID == null || key == null) {
            return "?";
        }
        try {
            Object id = OWNER_ID.get(key);
            return id != null ? id.toString() : "?";
        } catch (Throwable t) {
            return "?";
        }
    }

    private static ModKey modOfType(TicketType<?> type, Object key, String name) {
        int colon = name.indexOf(':');
        if (colon > 0 && ModResolver.isModId(name.substring(0, colon))) {
            return ModResolver.byModId(name.substring(0, colon));
        }
        // Mod-ID als erstes Wort des Namens, z. B. "c2me_notickvd" → c2me (Comparator ist dort eine JDK-Lambda)
        String first = name.split("[_:./-]", 2)[0];
        if (!first.isEmpty() && !first.equals(name) && ModResolver.isModId(first) && !first.equals("minecraft")) {
            return ModResolver.byModId(first);
        }
        ModKey byComparator = byClass(type.getComparator().getClass().getName());
        if (!byComparator.isInfrastructure()) {
            return byComparator;
        }
        if (key != null) {
            ModKey byKey = byClass(key.getClass().getName());
            if (!byKey.isInfrastructure()) {
                return byKey;
            }
        }
        return byComparator.equals(ModKey.NEOFORGE) ? ModKey.NEOFORGE : ModKey.MINECRAFT;
    }

    private static ModKey byClass(String className) {
        int lambda = className.indexOf("$$");
        if (lambda > 0) {
            className = className.substring(0, lambda);
        }
        int hidden = className.indexOf("/0x");
        if (hidden > 0) {
            className = className.substring(0, hidden);
        }
        return ModResolver.byFrameClass(className);
    }

    private static String example(long pos, Ticket<?> t) {
        String owner = "";
        Object key = t.key;
        if (key != null && OWNER_OBJ != null && key.getClass().getName().endsWith("ForcedChunkManager$TicketOwner")) {
            try {
                Object o = OWNER_OBJ.get(key);
                owner = o != null ? " · Besitzer " + o : "";
            } catch (Throwable ignored) {
                // ohne Besitzer
            }
        } else if (key != null && !(key instanceof ChunkPos) && !(key instanceof net.minecraft.util.Unit)) {
            String s = key.toString();
            owner = " · " + (s.length() > 60 ? s.substring(0, 60) + "…" : s);
        }
        return "Chunk " + ChunkPos.getX(pos) + "/" + ChunkPos.getZ(pos) + " (Block " + (ChunkPos.getX(pos) * 16 + 8) + " "
                + (ChunkPos.getZ(pos) * 16 + 8) + "), Level " + t.getTicketLevel() + owner;
    }

    // ------------------------------------------------------- teure Entities

    private static List<WorldScan.EntityInfo> describeEntities(ProfileData data) {
        int ticks = Math.max(1, data.spatialTicks); // Einzel-Entities nur in Ticks mit Ortsdaten erfasst
        List<ProfileData.EntityCost> list = new ArrayList<>(data.expensiveEntities().values());
        // 1.0.1: eine GC-Pause in der längsten Messung einer Entity herausrechnen (vor dem Sortieren)
        long[] gc = de.ticksleuth.monitor.GcMonitor.pauseIntervals(data.startNanos, System.nanoTime());
        for (ProfileData.EntityCost e : list) {
            long max = de.ticksleuth.monitor.GcMonitor.withoutPauses(gc, e.maxNanos, e.maxEndNanos);
            e.nanos -= e.maxNanos - max;
            e.maxNanos = max;
            e.maxEndNanos = 0;
        }
        list.sort(Comparator.comparingLong((ProfileData.EntityCost e) -> -e.nanos));
        List<WorldScan.EntityInfo> out = new ArrayList<>();
        for (ProfileData.EntityCost e : list) {
            if (out.size() >= MAX_ENTITIES) {
                break;
            }
            Entity entity = e.entity;
            ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
            String name;
            try {
                name = entity.getName().getString();
            } catch (Throwable t) {
                name = id.toString();
            }
            out.add(new WorldScan.EntityInfo(id.toString(), ModResolver.byNamespace(id.getNamespace()), name,
                    e.dimension.location().toString(), entity.getX(), entity.getY(), entity.getZ(),
                    contraptionBlocks(entity), e.nanos / 1e6 / ticks, e.maxNanos / 1e6));
        }
        return List.copyOf(out);
    }

    /**
     * Anzahl Blöcke einer Create-Contraption (Züge, Aufzüge, Mechanical Bearings …) oder -1.
     * Geprüft gegen Create 6.0.10 (Modpack): {@code AbstractContraptionEntity#getContraption()} und
     * {@code Contraption#getBlocks()} sind öffentlich. Ohne Create bzw. bei anderer API: -1.
     */
    private static int contraptionBlocks(Entity entity) {
        try {
            for (Class<?> c = entity.getClass(); c != null && c != Entity.class; c = c.getSuperclass()) {
                if (c.getName().equals("com.simibubi.create.content.contraptions.AbstractContraptionEntity")) {
                    Method get = c.getMethod("getContraption");
                    Object contraption = get.invoke(entity);
                    if (contraption == null) {
                        return -1;
                    }
                    Object blocks = contraption.getClass().getMethod("getBlocks").invoke(contraption);
                    return blocks instanceof Map<?, ?> m ? m.size() : -1;
                }
            }
        } catch (Throwable ignored) {
            // andere Create-Version oder kein Create
        }
        return -1;
    }
}
