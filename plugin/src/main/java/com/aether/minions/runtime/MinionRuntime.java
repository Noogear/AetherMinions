package com.aether.minions.runtime;

import com.aether.database.DirtyMaskBatcher;
import com.aether.loop.GroupBackoffScheduler;
import com.aether.hook.placeholder.AetherPlaceholders;
import com.aether.text.placeholder.registry.CachePolicy;
import com.aether.text.placeholder.registry.CompiledExpansion;
import com.aether.text.placeholder.registry.PlaceholderContext;
import com.aether.text.placeholder.registry.PlaceholderPolicy;
import com.aether.hook.skin.SkinService;
import com.aether.hook.stacker.RoseStackerBridge;
import com.aether.item.CustomBlockRegistry;
import com.aether.item.CustomItemRegistry;
import com.aether.packet.EntityIdAllocator;
import com.aether.packet.MetadataSchemaRegistry;
import com.aether.packet.PacketDispatcher;
import com.aether.packet.PacketInteractionRouter;
import com.aether.packet.PacketItemFactory;
import com.aether.packet.ParticleEmitter;
import com.aether.protection.ProtectionService;
import com.aether.protection.RegionIdentity;
import com.aether.protection.RegionQuotaService;
import com.aether.runtime.OnlineOwnerRegistry;
import com.aether.loop.BackgroundIoExecutor;
import com.aether.loop.ShardedEventLoop;
import com.aether.loop.ShardedEventLoopGroup;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.ChunkKey;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import com.aether.runtime.spatial.RegionWorkDispatcher;

import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.event.MinionPlaceEvent;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.config.paper.MessageBundle;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.hook.AetherChestsBridge;
import com.aether.minions.hook.AetherChestsProtectionProvider;
import com.aether.minions.hook.LimitService;
import com.aether.minions.hook.WorthService;
import com.aether.minions.job.JobRegistry;
import com.aether.minions.job.JobServices;
import com.aether.minions.job.JobStrategy;
import com.aether.minions.packet.MinionSceneNode;
import com.aether.minions.packet.StaticMinionSpatialIndex;
import com.aether.minions.service.MinionServiceImpl;
import com.aether.minions.storage.MinionStorage;
import com.aether.minions.storage.SqlMinionStorage;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.event.Event;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Level;

/**
 * Central lifecycle coordinator wiring sharded actors, SQLite WAL persistence, pure-packet
 * spatial scene graphs, Folia region dispatchers, integration bridges, and hot reload.
 */
public final class MinionRuntime implements JobServices {

    /** Permission that skips every protection probe. */
    public static final String BYPASS_PROTECTION_PERMISSION = "aetherminions.bypass.protection";

    private final Plugin plugin;
    private final AetherScheduler scheduler;
    private final PluginConfig config;
    private final BackgroundIoExecutor ioExecutor;
    private final MinionStorage storage;
    private final LoadedChunkRegistry loadedChunks;
    private final OnlineOwnerRegistry onlineOwners;
    private final RegionWorkDispatcher regionDispatcher;

    private final EntityIdAllocator entityIdAllocator;
    private final MetadataSchemaRegistry schemaRegistry;
    private final PacketDispatcher packetDispatcher;
    private final ParticleEmitter particleEmitter;
    private final StaticMinionSpatialIndex spatialIndex;
    private final PacketInteractionRouter<UUID> interactionRouter;

    private final SkinService skinService;
    private final PacketItemFactory itemFactory;
    private final WorthService worthService;
    private final ProtectionService protectionService;
    private final RegionQuotaService regionQuotaService;
    private final LimitService limitService;
    private final @Nullable com.aether.hook.permission.UnifiedPermissionService unifiedPermissions;
    private final CompiledExpansion placeholders;
    private final JobRegistry jobRegistry;
    private final ShardedEventLoopGroup shardGroup;

    private final ConcurrentHashMap<UUID, MinionActor> actorsById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<UUID>> actorIdsByOwner = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<UUID>> actorIdsByWorld = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ChunkKey, Set<UUID>> actorIdsByChunk = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<UUID>> actorIdsByRegion = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, String> regionKeyByActorId = new ConcurrentHashMap<>();
    private final SellNotifierService sellNotifier;
    private final ConcurrentHashMap<BlockPos, UUID> actorIdByPos = new ConcurrentHashMap<>();
    private final DirtyMaskBatcher<UUID> dirtyMasks = new DirtyMaskBatcher<>();
    private final ConcurrentHashMap<UUID, ShardedEventLoop.TickHandle> tickHandles = new ConcurrentHashMap<>();
    private final GroupBackoffScheduler<UUID, UUID, SaleRetry> saleRetries = new GroupBackoffScheduler<>();

    private record SaleRetry(MinionActor actor, long generation) {}

    private final Cache<UUID, UUID> pendingChestLinks = Caffeine.newBuilder()
            .maximumSize(4_096)
            .expireAfterWrite(Duration.ofSeconds(15))
            .build();
    private final Cache<UUID, List<MinionSnapshot>> sortedPapiCache = Caffeine.newBuilder()
            .maximumSize(4_096)
            .expireAfterWrite(Duration.ofMillis(500))
            .build();

    private final AtomicBoolean running = new AtomicBoolean(false);
    private CompletableFuture<Void> currentFlush = CompletableFuture.completedFuture(null);
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final AtomicLong flushTicksCounter = new AtomicLong(0L);
    @FunctionalInterface
    public interface ToolWearListener {
        boolean update(UUID id, @Nullable ItemStack previous, @Nullable ItemStack updated);
    }

    private volatile ToolWearListener toolWearListener = (id, previous, updated) -> true;

    public void setToolWearListener(ToolWearListener listener) {
        toolWearListener = listener;
    }

    public boolean syncToolWear(UUID id, @Nullable ItemStack previous, @Nullable ItemStack updated) {
        return toolWearListener.update(id, previous, updated);
    }

    private volatile PacketInteractionRouter.ClickHandler<UUID> clickOpenHandler = (p, id, sneak, action) -> {};

    public MinionRuntime(Plugin plugin) {
        this.plugin = plugin;
        this.scheduler = new AetherScheduler(plugin);
        this.config = new PluginConfig(plugin);
        MainConfig main = config.main();

        this.ioExecutor = new BackgroundIoExecutor("AetherMinions-IO");
        this.storage = new SqlMinionStorage(plugin.getDataFolder(), main.database(), ioExecutor);
        this.loadedChunks = LoadedChunkRegistry.sharedOrLocal(plugin);
        this.onlineOwners = new OnlineOwnerRegistry();
        this.regionDispatcher = new RegionWorkDispatcher(plugin, loadedChunks, main.performance().regionBudgetPerChunk());

        this.entityIdAllocator = new EntityIdAllocator();
        this.schemaRegistry = new MetadataSchemaRegistry();
        this.packetDispatcher = PacketDispatcher.sharedOrLocal(plugin);
        this.particleEmitter = new ParticleEmitter(packetDispatcher);
        this.spatialIndex = new StaticMinionSpatialIndex(packetDispatcher);
        applySpatialPerformance(main.performance());
        this.spatialIndex.setOnFirstViewerEnter(this::wakeActorAsync);

        this.interactionRouter = PacketInteractionRouter.sharedOrLocal(
            plugin,
            main.performance().interactionDebounceMs(),
            (player, minionId, sneak, action) -> clickOpenHandler.onInteract(player, minionId, sneak, action)
        );

        this.skinService = SkinService.sharedOrLocal(plugin);
        this.itemFactory = new PacketItemFactory(skinService);
        this.worthService = new WorthService(config);
        this.protectionService = ProtectionService.sharedOrLocal(plugin, plugin.getSLF4JLogger(), BYPASS_PROTECTION_PERMISSION);
        this.protectionService.configure(main.protection().toProtectionConfig());
        this.protectionService.excludePlugin("CraftEngine");
        this.protectionService.excludePlugin(AetherChestsBridge.PLUGIN_NAME);
        this.protectionService.addProvider(new AetherChestsProtectionProvider());
        this.regionQuotaService = new RegionQuotaService();
        this.limitService = new LimitService(config);
        this.unifiedPermissions = Bukkit.getServer() != null
            ? new com.aether.hook.permission.UnifiedPermissionService(plugin)
            : null;
        this.placeholders = registerPlaceholders();
        if (this.unifiedPermissions != null) {
            this.unifiedPermissions.onPermissionRecalculate(pid -> {
                limitService.invalidate(pid);
                invalidatePlayerPapiCaches(pid);
            });
        }
        this.jobRegistry = new JobRegistry();
        this.sellNotifier = new SellNotifierService(plugin, config);

        this.shardGroup = PacketDispatcher.eventLoops(plugin, main.performance().workerThreads());
    }

    public void setClickOpenHandler(PacketInteractionRouter.ClickHandler<UUID> handler) {
        this.clickOpenHandler = handler != null ? handler : (p, id, sneak, action) -> {};
    }

    public CompletableFuture<Void> start() {
        if (!running.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(null);
        }
        spatialIndex.attach(plugin);
        onlineOwners.seedOnlinePlayers();
        reconcileHooks();
        sellNotifier.start();

        ShardedEventLoop primary = shardGroup.primaryShard();
        schedulePeriodicFlush(primary);
        scheduler.runGlobalTimer(task -> saleRetries.advanceOneTick(
                error -> plugin.getSLF4JLogger().warn("Minion sale retry failed", error)), 20L, 20L);

        return storage.init()
            .thenCompose(v -> {
                int retentionDays = config.main().gameplay().auditLogRetentionDays();
                if (retentionDays > 0) {
                    long cutoff = System.currentTimeMillis() - (retentionDays * 86_400_000L);
                    storage.pruneLogsOlderThan(cutoff).thenAccept(pruned -> {
                        if (pruned != null && pruned > 0) {
                            plugin.getSLF4JLogger().info("Pruned " + pruned + " expired audit log entries (retention=" + retentionDays + "d).");
                        }
                    });
                }
                int maxAuditRows = config.main().gameplay().auditLogMaxRows();
                if (maxAuditRows > 0) {
                    storage.pruneLogsExceedingRows(maxAuditRows).thenAccept(pruned -> {
                        if (pruned != null && pruned > 0) {
                            plugin.getSLF4JLogger().info("Pruned " + pruned + " excess audit log entries (max-rows=" + maxAuditRows + ").");
                        }
                    });
                }
                return storage.loadAll();
            })
            .thenAcceptAsync(loaded -> {
                if (!running.get()) return;
                for (MinionStorage.StoredMinion stored : loaded) {
                    materializeStoredMinion(stored);
                }
                for (Player p : Bukkit.getOnlinePlayers()) {
                    scheduler.runForEntity(p, () -> skinService.cachePlayerTextures(p), null);
                }
                plugin.getSLF4JLogger().info("已加载 " + loaded.size() + " 个工偶实例，分片工作线程数: " + shardGroup.shardCount());
            }, scheduler::runGlobal)
            .exceptionally(ex -> {
                plugin.getSLF4JLogger().error("AetherMinions 启动加载数据库失败", ex);
                return null;
            });
    }

    private void schedulePeriodicFlush(ShardedEventLoop primary) {
        if (!running.get()) {
            return;
        }
        long intervalMs = Math.max(1000L, config.main().database().autoSaveIntervalTicks() * 50L);
        primary.scheduleDelayedMillis(() -> {
            if (!running.get()) {
                return;
            }
            flushDirtyAndLogsAsync();
            schedulePeriodicFlush(primary);
        }, intervalMs);
    }

    public synchronized CompletableFuture<Void> flushDirtyAndLogsAsync() {
        if (!running.get() || !currentFlush.isDone()) return currentFlush.copy();
        var dirty = dirtyMasks.drain(200);
        if (dirty.isEmpty()) return CompletableFuture.completedFuture(null);
        currentFlush = MinionSnapshots.capture(actorsById, dirty)
                .thenCompose(storage::saveBatch)
                .whenComplete((_, error) -> {
                    flushTicksCounter.incrementAndGet();
                    if (error != null) {
                        dirty.forEach((id, mask) -> {
                            if (actorsById.containsKey(id)) dirtyMasks.markDirty(id, mask);
                        });
                        plugin.getSLF4JLogger().warn("Cannot persist minion snapshots", error);
                    }
                });
        return currentFlush.copy();
    }

    public void shutdown() {
        if (!stopped.compareAndSet(false, true)) return;
        CompletableFuture<Void> previous;
        synchronized (this) {
            running.set(false);
            previous = currentFlush;
        }
        sellNotifier.stop();
        tickHandles.values().forEach(ShardedEventLoop.TickHandle::cancel);
        scheduler.cancelAll();
        regionDispatcher.shutdown();
        try {
            // The event loops belong to AetherLib. Queue one barrier per occupied shard
            // after tick cancellation, then write the final state after the previous batch.
            var all = new HashMap<UUID, Integer>();
            actorsById.keySet().forEach(id -> all.put(id, MinionStorage.DIRTY_ALL));
            var snapshots = MinionSnapshots.capture(actorsById, all);
            previous.handle((_, _) -> null).thenCombine(snapshots, (_, rows) -> rows)
                    .thenCompose(storage::saveBatch).get(10, TimeUnit.SECONDS);
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            plugin.getSLF4JLogger().error("Final minion persistence failed", error);
        }

        if (unifiedPermissions != null) {
            try {
                unifiedPermissions.close();
            } catch (Exception ignored) {
            }
        }
        interactionRouter.close();
        spatialIndex.clearAll();
        actorsById.clear();
        actorIdsByOwner.clear();
        actorIdsByWorld.clear();
        actorIdsByChunk.clear();
        actorIdsByRegion.clear();
        regionKeyByActorId.clear();
        actorIdByPos.clear();
        tickHandles.clear();
        saleRetries.clear();
        dirtyMasks.clear();
        storage.close();
        ioExecutor.shutdownAndAwait(3000L);
    }

    public boolean placeNewMinion(
        Player owner,
        MinionServiceImpl.PlaceItemPayload payload,
        BlockPos pos,
        MinionFacing facing
    ) {
        if (actorIdByPos.containsKey(pos)) {
            return false;
        }
        JobSpec job = config.job(payload.jobId());
        if (job == null) {
            return false;
        }
        JobSpec.JobLevelSpec lv = job.levelConfig(payload.level());
        MainConfig main = config.main();

        int initialHunger = payload.hunger() >= 0
            ? Math.min(lv.maxHunger(), payload.hunger())
            : lv.maxHunger();
        long initialStats = main.gameplay().keepStatsOnPickup() ? payload.stats() : 0L;
        int initialExp = payload.exp();
        String customName = payload.customName() != null && !payload.customName().isBlank()
            ? payload.customName()
            : job.customName();
        String normalizedCustomName = customName.replace("{player}", owner.getName()).replace("{owner}", owner.getName());

        MainConfig.DefaultSettings def = main.defaults();
        MinionSettings initialSettings = new MinionSettings(
            def.working(),
            def.hologramEnabled(),
            def.particleEnabled(),
            def.defaultParticle(),
            def.storageEnabled()
        );

        UUID id = UUID.randomUUID();
        MinionSnapshot candidateSnapshot = new MinionSnapshot(
            id,
            owner.getUniqueId(),
            owner.getName(),
            job.id(),
            normalizedCustomName,
            pos,
            facing,
            Math.max(1, Math.min(job.maxLevel(), payload.level())),
            initialStats,
            initialExp,
            initialHunger,
            lv.maxHunger(),
            payload.skinId(),
            Set.of(),
            null,
            initialSettings,
            List.of(),
            lv.maxStorage(),
            0,
            1L
        );
        if (Bukkit.getServer() != null) {
            MinionPlaceEvent placeEvent = new MinionPlaceEvent(owner, candidateSnapshot);
            Bukkit.getPluginManager().callEvent(placeEvent);
            if (placeEvent.isCancelled()) {
                return false;
            }
        }

        MinionStorage.StoredMinion stored = new MinionStorage.StoredMinion(
            id,
            owner.getUniqueId(),
            owner.getName(),
            job.id(),
            normalizedCustomName,
            pos,
            facing,
            Math.max(1, Math.min(job.maxLevel(), payload.level())),
            initialStats,
            initialExp,
            initialHunger,
            payload.skinId(),
            null,
            initialSettings,
            Set.of(),
            List.of()
        );

        materializeStoredMinion(stored);
        markDirty(id, MinionStorage.DIRTY_ALL);
        invalidatePlayerPapiCaches(owner.getUniqueId());
        appendLog(new MinionLogEntry(id, owner.getUniqueId(), owner.getUniqueId(), owner.getName(), MinionLogType.PLACE, job.id(), System.currentTimeMillis()));
        return true;
    }

    public boolean removeAndDestroyMinion(UUID minionId, @Nullable UUID actorId, @Nullable String actorName, @Nullable MinionLogType reason) {
        MinionActor actor = actorsById.remove(minionId);
        if (actor == null) {
            return false;
        }
        MinionSnapshot snap = actor.snapshot();
        actorIdByPos.remove(snap.position(), minionId);
        removeIndex(actorIdsByOwner, snap.ownerId(), minionId);
        removeIndex(actorIdsByWorld, snap.position().world().toLowerCase(Locale.ROOT), minionId);
        removeIndex(actorIdsByChunk, new ChunkKey(snap.position().world(), snap.position().chunkX(), snap.position().chunkZ()), minionId);
        String regionKey = regionKeyByActorId.remove(minionId);
        if (regionKey != null) removeIndex(actorIdsByRegion, regionKey, minionId);
        invalidatePlayerPapiCaches(snap.ownerId());

        dirtyMasks.remove(minionId);
        ShardedEventLoop.TickHandle handle = tickHandles.remove(minionId);
        if (handle != null) {
            handle.cancel(actor.shard()::decrementAssignedLoad);
        }
        saleRetries.cancel(minionId);
        MinionSceneNode node = actor.sceneNode();
        if (node != null) {
            interactionRouter.unregisterAll(node.allEntityIds());
            spatialIndex.unregisterNode(minionId);
        }
        if (actorId != null && actorName != null && reason != null && config.main().gameplay().enableAuditLogs()) {
            appendLog(new MinionLogEntry(minionId, snap.ownerId(), actorId, actorName, reason, snap.jobId(), System.currentTimeMillis()));
        }
        // An earlier captured batch must finish before its row can be deleted.
        synchronized (this) {
            currentFlush = currentFlush.handle((_, _) -> null).thenCompose(_ -> storage.deleteMinion(minionId))
                    .whenComplete((_, failure) -> {
                        if (failure != null) plugin.getSLF4JLogger().error("Cannot delete minion {}", minionId, failure);
                    });
        }
        return true;
    }

    public boolean deleteMinion(UUID minionId) {
        return removeAndDestroyMinion(minionId, null, null, null);
    }

    public void reloadAll() {
        config.reload();
        refreshRegionIndex();
        CustomItemRegistry.invalidateCache();
        CustomBlockRegistry.invalidateCache();
        RoseStackerBridge.invalidateCache();
        MainConfig main = config.main();
        protectionService.configure(main.protection().toProtectionConfig());
        protectionService.excludePlugin("CraftEngine");
        protectionService.excludePlugin(AetherChestsBridge.PLUGIN_NAME);
        reconcileHooks();
        regionDispatcher.setMaxActionsPerChunkDrain(main.performance().regionBudgetPerChunk());
        applySpatialPerformance(main.performance());
        interactionRouter.setDebounceMs(main.performance().interactionDebounceMs());
        limitService.invalidateAll();
        sellNotifier.start();
        skinService.clearCache();
        for (Player p : Bukkit.getOnlinePlayers()) {
            skinService.cachePlayerTextures(p);
        }
        refreshCustomContent();
    }

    public void refreshCustomContent() {
        itemFactory.clearCache();
        for (MinionActor actor : actorsById.values()) {
            actor.shard().execute(() -> {
                actor.clearLinkedChestUnsellable();
                actor.refreshAppearanceOnReload();
            });
        }
    }

    public synchronized void reconcileHooks() {
        MainConfig.HooksSettings hooks = config.main().hooks();
        placeholders.setExportToPapi(hooks.placeholderApiEnabled());
        placeholders.invalidateTag(null);
        var policy = hooks.parseExternalPlaceholders() ? PlaceholderPolicy.ALL : PlaceholderPolicy.LOCAL_ONLY;
        AetherPlaceholders.setPolicy(plugin, policy);
        config.messages().setPlaceholderPolicy(policy);
    }

    private static final java.util.Comparator<MinionSnapshot> INDEXED_PAPI_ORDER = java.util.Comparator
        .comparing(MinionSnapshot::jobId)
        .thenComparing(MinionSnapshot::displayName)
        .thenComparing(MinionSnapshot::id);

    private CompiledExpansion registerPlaceholders() {
        var expansion = AetherPlaceholders.register(plugin, "aetherminions", config.main().hooks().placeholderApiEnabled());
        var cached = CachePolicy.player(3_000);
        expansion.module("", "core")
                .player("total_count", CachePolicy.none(), c -> {
                    if (c.player() == null) return "";
                    UUID ownerId = c.player().getUniqueId();
                    return String.valueOf(countOwnerMinions(ownerId, null));
                })
                .player("island_count", CachePolicy.none(), c -> {
                    if (c.player() == null) return "";
                    Player online = c.onlinePlayer();
                    if (!PlaceholderContext.ownsRegion(online)) {
                        return "0";
                    }
                    RegionIdentity region = regionQuotaService.resolveRegion(online.getLocation());
                    return region == null ? "0" : String.valueOf(countRegionMinions(region, online.getWorld().getName()));
                })
                .player("island_limit", CachePolicy.none(), c -> {
                    if (c.player() == null) return "";
                    Player online = c.onlinePlayer();
                    if (!PlaceholderContext.ownsRegion(online)) {
                        return config.messages().raw("ui-labels.infinity-text");
                    }
                    RegionIdentity region = regionQuotaService.resolveRegion(online.getLocation());
                    int cap = resolveEffectiveRegionLimit(online, region);
                    return cap == Integer.MAX_VALUE ? config.messages().raw("ui-labels.infinity-text") : String.valueOf(cap);
                })
                .player("paused_count", cached, c -> {
                    if (c.player() == null) return "";
                    UUID ownerId = c.player().getUniqueId();
                    Set<UUID> ids = actorIdsByOwner.get(ownerId);
                    if (ids == null || ids.isEmpty()) {
                        return "0";
                    }
                    int paused = 0;
                    for (UUID id : ids) {
                        MinionActor actor = actorsById.get(id);
                        if (actor != null && actor.isPausedForStats()) {
                            paused++;
                        }
                    }
                    return String.valueOf(paused);
                })
                .player("total_stats", cached, c -> {
                    if (c.player() == null) return "";
                    UUID ownerId = c.player().getUniqueId();
                    Set<UUID> ids = actorIdsByOwner.get(ownerId);
                    if (ids == null || ids.isEmpty()) {
                        return "0";
                    }
                    long sum = 0L;
                    for (UUID id : ids) {
                        MinionActor actor = actorsById.get(id);
                        if (actor != null) {
                            sum += actor.snapshot().stats();
                        }
                    }
                    return String.valueOf(sum);
                })
                .player("total_stored", cached, c -> {
                    if (c.player() == null) return "";
                    UUID ownerId = c.player().getUniqueId();
                    Set<UUID> ids = actorIdsByOwner.get(ownerId);
                    if (ids == null || ids.isEmpty()) {
                        return "0";
                    }
                    int sum = 0;
                    for (UUID id : ids) {
                        MinionActor actor = actorsById.get(id);
                        if (actor != null) {
                            sum += actor.snapshot().totalStoredItems();
                        }
                    }
                    return String.valueOf(sum);
                })
                .player("limit", cached, c -> {
                    if (c.player() == null) return "";
                    Player online = c.onlinePlayer();
                    if (online == null) {
                        return String.valueOf(config.main().placeLimits().defaultLimit());
                    }
                    int max = limitService.maxPlaceable(online);
                    return max == Integer.MAX_VALUE ? config.messages().raw("ui-labels.infinity-text") : String.valueOf(max);
                })
                .player("remaining_limit", cached, c -> {
                    if (c.player() == null) return "";
                    UUID ownerId = c.player().getUniqueId();
                    Player online = c.onlinePlayer();
                    if (online == null) {
                        return "0";
                    }
                    int max = limitService.maxPlaceable(online);
                    if (max == Integer.MAX_VALUE) {
                        return config.messages().raw("ui-labels.infinity-text");
                    }
                    return String.valueOf(Math.max(0, max - countOwnerMinions(ownerId, null)));
                })
                .pattern("count_{job}", CachePolicy.none(), (c, args) -> c.player() == null ? ""
                        : String.valueOf(countOwnerMinions(c.player().getUniqueId(), args.stringAt(0))))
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
                    MinionSnapshot nearest = origin == null ? null : findNearestSnapshotForOwner(ownerId, origin);
                    return nearest == null ? papiEmptySentinel() : resolveSnapshotField(nearest, args.stringAt(0));
                })
                .register();
        return expansion;
    }

    public void invalidatePlayerPapiCaches(UUID playerId) {
        if (playerId == null) return;
        sortedPapiCache.invalidate(playerId);
        placeholders.invalidatePlayer(playerId, null);
    }

    private List<MinionSnapshot> sortedSnapshotsByOwnerCached(UUID ownerId) {
        return sortedPapiCache.get(ownerId, id -> {
            List<MinionSnapshot> snapshots = snapshotsByOwner(id);
            if (snapshots.size() <= 1) {
                return snapshots;
            }
            List<MinionSnapshot> mutable = new ArrayList<>(snapshots);
            mutable.sort(INDEXED_PAPI_ORDER);
            return List.copyOf(mutable);
        });
    }

    private @Nullable BlockPos resolvePlayerPosSafely(UUID ownerId, @Nullable Player online) {
        BlockPos tracked = spatialIndex.trackedPlayerPos(ownerId);
        if (tracked != null) {
            return tracked;
        }
        return PlaceholderContext.ownsRegion(online) ? BlockPos.of(online.getLocation()) : null;
    }

    private @Nullable MinionSnapshot findNearestSnapshotForOwner(UUID ownerId, BlockPos origin) {
        Set<UUID> ids = actorIdsByOwner.get(ownerId);
        if (ids == null || ids.isEmpty()) {
            return null;
        }
        MinionSnapshot best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (UUID id : ids) {
            MinionActor actor = actorsById.get(id);
            if (actor == null) {
                continue;
            }
            MinionSnapshot s = actor.snapshot();
            if (!s.position().isSameWorld(origin)) {
                continue;
            }
            double distSq = s.position().distanceSquared(origin);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = s;
            }
        }
        return best;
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
                var a = actor(snap.id());
                yield a != null ? config.formatMoney(a.recentSalesRevenue()) : "0";
            }
            case "recent_items" -> {
                var a = actor(snap.id());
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

    public void startChestLink(UUID playerId, UUID minionId) {
        pendingChestLinks.put(playerId, minionId);
    }

    public void cancelChestLink(UUID playerId) {
        pendingChestLinks.invalidate(playerId);
    }

    public @Nullable UUID activeChestLinkMinion(UUID playerId) {
        return pendingChestLinks.getIfPresent(playerId);
    }

    public void updateOwnerName(UUID ownerId, String playerName) {
        Set<UUID> owned = actorIdsByOwner.get(ownerId);
        if (owned == null || owned.isEmpty()) {
            return;
        }
        for (UUID id : owned) {
            MinionActor actor = actorsById.get(id);
            if (actor != null) {
                actor.shard().execute(() -> actor.updateOwnerNameIfChanged(playerName));
            }
        }
    }

    public void teleportPlayerToMinion(Player player, UUID minionId) {
        MinionActor actor = actorsById.get(minionId);
        if (actor == null) {
            return;
        }
        MinionSnapshot snap = actor.snapshot();
        BlockPos pos = snap.position();
        Location loc = pos.toCenterLocation();
        if (loc == null || loc.getWorld() == null) {
            config.messages().send(player, "teleport.world-missing", MessageBundle.unparsed("world", pos.world()));
            return;
        }
        double cost = config.main().gameplay().teleportPrice();
        String formattedCost = config.formatMoney(cost);
        if (cost > 0.0 && !player.hasPermission("aetherminions.bypass.teleportcost")) {
            if (!com.aether.minions.hook.MachineDeposits.chargePlayer(
                    ledger(), player, pos, cost, com.aether.economy.ledger.TxChannel.MANUAL_GUI, "minion_teleport")) {
                config.messages().send(
                    player,
                    "teleport.no-money",
                    MessageBundle.unparsed("price", formattedCost)
                );
                return;
            }
        }
        player.teleportAsync(loc);
        config.messages().send(
            player,
            "teleport.success",
            MessageBundle.unparsed("name", snap.displayName()),
            MessageBundle.unparsed("price", formattedCost)
        );
        config.playSound(player, "minion-rotated");
    }

    private void materializeStoredMinion(MinionStorage.StoredMinion stored) {
        JobSpec job = config.job(stored.jobId());
        JobStrategy strategy = jobRegistry.findOrDefault(job != null ? job.strategy() : stored.jobId());
        ShardedEventLoop shard = shardGroup.assignLeastLoaded();

        com.aether.minions.api.model.EntityModelType initialModel = job != null
            ? job.modelType()
            : com.aether.minions.api.model.EntityModelType.ARMOR_STAND;
        if (stored.skinId() != null) {
            var skinSpec = config.skins().get(stored.skinId().toLowerCase(Locale.ROOT));
            if (skinSpec != null) {
                initialModel = skinSpec.modelType();
            }
        }

        MinionSceneNode sceneNode = new MinionSceneNode(
            stored.id(),
            stored.position(),
            stored.facing(),
            initialModel,
            config.main().hologram().offsetY(),
            stored.settings().hologramEnabled(),
            entityIdAllocator,
            schemaRegistry
        );

        MinionActor actor = new MinionActor(stored, strategy, shard, this, entityIdAllocator, sceneNode);
        actorsById.put(stored.id(), actor);
        actorIdByPos.put(stored.position(), stored.id());
        addIndex(actorIdsByOwner, stored.ownerId(), stored.id());
        addIndex(actorIdsByWorld, stored.position().world().toLowerCase(Locale.ROOT), stored.id());
        addIndex(actorIdsByChunk, new ChunkKey(stored.position().world(), stored.position().chunkX(), stored.position().chunkZ()), stored.id());
        scheduleRegionIndex(actor);
        boolean initiallyDormant = config.main().performance().enableDormancy()
            && !loadedChunks.isLoaded(stored.position().world(), stored.position().chunkX(), stored.position().chunkZ());
        interactionRouter.registerAll(stored.id(), sceneNode.clickableEntityIds());
        tickHandles.put(stored.id(), shard.registerTickHandle(stored.id(), actor::onShardTick, initiallyDormant));
        if (initiallyDormant) {
            actor.setDormant(true);
        }
        spatialIndex.registerNode(sceneNode, shard);
    }

    private void applySpatialPerformance(MainConfig.PerformanceSettings perf) {
        spatialIndex.configurePerformance(
            perf.viewDistance(),
            perf.hologramViewDistance(),
            perf.entityMoveReconcileBlocks(),
            perf.hologramMoveReconcileBlocks(),
            perf.viewHysteresisBlocks()
        );
    }

    public void wakeActorAsync(UUID minionId) {
        MinionActor actor = actorsById.get(minionId);
        if (actor != null && actor.isDormant()) {
            actor.shard().execute(actor::wakeFromDormancy);
        }
    }

    public void wakeOwnerMinions(UUID ownerId) {
        Set<UUID> owned = actorIdsByOwner.get(ownerId);
        if (owned == null || owned.isEmpty()) {
            return;
        }
        for (UUID id : owned) {
            wakeActorAsync(id);
        }
    }

    @Override
    public void onActorDormancyChanged(UUID minionId, boolean dormant) {
        ShardedEventLoop.TickHandle handle = tickHandles.get(minionId);
        if (handle != null) {
            if (dormant) handle.pause();
            else handle.resume();
        }
    }

    public void handleOwnerSkinUpdate(UUID ownerId) {
        skinService.invalidatePlayer(ownerId);
        Set<UUID> owned = actorIdsByOwner.get(ownerId);
        if (owned == null || owned.isEmpty()) {
            return;
        }
        for (UUID id : owned) {
            MinionActor actor = actorsById.get(id);
            if (actor != null) {
                actor.shard().execute(actor::refreshAppearanceOnReload);
            }
        }
    }

    public @Nullable MinionActor actor(UUID id) {
        return actorsById.get(id);
    }

    public @Nullable UUID actorIdAt(BlockPos pos) {
        return actorIdByPos.get(pos);
    }

    static <K> void addIndex(ConcurrentHashMap<K, Set<UUID>> index, K key, UUID id) {
        index.compute(key, (_, ids) -> {
            if (ids == null) ids = ConcurrentHashMap.newKeySet();
            ids.add(id);
            return ids;
        });
    }

    static <K> void removeIndex(ConcurrentHashMap<K, Set<UUID>> index, K key, UUID id) {
        index.computeIfPresent(key, (_, ids) -> {
            ids.remove(id);
            return ids.isEmpty() ? null : ids;
        });
    }

    public boolean hasMinionWithinDistance(BlockPos target, double minDistance) {
        if (target == null || !(minDistance > 0.0)) return false;
        double square = minDistance * minDistance;
        int radius = (int) Math.ceil(minDistance / 16.0);
        // For huge configured radii visit occupied chunks only.
        if (radius > 64) {
            for (var entry : actorIdsByChunk.entrySet()) {
                if (nearby(entry.getValue(), target, square)) return true;
            }
            return false;
        }
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                var ids = actorIdsByChunk.get(new ChunkKey(target.world(), target.chunkX() + dx, target.chunkZ() + dz));
                if (ids != null && nearby(ids, target, square)) return true;
            }
        }
        return false;
    }

    private boolean nearby(Set<UUID> ids, BlockPos target, double square) {
        for (UUID id : ids) {
            var actor = actorsById.get(id);
            if (actor == null) continue;
            var pos = actor.snapshot().position();
            if (pos.world().equalsIgnoreCase(target.world()) && pos.distanceSquared(target) < square) return true;
        }
        return false;
    }

    public int countOwnerMinions(UUID ownerId, @Nullable String jobIdFilter) {
        Set<UUID> ids = actorIdsByOwner.get(ownerId);
        if (ids == null || ids.isEmpty()) {
            return 0;
        }
        if (jobIdFilter == null) {
            return ids.size();
        }
        int count = 0;
        for (UUID id : ids) {
            MinionActor a = actorsById.get(id);
            if (a != null && a.snapshot().jobId().equalsIgnoreCase(jobIdFilter)) {
                count++;
            }
        }
        return count;
    }

    public List<MinionSnapshot> snapshotsByOwner(UUID ownerId) {
        Set<UUID> ids = actorIdsByOwner.get(ownerId);
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<MinionSnapshot> out = new ArrayList<>(ids.size());
        for (UUID id : ids) {
            MinionActor actor = actorsById.get(id);
            if (actor != null) {
                out.add(actor.snapshot());
            }
        }
        return out;
    }

    public void scheduleSaleRetry(MinionActor actor, @Nullable UUID island, long seconds, long generation) {
        if (actorsById.get(actor.id()) == actor) {
            saleRetries.schedule(actor.id(), island, seconds, new SaleRetry(actor, generation),
                    (id, retry) -> dispatchSaleRetry(id, retry, false));
            if (actorsById.get(actor.id()) != actor) {
                saleRetries.cancel(actor.id());
            }
        }
    }

    public void cancelSaleRetry(UUID minionId) {
        saleRetries.cancel(minionId);
    }

    private void dispatchSaleRetry(UUID id, SaleRetry retry, boolean bankSpaceFreed) {
        MinionActor actor = retry.actor();
        actor.shard().execute(() -> {
            if (actorsById.get(id) == actor) {
                actor.retrySale(retry.generation(), bankSpaceFreed);
            }
        });
    }

    public void bankSpaceFreed(UUID islandId) {
        saleRetries.wakeGroup(islandId, (id, retry) -> dispatchSaleRetry(id, retry, true));
    }

    public List<MinionSnapshot> allSnapshots() {
        List<MinionSnapshot> out = new ArrayList<>(actorsById.size());
        for (MinionActor actor : actorsById.values()) {
            out.add(actor.snapshot());
        }
        return out;
    }

    public MinionStorage storage() {
        return storage;
    }

    public LimitService limits() {
        return limitService;
    }

    public ShardedEventLoopGroup shardGroup() {
        return shardGroup;
    }

    public AetherScheduler scheduler() {
        return scheduler;
    }

    public BackgroundIoExecutor ioExecutor() {
        return ioExecutor;
    }

    public JobRegistry jobRegistry() {
        return jobRegistry;
    }

    @Override
    public Plugin plugin() {
        return plugin;
    }

    @Override
    public PluginConfig config() {
        return config;
    }

    @Override
    public RegionWorkDispatcher regionDispatcher() {
        return regionDispatcher;
    }

    @Override
    public ProtectionService protection() {
        return protectionService;
    }

    @Override
    public SellNotifierService sellNotifier() {
        return sellNotifier;
    }

    public int countChunkMinions(ChunkKey chunkKey) {
        Set<UUID> ids = actorIdsByChunk.get(chunkKey);
        return ids == null ? 0 : ids.size();
    }

    public Collection<MinionActor> chunkMinions(ChunkKey chunkKey) {
        Set<UUID> ids = actorIdsByChunk.get(chunkKey);
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<MinionActor> list = new ArrayList<>(ids.size());
        for (UUID id : ids) {
            MinionActor a = actorsById.get(id);
            if (a != null) {
                list.add(a);
            }
        }
        return list;
    }

    public RegionQuotaService regionQuotaService() {
        return regionQuotaService;
    }

    public int countAreaMinions(String worldName, int centerChunkX, int centerChunkZ, int radiusChunks) {
        if (worldName == null || radiusChunks < 0) {
            return 0;
        }
        int total = 0;
        for (int dx = -radiusChunks; dx <= radiusChunks; dx++) {
            for (int dz = -radiusChunks; dz <= radiusChunks; dz++) {
                Set<UUID> ids = actorIdsByChunk.get(new ChunkKey(worldName, centerChunkX + dx, centerChunkZ + dz));
                if (ids != null) {
                    total += ids.size();
                }
            }
        }
        return total;
    }

    public int resolveEffectiveRegionLimit(@Nullable Player player, @Nullable RegionIdentity region) {
        if (player != null && limitService.hasPermission(player, "aetherminions.bypass.limit")) {
            return Integer.MAX_VALUE;
        }
        int base = config.main().placeLimits().maxPerRegion();
        if (region != null) {
            var dynamic = regionQuotaService.resolveQuota(region, "minion_slots");
            if (dynamic.isPresent()) {
                int dyn = dynamic.getAsInt();
                if (dyn <= 0) {
                    return base > 0 ? base : Integer.MAX_VALUE;
                }
                return base > 0 ? Math.max(base, dyn) : dyn;
            }
        }
        return base <= 0 ? Integer.MAX_VALUE : base;
    }

    public void refreshRegionIndex() {
        regionQuotaService.invalidateProviders();
        if (!running.get()) return;
        // A provider can appear after the actors have loaded. Rebuild on provider changes,
        // never as a side effect of a placeholder lookup.
        scheduler.runGlobal(() -> {
            if (running.get()) actorsById.values().forEach(this::scheduleRegionIndex);
        });
    }

    private void scheduleRegionIndex(MinionActor actor) {
        Location location = actor.snapshot().position().toCenterLocation();
        if (location == null) return;
        scheduler.runHereOrAtLocation(location, () -> {
            if (!running.get() || actorsById.get(actor.id()) != actor) return;
            RegionIdentity region = regionQuotaService.resolveRegion(location);
            String next = region == null ? null : region.compositeKey();
            regionKeyByActorId.compute(actor.id(), (id, previous) -> {
                if (actorsById.get(id) != actor || java.util.Objects.equals(previous, next)) return previous;
                if (previous != null) removeIndex(actorIdsByRegion, previous, id);
                if (next != null) addIndex(actorIdsByRegion, next, id);
                return next;
            });
        });
    }

    public int countRegionMinions(RegionIdentity targetRegion, String worldName) {
        if (targetRegion == null || worldName == null) {
            return 0;
        }
        String targetKey = targetRegion.compositeKey();
        Set<UUID> indexed = actorIdsByRegion.get(targetKey);
        return indexed == null ? 0 : indexed.size();
    }

    public void onChunkLoaded(String worldName, int chunkX, int chunkZ) {
        ChunkKey key = new ChunkKey(worldName, chunkX, chunkZ);
        boolean catchup = config.main().gameplay().offlineCatchup().enabled();
        long now = System.currentTimeMillis();
        for (MinionActor actor : chunkMinions(key)) {
            scheduleRegionIndex(actor);
            actor.shard().execute(() -> {
                actor.setDormant(false);
                if (catchup) {
                    OfflineCatchupService.runForActor(actor, config, now);
                }
            });
        }
    }

    public void triggerOfflineCatchupForOwner(Player player) {
        if (!config.main().gameplay().offlineCatchup().enabled()) {
            return;
        }
        Set<UUID> owned = actorIdsByOwner.get(player.getUniqueId());
        if (owned == null || owned.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        java.util.concurrent.atomic.AtomicInteger totalItems = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger activeCount = new java.util.concurrent.atomic.AtomicInteger();
        java.util.concurrent.atomic.AtomicInteger pending = new java.util.concurrent.atomic.AtomicInteger(owned.size());
        for (UUID id : owned) {
            MinionActor actor = actorsById.get(id);
            if (actor == null) {
                pending.decrementAndGet();
                continue;
            }
            actor.shard().execute(() -> {
                int produced = OfflineCatchupService.runForActor(actor, config, now);
                if (produced > 0) {
                    totalItems.addAndGet(produced);
                    activeCount.incrementAndGet();
                }
                if (pending.decrementAndGet() == 0 && totalItems.get() > 0
                    && config.main().gameplay().offlineCatchup().notifyOwner()) {
                    scheduler.runForEntity(player, () -> {
                        if (player.isOnline()) {
                            config.messages().send(
                                player,
                                "minion.offline-catchup-summary",
                                MessageBundle.unparsed("minions", String.valueOf(activeCount.get())),
                                MessageBundle.unparsed("items", String.valueOf(totalItems.get()))
                            );
                        }
                    }, null);
                }
            });
        }
    }

    public void onChunkUnloaded(String worldName, int chunkX, int chunkZ) {
        ChunkKey key = new ChunkKey(worldName, chunkX, chunkZ);
        for (MinionActor actor : chunkMinions(key)) {
            actor.shard().execute(() -> actor.setDormant(true));
        }
    }

    @Override
    public WorthService worth() {
        return worthService;
    }

    @Override
    public StaticMinionSpatialIndex spatialIndex() {
        return spatialIndex;
    }

    @Override
    public PacketDispatcher packetDispatcher() {
        return packetDispatcher;
    }

    @Override
    public PacketInteractionRouter<UUID> interactionRouter() {
        return interactionRouter;
    }

    @Override
    public SkinService skinService() {
        return skinService;
    }

    @Override
    public PacketItemFactory itemFactory() {
        return itemFactory;
    }

    @Override
    public OnlineOwnerRegistry onlineOwners() {
        return onlineOwners;
    }

    @Override
    public LoadedChunkRegistry loadedChunks() {
        return loadedChunks;
    }

    @Override
    public void emitParticles(UUID minionId, @Nullable String particleName, List<BlockPos> points, int count) {
        Collection<User> viewers = spatialIndex.viewersOf(minionId);
        if (!viewers.isEmpty() && particleName != null && !points.isEmpty()) {
            particleEmitter.emitAtBlocks(viewers, particleName, points, count);
        }
    }

    @Override
    public void refreshHologramViewers(MinionSceneNode node) {
        Collection<User> holoViewers = spatialIndex.hologramViewersOf(node.minionId());
        if (holoViewers.isEmpty()) {
            return;
        }
        List<PacketWrapper<?>> packets = new ArrayList<>(2);
        node.hologram().appendDirtyPackets(packets);
        if (node.isAlertIconVisible()) {
            node.alertIcon().appendDirtyPackets(packets);
        }
        if (!packets.isEmpty()) {
            packetDispatcher.broadcastSharedBatch(holoViewers, packets);
        }
    }

    @Override
    public void syncModelReplacement(MinionSceneNode node, int oldPrimaryId, @Nullable ShardedEventLoop shard) {
        spatialIndex.syncNodeModelReplacement(node, oldPrimaryId, shard);
    }

    @Override
    public void syncHologramToggle(MinionSceneNode node) {
        spatialIndex.syncHologramVisibilityToggle(node);
    }

    @Override
    public void syncAlertIconToggle(MinionSceneNode node) {
        spatialIndex.syncAlertIconToggle(node);
    }

    @Override
    public void sendNodeUpdatePackets(UUID minionId, List<PacketWrapper<?>> packets) {
        if (packets.isEmpty()) {
            return;
        }
        Collection<User> viewers = spatialIndex.viewersOf(minionId);
        if (!viewers.isEmpty()) {
            packetDispatcher.broadcastSharedBatch(viewers, packets);
        }
    }

    @Override
    public void dispatchEvent(Event event) {
        if (Bukkit.getServer() != null && plugin.isEnabled()) {
            Bukkit.getPluginManager().callEvent(event);
        }
    }

    @Override
    public void appendLog(MinionLogEntry entry) {
        if (entry != null && config.main().gameplay().enableAuditLogs()) {
            storage.appendLogs(List.of(entry)).whenComplete((_, failure) -> {
                if (failure != null) plugin.getSLF4JLogger().warn("Cannot append minion audit entry", failure);
            });
        }
    }

    @Override
    public void markDirty(UUID minionId) {
        markDirty(minionId, MinionStorage.DIRTY_ALL);
    }

    @Override
    public void markDirty(UUID minionId, int dirtyMask) {
        int bits = dirtyMask == 0 ? MinionStorage.DIRTY_CORE : dirtyMask;
        dirtyMasks.markDirty(minionId, bits);
    }

    @Override
    public void notifyOwner(UUID ownerId, String messageKey, TagResolver... resolvers) {
        if (Bukkit.getServer() == null) {
            return;
        }
        Player owner = Bukkit.getPlayer(ownerId);
        if (owner != null) {
            scheduler.runForEntity(owner, () -> {
                if (owner.isOnline()) config.messages().send(owner, messageKey, resolvers);
            }, null);
        }
    }

    @Override
    public Collection<MinionActor> worldMinions(String worldName) {
        Set<UUID> ids = actorIdsByWorld.get(worldName.toLowerCase(Locale.ROOT));
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<MinionActor> list = new ArrayList<>(ids.size());
        for (UUID id : ids) {
            MinionActor a = actorsById.get(id);
            if (a != null) {
                list.add(a);
            }
        }
        return list;
    }

    @Override
    public void deliverFeedPulse(MinionActor target, UUID sourceMinionId, int hungerAmount) {
        target.shard().execute(() -> target.applyFeedPulse(hungerAmount, sourceMinionId));
    }
}
