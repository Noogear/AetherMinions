package com.aether.minions.runtime;

import com.aether.database.DirtyMaskBatcher;
import com.aether.loop.GroupBackoffScheduler;
import com.aether.hook.economy.VaultEconomyBridge;
import com.aether.hook.placeholder.ModularPlaceholderBridge;
import com.aether.hook.skin.SkinService;
import com.aether.hook.stacker.RoseStackerBridge;
import com.aether.item.CustomBlockRegistry;
import com.aether.item.CustomItemRegistry;
import com.aether.item.GuiItems;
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
import com.aether.text.placeholder.ExternalPlaceholderBackend;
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
import org.bukkit.OfflinePlayer;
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
import java.util.concurrent.ConcurrentLinkedQueue;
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
    private final VaultEconomyBridge economyBridge;
    private volatile @Nullable AutoCloseable economyListenerHandle;
    private final WorthService worthService;
    private final ProtectionService protectionService;
    private final RegionQuotaService regionQuotaService;
    private final LimitService limitService;
    private final @Nullable com.aether.hook.permission.UnifiedPermissionService unifiedPermissions;
    private final ModularPlaceholderBridge placeholderBridge;
    private volatile @Nullable AutoCloseable placeholderHandle;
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

    private final ConcurrentLinkedQueue<MinionLogEntry> pendingLogs = new ConcurrentLinkedQueue<>();
    private final Cache<UUID, UUID> pendingChestLinks = Caffeine.newBuilder()
            .maximumSize(4_096)
            .expireAfterWrite(Duration.ofSeconds(15))
            .build();
    private final Cache<UUID, List<MinionSnapshot>> sortedPapiCache = Caffeine.newBuilder()
            .maximumSize(4_096)
            .expireAfterWrite(Duration.ofMillis(500))
            .build();

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean flushing = new AtomicBoolean(false);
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
        com.aether.text.AetherText.setPlugin(plugin);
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
        this.economyBridge = new VaultEconomyBridge();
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
        this.placeholderBridge = createPlaceholderBridge();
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
            .thenAccept(loaded -> {
                for (MinionStorage.StoredMinion stored : loaded) {
                    materializeStoredMinion(stored);
                }
                for (Player p : Bukkit.getOnlinePlayers()) {
                    skinService.cachePlayerTextures(p);
                }
                plugin.getSLF4JLogger().info("已加载 " + loaded.size() + " 个工偶实例，分片工作线程数: " + shardGroup.shardCount());
            })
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

    public CompletableFuture<Void> flushDirtyAndLogsAsync() {
        if (!flushing.compareAndSet(false, true)) {
            return CompletableFuture.completedFuture(null);
        }
        List<MinionStorage.StoredMinion> toSave = drainDirtySnapshots();
        List<MinionLogEntry> toLog = drainPendingLogs();
        if (toSave.isEmpty() && toLog.isEmpty()) {
            flushing.set(false);
            return CompletableFuture.completedFuture(null);
        }

        CompletableFuture<Void> saveFuture = toSave.isEmpty() ? CompletableFuture.completedFuture(null)
                : storage.saveBatch(toSave).whenComplete((ignored, error) -> {
                    if (error != null) {
                        for (var snapshot : toSave) {
                            if (actorsById.containsKey(snapshot.id())) {
                                dirtyMasks.markDirty(snapshot.id(), snapshot.dirtyMask());
                            }
                        }
                    }
                });
        CompletableFuture<Void> logFuture = toLog.isEmpty() ? CompletableFuture.completedFuture(null) : storage.appendLogs(toLog);
        return CompletableFuture.allOf(saveFuture, logFuture)
            .whenComplete((v, err) -> {
                flushing.set(false);
                flushTicksCounter.incrementAndGet();
                if (err != null) {
                    plugin.getSLF4JLogger().warn("异步保存工偶数据时发生异常", err);
                }
            });
    }

    public void shutdown() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        sellNotifier.stop();
        try {
            // Capture every actor state synchronously before stopping shards so nothing is lost.
            List<MinionStorage.StoredMinion> finalSnapshots = new ArrayList<>(actorsById.size());
            for (MinionActor actor : actorsById.values()) {
                finalSnapshots.add(actor.toStoredMinion());
            }
            List<MinionLogEntry> finalLogs = drainPendingLogs();
            CompletableFuture<Void> saveAll = finalSnapshots.isEmpty()
                ? CompletableFuture.completedFuture(null)
                : storage.saveBatch(finalSnapshots);
            CompletableFuture<Void> logAll = finalLogs.isEmpty()
                ? CompletableFuture.completedFuture(null)
                : storage.appendLogs(finalLogs);
            CompletableFuture.allOf(saveAll, logAll).get(8, TimeUnit.SECONDS);
        } catch (Throwable ex) {
            plugin.getSLF4JLogger().warn("停服刷新数据库超时或失败", ex);
        }

        tickHandles.values().forEach(ShardedEventLoop.TickHandle::cancel);
        scheduler.cancelAll();
        regionDispatcher.shutdown();
        if (economyListenerHandle != null) {
            try {
                economyListenerHandle.close();
            } catch (Exception ignored) {
            }
            economyListenerHandle = null;
        }
        if (unifiedPermissions != null) {
            try {
                unifiedPermissions.close();
            } catch (Exception ignored) {
            }
        }
        closePlaceholderHandle();
        GuiItems.setExternalPlaceholderBackend(plugin, null);
        config.messages().setExternalPlaceholderBackend(null);
        ModularPlaceholderBridge.detachExternalEngine(plugin);
        interactionRouter.close();
        spatialIndex.clearAll();
        actorsById.clear();
        actorIdsByOwner.clear();
        actorIdsByWorld.clear();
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
        Set<UUID> ownerSet = actorIdsByOwner.get(snap.ownerId());
        if (ownerSet != null) {
            ownerSet.remove(minionId);
        }
        Set<UUID> worldSet = actorIdsByWorld.get(snap.position().world().toLowerCase(Locale.ROOT));
        if (worldSet != null) {
            worldSet.remove(minionId);
        }
        Set<UUID> chunkSet = actorIdsByChunk.get(new ChunkKey(snap.position().world(), snap.position().chunkX(), snap.position().chunkZ()));
        if (chunkSet != null) {
            chunkSet.remove(minionId);
        }
        String regionKey = regionKeyByActorId.remove(minionId);
        if (regionKey != null) {
            Set<UUID> regSet = actorIdsByRegion.get(regionKey);
            if (regSet != null) {
                regSet.remove(minionId);
            }
        }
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
        storage.deleteMinion(minionId);
        return true;
    }

    public boolean deleteMinion(UUID minionId) {
        return removeAndDestroyMinion(minionId, null, null, null);
    }

    public void reloadAll() {
        config.reload();
        regionQuotaService.invalidateProviders();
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
        if (hooks.vaultEnabled()) {
            if (economyListenerHandle == null) {
                economyListenerHandle = economyBridge.bindDynamic(plugin, plugin.getSLF4JLogger());
            }
        } else {
            if (economyListenerHandle != null) {
                try {
                    economyListenerHandle.close();
                } catch (Exception ignored) {
                }
                economyListenerHandle = null;
            }
            economyBridge.reset();
        }

        ExternalPlaceholderBackend extBackend = hooks.parseExternalPlaceholders()
            ? ModularPlaceholderBridge.attachExternalEngine(plugin)
            : null;
        config.messages().setExternalPlaceholderBackend(extBackend);
        GuiItems.setExternalPlaceholderBackend(plugin, extBackend);
        if (!hooks.parseExternalPlaceholders()) {
            ModularPlaceholderBridge.detachExternalEngine(plugin);
        }

        if (hooks.placeholderApiEnabled()) {
            if (placeholderHandle == null) {
                placeholderHandle = placeholderBridge.attachToPlugin(plugin);
            }
        } else {
            closePlaceholderHandle();
        }
    }

    private synchronized void closePlaceholderHandle() {
        AutoCloseable handle = placeholderHandle;
        placeholderHandle = null;
        if (handle != null) {
            try {
                handle.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static final java.util.Comparator<MinionSnapshot> INDEXED_PAPI_ORDER = java.util.Comparator
        .comparing(MinionSnapshot::jobId)
        .thenComparing(MinionSnapshot::displayName)
        .thenComparing(MinionSnapshot::id);

    private ModularPlaceholderBridge createPlaceholderBridge() {
        ModularPlaceholderBridge bridge = new ModularPlaceholderBridge(
            "aetherminions", "AetherMinions", plugin.getPluginMeta().getVersion());
        bridge.setRootResolver(this::resolvePlaceholder);
        bridge.setOutboundCacheTtlMs(3_000L);
        bridge.registerPlaceholderDocs(List.of(
            "%aetherminions_total_count%",
            "%aetherminions_total_stats%",
            "%aetherminions_total_stored%",
            "%aetherminions_limit%",
            "%aetherminions_remaining_limit%",
            "%aetherminions_island_count%",
            "%aetherminions_island_limit%",
            "%aetherminions_paused_count%",
            "%aetherminions_count_<job>%",
            "%aetherminions_minion_<index>_<field>%",
            "%aetherminions_nearest_<field>%"
        ));
        return bridge;
    }

    public void invalidatePlayerPapiCaches(UUID playerId) {
        if (playerId == null) {
            return;
        }
        sortedPapiCache.invalidate(playerId);
        placeholderBridge.invalidatePlayerCache(playerId);
    }

    public @Nullable String resolvePlaceholder(@Nullable OfflinePlayer offlinePlayer, String params) {
        if (offlinePlayer == null || params == null || params.isEmpty()) {
            return "";
        }
        String key = normalizePapiKey(params);
        if (key.isEmpty()) {
            return "";
        }
        UUID ownerId = offlinePlayer.getUniqueId();

        if ("total_count".equals(key)) {
            return String.valueOf(countOwnerMinions(ownerId, null));
        }
        if ("island_count".equals(key)) {
            Player online = offlinePlayer.getPlayer();
            if (online == null) {
                return "0";
            }
            RegionIdentity region = regionQuotaService.resolveRegion(online.getLocation());
            return region == null ? "0" : String.valueOf(countRegionMinions(region, online.getWorld().getName()));
        }
        if ("island_limit".equals(key)) {
            Player online = offlinePlayer.getPlayer();
            if (online == null) {
                return config.messages().raw("ui-labels.infinity-text");
            }
            RegionIdentity region = regionQuotaService.resolveRegion(online.getLocation());
            int cap = resolveEffectiveRegionLimit(online, region);
            return cap == Integer.MAX_VALUE ? config.messages().raw("ui-labels.infinity-text") : String.valueOf(cap);
        }
        if ("paused_count".equals(key)) {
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
        }
        if ("total_stats".equals(key)) {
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
        }
        if ("total_stored".equals(key)) {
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
        }
        if ("limit".equals(key)) {
            Player online = offlinePlayer.getPlayer();
            if (online == null) {
                return String.valueOf(config.main().placeLimits().defaultLimit());
            }
            int max = limitService.maxPlaceable(online);
            return max == Integer.MAX_VALUE ? config.messages().raw("ui-labels.infinity-text") : String.valueOf(max);
        }
        if ("remaining_limit".equals(key)) {
            Player online = offlinePlayer.getPlayer();
            if (online == null) {
                return "0";
            }
            int max = limitService.maxPlaceable(online);
            if (max == Integer.MAX_VALUE) {
                return config.messages().raw("ui-labels.infinity-text");
            }
            return String.valueOf(Math.max(0, max - countOwnerMinions(ownerId, null)));
        }
        if (key.startsWith("count_")) {
            return String.valueOf(countOwnerMinions(ownerId, key.substring("count_".length())));
        }
        if (key.startsWith("minion_")) {
            String rest = key.substring("minion_".length());
            int sep = rest.indexOf('_');
            if (sep > 0 && sep + 1 < rest.length()) {
                try {
                    int index = Integer.parseInt(rest.substring(0, sep));
                    String field = rest.substring(sep + 1);
                    if (index >= 1) {
                        List<MinionSnapshot> sorted = sortedSnapshotsByOwnerCached(ownerId);
                        if (index <= sorted.size()) {
                            return resolveSnapshotField(sorted.get(index - 1), field);
                        }
                    }
                    return papiEmptySentinel();
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (key.startsWith("nearest_")) {
            Player online = offlinePlayer.getPlayer();
            BlockPos origin = resolvePlayerPosSafely(ownerId, online);
            if (origin == null) {
                return papiEmptySentinel();
            }
            MinionSnapshot nearest = findNearestSnapshotForOwner(ownerId, origin);
            return nearest == null ? papiEmptySentinel() : resolveSnapshotField(nearest, key.substring("nearest_".length()));
        }
        return null;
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
        if (online == null) {
            return null;
        }
        if (Bukkit.getServer() == null) {
            return BlockPos.of(online.getLocation());
        }
        boolean safe;
        try {
            safe = Bukkit.isOwnedByCurrentRegion(online);
        } catch (Throwable ignored) {
            safe = Bukkit.isPrimaryThread();
        }
        return safe ? BlockPos.of(online.getLocation()) : null;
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

    private static String normalizePapiKey(String raw) {
        int len = raw.length();
        int start = 0;
        int end = len;
        while (start < end && raw.charAt(start) <= ' ') {
            start++;
        }
        while (end > start && raw.charAt(end - 1) <= ' ') {
            end--;
        }
        if (start == end) {
            return "";
        }
        boolean needsLower = false;
        for (int i = start; i < end; i++) {
            char c = raw.charAt(i);
            if ((c >= 'A' && c <= 'Z') || c > 127) {
                needsLower = true;
                break;
            }
        }
        if (!needsLower) {
            return (start == 0 && end == len) ? raw : raw.substring(start, end);
        }
        String trimmed = (start == 0 && end == len) ? raw : raw.substring(start, end);
        return trimmed.toLowerCase(Locale.ROOT);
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
            if (!economyBridge.isAvailable() || !economyBridge.withdraw(player, cost)) {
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
        actorIdsByOwner.computeIfAbsent(stored.ownerId(), ignored -> ConcurrentHashMap.newKeySet()).add(stored.id());
        actorIdsByWorld.computeIfAbsent(stored.position().world().toLowerCase(Locale.ROOT), ignored -> ConcurrentHashMap.newKeySet()).add(stored.id());
        actorIdsByChunk.computeIfAbsent(new ChunkKey(stored.position().world(), stored.position().chunkX(), stored.position().chunkZ()), ignored -> ConcurrentHashMap.newKeySet()).add(stored.id());
        Location storedLoc = stored.position().toCenterLocation();
        if (storedLoc != null) {
            RegionIdentity region = regionQuotaService.resolveRegion(storedLoc);
            if (region != null) {
                String rKey = region.compositeKey();
                regionKeyByActorId.put(stored.id(), rKey);
                actorIdsByRegion.computeIfAbsent(rKey, ignored -> ConcurrentHashMap.newKeySet()).add(stored.id());
            }
        }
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

    private List<MinionStorage.StoredMinion> drainDirtySnapshots() {
        List<MinionStorage.StoredMinion> out = new ArrayList<>();
        dirtyMasks.drain(200).forEach((id, mask) -> {
            MinionActor actor = actorsById.get(id);
            if (actor != null) {
                out.add(actor.toStoredMinion(mask));
            }
        });
        return out;
    }

    private List<MinionLogEntry> drainPendingLogs() {
        List<MinionLogEntry> logs = new ArrayList<>();
        MinionLogEntry entry;
        while ((entry = pendingLogs.poll()) != null) {
            logs.add(entry);
        }
        return logs;
    }

    public @Nullable MinionActor actor(UUID id) {
        return actorsById.get(id);
    }

    public @Nullable UUID actorIdAt(BlockPos pos) {
        return actorIdByPos.get(pos);
    }

    public boolean hasMinionWithinDistance(BlockPos target, double minDistance) {
        if (target == null || minDistance <= 0.0) {
            return false;
        }
        double minDistSq = minDistance * minDistance;
        for (MinionActor actor : worldMinions(target.world())) {
            if (actor.snapshot().position().distanceSquared(target) < minDistSq) {
                return true;
            }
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

    public int countRegionMinions(RegionIdentity targetRegion, String worldName) {
        if (targetRegion == null || worldName == null) {
            return 0;
        }
        String targetKey = targetRegion.compositeKey();
        Set<UUID> indexed = actorIdsByRegion.get(targetKey);
        if (indexed != null && !indexed.isEmpty()) {
            return indexed.size();
        }
        int count = 0;
        for (MinionActor actor : worldMinions(worldName)) {
            Location loc = actor.snapshot().position().toCenterLocation();
            if (loc == null) continue;
            RegionIdentity resolved = regionQuotaService.resolveRegion(loc);
            if (resolved != null && targetKey.equals(resolved.compositeKey())) {
                regionKeyByActorId.putIfAbsent(actor.id(), targetKey);
                actorIdsByRegion.computeIfAbsent(targetKey, ignored -> ConcurrentHashMap.newKeySet()).add(actor.id());
                count++;
            }
        }
        return count;
    }

    public void onChunkLoaded(String worldName, int chunkX, int chunkZ) {
        ChunkKey key = new ChunkKey(worldName, chunkX, chunkZ);
        boolean catchup = config.main().gameplay().offlineCatchup().enabled();
        long now = System.currentTimeMillis();
        for (MinionActor actor : chunkMinions(key)) {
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
    public VaultEconomyBridge economy() {
        return economyBridge;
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
            pendingLogs.offer(entry);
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
        if (owner != null && owner.isOnline()) {
            config.messages().send(owner, messageKey, resolvers);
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
