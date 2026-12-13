package com.aether.minions.runtime;

import com.aether.hook.placeholder.AetherPlaceholders;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.hook.LimitService;
import com.aether.minions.packet.StaticMinionSpatialIndex;
import com.aether.protection.RegionIdentity;
import com.aether.protection.RegionQuotaService;
import com.aether.runtime.spatial.BlockPos;
import com.aether.text.placeholder.registry.CachePolicy;
import com.aether.text.placeholder.registry.CompiledExpansion;
import com.aether.text.placeholder.registry.PlaceholderContext;
import com.aether.text.placeholder.registry.PlaceholderPolicy;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Registers and maintains all {@code aetherminions} PlaceholderAPI / {@link AetherPlaceholders}
 * tags alongside their bounded per-player snapshot caches.
 */
final class MinionPlaceholderRegistrar {

    private static final Comparator<MinionSnapshot> INDEXED_PAPI_ORDER = Comparator
        .comparing(MinionSnapshot::jobId)
        .thenComparing(MinionSnapshot::displayName)
        .thenComparing(MinionSnapshot::id);

    private final Plugin plugin;
    private final PluginConfig config;
    private final MinionSpatialRegistry registry;
    private final RegionQuotaService regionQuotaService;
    private final LimitService limitService;
    private final StaticMinionSpatialIndex spatialIndex;
    private final MinionRuntime runtime;
    private final CompiledExpansion placeholders;

    private final Cache<UUID, List<MinionSnapshot>> sortedPapiCache = Caffeine.newBuilder()
        .maximumSize(4_096)
        .expireAfterWrite(Duration.ofMillis(500))
        .build();

    MinionPlaceholderRegistrar(
        Plugin plugin,
        PluginConfig config,
        MinionSpatialRegistry registry,
        RegionQuotaService regionQuotaService,
        LimitService limitService,
        StaticMinionSpatialIndex spatialIndex,
        MinionRuntime runtime
    ) {
        this.plugin = plugin;
        this.config = config;
        this.registry = registry;
        this.regionQuotaService = regionQuotaService;
        this.limitService = limitService;
        this.spatialIndex = spatialIndex;
        this.runtime = runtime;
        this.placeholders = registerPlaceholders();
    }

    private CompiledExpansion registerPlaceholders() {
        var expansion = AetherPlaceholders.register(plugin, "aetherminions", config.main().hooks().placeholderApiEnabled());
        var cached = CachePolicy.player(3_000);
        expansion.module("", "core")
            .player("total_count", CachePolicy.none(), c -> {
                if (c.player() == null) return "";
                return String.valueOf(registry.countOwnerMinions(c.player().getUniqueId(), null));
            })
            .player("island_count", CachePolicy.none(), c -> {
                if (c.player() == null) return "";
                Player online = c.onlinePlayer();
                if (!PlaceholderContext.ownsRegion(online)) return "0";
                RegionIdentity region = regionQuotaService.resolveRegion(online.getLocation());
                return region == null ? "0" : String.valueOf(registry.countRegionMinions(region, online.getWorld().getName()));
            })
            .player("island_limit", CachePolicy.none(), c -> {
                if (c.player() == null) return "";
                Player online = c.onlinePlayer();
                if (!PlaceholderContext.ownsRegion(online)) {
                    return config.messages().raw("ui-labels.infinity-text");
                }
                RegionIdentity region = regionQuotaService.resolveRegion(online.getLocation());
                int cap = runtime.resolveEffectiveRegionLimit(online, region);
                return cap == Integer.MAX_VALUE ? config.messages().raw("ui-labels.infinity-text") : String.valueOf(cap);
            })
            .player("paused_count", cached, c -> {
                if (c.player() == null) return "";
                Set<UUID> ids = registry.ownerMinionIds(c.player().getUniqueId());
                if (ids.isEmpty()) return "0";
                int paused = 0;
                for (UUID id : ids) {
                    MinionActor actor = registry.actor(id);
                    if (actor != null && actor.isPausedForStats()) paused++;
                }
                return String.valueOf(paused);
            })
            .player("total_stats", cached, c -> {
                if (c.player() == null) return "";
                Set<UUID> ids = registry.ownerMinionIds(c.player().getUniqueId());
                if (ids.isEmpty()) return "0";
                long sum = 0L;
                for (UUID id : ids) {
                    MinionActor actor = registry.actor(id);
                    if (actor != null) sum += actor.snapshot().stats();
                }
                return String.valueOf(sum);
            })
            .player("total_stored", cached, c -> {
                if (c.player() == null) return "";
                Set<UUID> ids = registry.ownerMinionIds(c.player().getUniqueId());
                if (ids.isEmpty()) return "0";
                int sum = 0;
                for (UUID id : ids) {
                    MinionActor actor = registry.actor(id);
                    if (actor != null) sum += actor.snapshot().totalStoredItems();
                }
                return String.valueOf(sum);
            })
            .player("limit", cached, c -> {
                if (c.player() == null) return "";
                Player online = c.onlinePlayer();
                if (online == null) return String.valueOf(config.main().placeLimits().defaultLimit());
                int max = limitService.maxPlaceable(online);
                return max == Integer.MAX_VALUE ? config.messages().raw("ui-labels.infinity-text") : String.valueOf(max);
            })
            .player("remaining_limit", cached, c -> {
                if (c.player() == null) return "";
                UUID ownerId = c.player().getUniqueId();
                Player online = c.onlinePlayer();
                if (online == null) return "0";
                int max = limitService.maxPlaceable(online);
                if (max == Integer.MAX_VALUE) return config.messages().raw("ui-labels.infinity-text");
                return String.valueOf(Math.max(0, max - registry.countOwnerMinions(ownerId, null)));
            })
            .pattern("count_{job}", CachePolicy.none(), (c, args) -> c.player() == null ? ""
                : String.valueOf(registry.countOwnerMinions(c.player().getUniqueId(), args.stringAt(0))))
            .pattern("minion_{index:int}_{field}", cached, (c, args) -> {
                if (c.player() == null) return "";
                int index = args.intAt(0);
                if (index < 1) return papiEmptySentinel();
                var sorted = sortedSnapshotsByOwnerCached(c.player().getUniqueId());
                return index <= sorted.size() ? resolveSnapshotField(sorted.get(index - 1), args.stringAt(1))
                    : papiEmptySentinel();
            })
            .pattern("nearest_{field}", CachePolicy.none(), (c, args) -> {
                if (c.player() == null) return "";
                UUID ownerId = c.player().getUniqueId();
                BlockPos origin = resolvePlayerPosSafely(ownerId, c.onlinePlayer());
                MinionSnapshot nearest = origin == null ? null : registry.findNearestSnapshotForOwner(ownerId, origin);
                return nearest == null ? papiEmptySentinel() : resolveSnapshotField(nearest, args.stringAt(0));
            })
            .register();
        return expansion;
    }

    void invalidatePlayer(@Nullable UUID playerId) {
        if (playerId == null) return;
        sortedPapiCache.invalidate(playerId);
        placeholders.invalidatePlayer(playerId, null);
    }

    synchronized void reconcileHooks(MainConfig.HooksSettings hooks) {
        placeholders.setExportToPapi(hooks.placeholderApiEnabled());
        placeholders.invalidateTag(null);
        sortedPapiCache.invalidateAll();
        var policy = hooks.parseExternalPlaceholders() ? PlaceholderPolicy.ALL : PlaceholderPolicy.LOCAL_ONLY;
        AetherPlaceholders.setPolicy(plugin, policy);
        config.messages().setPlaceholderPolicy(policy);
    }

    private List<MinionSnapshot> sortedSnapshotsByOwnerCached(UUID ownerId) {
        return sortedPapiCache.get(ownerId, id -> {
            List<MinionSnapshot> snapshots = registry.snapshotsByOwner(id);
            if (snapshots.size() <= 1) return snapshots;
            List<MinionSnapshot> mutable = new ArrayList<>(snapshots);
            mutable.sort(INDEXED_PAPI_ORDER);
            return List.copyOf(mutable);
        });
    }

    private @Nullable BlockPos resolvePlayerPosSafely(UUID ownerId, @Nullable Player online) {
        BlockPos tracked = spatialIndex.trackedPlayerPos(ownerId);
        if (tracked != null) return tracked;
        return PlaceholderContext.ownsRegion(online) ? BlockPos.of(online.getLocation()) : null;
    }

    private @Nullable String resolveSnapshotField(MinionSnapshot snap, String field) {
        return switch (field) {
            case "name" -> snap.displayName();
            case "job", "job_id" -> {
                var job = config.job(snap.jobId());
                yield "job".equals(field) && job != null ? job.translatedName() : snap.jobId();
            }
            case "level" -> String.valueOf(snap.level());
            case "hunger" -> String.valueOf(snap.hunger());
            case "max_hunger" -> String.valueOf(snap.maxHunger());
            case "stats" -> String.valueOf(snap.stats());
            case "recent_sales" -> {
                var a = registry.actor(snap.id());
                yield a != null ? config.formatMoney(a.recentSalesRevenue()) : "0";
            }
            case "recent_items" -> {
                var a = registry.actor(snap.id());
                yield a != null ? String.valueOf(a.recentSalesItems()) : "0";
            }
            case "exp" -> String.valueOf(snap.exp());
            case "items" -> String.valueOf(snap.totalStoredItems());
            case "max_items" -> String.valueOf(snap.maxStorageItems());
            case "working" -> {
                String k = snap.settings().working() ? "ui-labels.papi-true" : "ui-labels.papi-false";
                String v = config.messages().raw(k);
                yield v.isEmpty() ? String.valueOf(snap.settings().working()) : v;
            }
            case "world" -> snap.position().world();
            case "x" -> String.valueOf(snap.position().x());
            case "y" -> String.valueOf(snap.position().y());
            case "z" -> String.valueOf(snap.position().z());
            case "chest" -> snap.linkedChest() != null
                ? snap.linkedChest().x() + "," + snap.linkedChest().y() + "," + snap.linkedChest().z()
                : papiEmptySentinel();
            default -> null;
        };
    }

    private String papiEmptySentinel() {
        String s = config.messages().raw("ui-labels.papi-empty");
        return s.isEmpty() ? "-" : s;
    }
}
