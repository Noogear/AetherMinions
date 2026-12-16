package com.aether.minions.runtime;

import com.aether.config.paper.MessageBundle;
import com.aether.hook.permission.UnifiedPermissionService;
import com.aether.hook.skin.SkinService;
import com.aether.hook.stacker.RoseStackerBridge;
import com.aether.item.CustomBlockRegistry;
import com.aether.item.CustomItemRegistry;
import com.aether.item.GuiItemSpec;
import com.aether.kernel.ReloadCoordinator;
import com.aether.kernel.ReloadPrepared;
import com.aether.kernel.ReloadReport;
import com.aether.loop.BackgroundIoExecutor;
import com.aether.loop.ShardedEventLoop;
import com.aether.loop.ShardedEventLoopGroup;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.EntityModelType;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.CosmeticsConfig;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.MinionDisplaySpec;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.hook.AetherChestsBridge;
import com.aether.minions.hook.LimitService;
import com.aether.minions.hook.MachineDeposits;
import com.aether.minions.hook.WorthService;
import com.aether.minions.job.JobRegistry;
import com.aether.minions.job.JobServices;
import com.aether.minions.packet.MinionSceneNode;
import com.aether.minions.packet.StaticMinionSpatialIndex;
import com.aether.minions.service.MinionServiceImpl;
import com.aether.minions.storage.MinionStorage;
import com.aether.minions.storage.SqlMinionStorage;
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
import com.aether.runtime.PlayerIdentityCache;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.ChunkKey;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import com.aether.runtime.spatial.RegionWorkDispatcher;
import com.aether.runtime.tx.TransactionGate;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Central lifecycle facade wiring sharded actors, SQLite WAL persistence, pure-packet spatial
 * scene graphs, Folia region dispatchers, integration bridges, and two-phase atomic hot reload.
 */
public final class MinionRuntime implements JobServices {

    /** Permission that skips every protection probe. */
    public static final String BYPASS_PROTECTION_PERMISSION = "aetherminions.bypass.protection";

    @FunctionalInterface
    public interface ToolWearListener {
        boolean update(UUID id, @Nullable ItemStack previous, @Nullable ItemStack updated);
    }

    private final Plugin plugin;
    private final ReloadCoordinator reloadCoordinator;
    private final AetherScheduler scheduler;
    private final PluginConfig config;
    private final BackgroundIoExecutor ioExecutor;
    private final MinionStorage storage;
    private final LoadedChunkRegistry loadedChunks;
    private final OnlineOwnerRegistry onlineOwners;
    private final PlayerIdentityCache playerIdentityCache;
    private final TransactionGate transactions;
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
    private final @Nullable UnifiedPermissionService unifiedPermissions;
    private final JobRegistry jobRegistry;
    private final ShardedEventLoopGroup shardGroup;
    private final SellNotifierService sellNotifier;

    private final MinionSpatialRegistry spatialRegistry;
    private final MinionPlaceholderRegistrar placeholderRegistrar;
    private final MinionLifecycleCoordinator lifecycle;

    private final Cache<UUID, UUID> pendingChestLinks = Caffeine.newBuilder()
        .maximumSize(4_096)
        .expireAfterWrite(Duration.ofSeconds(15))
        .build();

    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean stopped = new AtomicBoolean(false);

    private volatile ToolWearListener toolWearListener = (id, previous, updated) -> true;
    private volatile PacketInteractionRouter.ClickHandler<UUID> clickOpenHandler = (p, id, sneak, action) -> {};

    public MinionRuntime(Plugin plugin) {
        this(plugin, null);
    }

    public MinionRuntime(Plugin plugin, @Nullable ReloadCoordinator kernelReloader) {
        this.plugin = plugin;
        boolean localReloader = kernelReloader == null;
        this.reloadCoordinator = localReloader ? new ReloadCoordinator() : kernelReloader;
        this.scheduler = new AetherScheduler(plugin);
        this.config = new PluginConfig(plugin);
        MainConfig main = config.main();

        this.ioExecutor = new BackgroundIoExecutor("AetherMinions-IO");
        this.storage = new SqlMinionStorage(plugin.getDataFolder(), main.database(), ioExecutor);
        this.loadedChunks = LoadedChunkRegistry.sharedOrLocal(plugin);
        this.onlineOwners = new OnlineOwnerRegistry();
        this.playerIdentityCache = PlayerIdentityCache.sharedOrLocal(plugin);
        this.transactions = new TransactionGate();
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
        configureProtection(main);
        this.regionQuotaService = Bukkit.getServer() != null ? RegionQuotaService.shared(plugin) : new RegionQuotaService();
        this.unifiedPermissions = Bukkit.getServer() != null ? UnifiedPermissionService.shared(plugin) : null;
        this.limitService = new LimitService(config, unifiedPermissions);
        this.spatialRegistry = new MinionSpatialRegistry();
        this.placeholderRegistrar = new MinionPlaceholderRegistrar(
            plugin, config, spatialRegistry, regionQuotaService, limitService, spatialIndex, this
        );
        this.lifecycle = new MinionLifecycleCoordinator(this, spatialRegistry);
        this.spatialIndex.setOnFirstHologramViewerEnter(this::onFirstHologramViewerEnter);
        if (this.unifiedPermissions != null) {
            this.unifiedPermissions.onPermissionRecalculate(plugin, this::invalidatePlayerPapiCaches);
        }
        this.jobRegistry = new JobRegistry();
        this.sellNotifier = new SellNotifierService(plugin, config);
        this.shardGroup = PacketDispatcher.eventLoops(plugin, main.performance().workerThreads());
        if (localReloader) {
            this.reloadCoordinator.register("runtime", this::prepareReload);
        }
    }

    private void configureProtection(MainConfig main) {
        protectionService.configure(main.protection().toProtectionConfig());
        protectionService.excludePlugin("CraftEngine");
        protectionService.excludePlugin(AetherChestsBridge.PLUGIN_NAME);
    }

    public void setToolWearListener(ToolWearListener listener) {
        this.toolWearListener = listener;
    }

    @Override
    public boolean syncToolWear(UUID id, @Nullable ItemStack previous, @Nullable ItemStack updated) {
        return toolWearListener.update(id, previous, updated);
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
        lifecycle.schedulePeriodicFlush(primary, running);
        scheduler.runGlobalTimer(_ -> lifecycle.advanceSaleRetries(), 20L, 20L);
        return lifecycle.loadAndBootstrapStorage(running);
    }

    public CompletableFuture<Void> flushDirtyAndLogsAsync() {
        return lifecycle.flushDirtyAndLogsAsync(running);
    }

    public void shutdown() {
        if (!stopped.compareAndSet(false, true)) return;
        CompletableFuture<Void> previous = lifecycle.stopAndCapturePreviousFlush(running);
        sellNotifier.stop();
        scheduler.cancelAll();
        regionDispatcher.shutdown();
        lifecycle.cancelTicksAndFlushFinal(previous);

        transactions.close();
        interactionRouter.close();
        spatialIndex.clearAll();
        spatialRegistry.clear();
        lifecycle.clearState();
        storage.close();
        ioExecutor.shutdownAndAwait(3000L);
    }

    /** Executes two-phase atomic hot reload through {@link ReloadCoordinator}. */
    public ReloadReport reloadAll() {
        return reloadCoordinator.reloadSync();
    }

    /** Executes two-phase atomic hot reload asynchronously on the plugin's IO executor. */
    public CompletableFuture<ReloadReport> reloadAsync() {
        return reloadCoordinator.reloadAsync(ioExecutor);
    }

    public ReloadCoordinator reloadCoordinator() {
        return reloadCoordinator;
    }

    /** Two-phase reload participant wired into {@link ReloadCoordinator}. */
    public ReloadPrepared prepareReload() {
        ReloadPrepared configPrepared = config.prepareReload();
        return ReloadPrepared.of(
            () -> {
                configPrepared.commit();
                MainConfig main = config.main();
                configureProtection(main);
                reconcileHooks();
                regionDispatcher.setMaxActionsPerChunkDrain(main.performance().regionBudgetPerChunk());
                applySpatialPerformance(main.performance());
                interactionRouter.setDebounceMs(main.performance().interactionDebounceMs());
                limitService.invalidateAll();
            },
            () -> {
                configPrepared.afterCommit();
                refreshRegionIndex();
                CustomItemRegistry.invalidateCache();
                CustomBlockRegistry.invalidateCache();
                RoseStackerBridge.invalidateCache();
                sellNotifier.start();
                skinService.clearCache();
                if (Bukkit.getServer() != null) {
                    scheduler.runGlobal(() -> {
                        for (Player p : Bukkit.getOnlinePlayers()) {
                            playerIdentityCache.record(p.getUniqueId(), p.getName());
                            scheduler.runForEntity(p, () -> skinService.cachePlayerTextures(p), null);
                        }
                    });
                }
                refreshCustomContent();
            }
        );
    }

    public void refreshCustomContent() {
        Runnable work = () -> {
            itemFactory.clearCache();
            prewarmCommonPacketItems();
            for (MinionActor actor : spatialRegistry.actors()) {
                actor.shard().execute(() -> {
                    actor.clearLinkedChestUnsellable();
                    actor.refreshAppearanceOnReload();
                });
            }
        };
        if (Bukkit.getServer() == null) {
            work.run();
        } else {
            scheduler.runGlobal(work);
        }
    }

    private void prewarmCommonPacketItems() {
        java.util.HashSet<GuiItemSpec> seen = new java.util.HashSet<>();
        MainConfig main = config.main();
        prewarmSpec(seen, main.defaultPlaceItem());
        MainConfig.HologramStyle style = main.hologram().style();
        prewarmSpec(seen, style.resolveAlertItemSpec("HUNGRY"));
        prewarmSpec(seen, style.resolveAlertItemSpec("PAUSED"));
        prewarmSpec(seen, style.resolveAlertItemSpec("STORAGE_FULL"));
        prewarmSpec(seen, style.hungryAlertIcon());
        prewarmSpec(seen, style.pausedAlertIcon());
        prewarmSpec(seen, style.fullAlertIcon());

        for (JobSpec job : config.jobs().values()) {
            prewarmSpec(seen, job.placeItemOverride());
            prewarmSpec(seen, job.baseModel().display() != null ? job.baseModel().display().displayItem() : null);
            prewarmJobArmor(seen, job.armor());
            for (JobSpec.JobLevelSpec level : job.allLevels().values()) {
                prewarmSpec(seen, level.handTool());
                JobSpec.LevelAppearanceStage appearance = level.appearance();
                if (appearance == null) continue;
                prewarmJobArmor(seen, appearance.armor());
                MinionDisplaySpec display = appearance.model() != null ? appearance.model().display() : null;
                if (display != null) prewarmSpec(seen, display.displayItem());
            }
        }

        for (CosmeticsConfig.SkinEntry skin : config.skinEntries().values()) {
            prewarmSpec(seen, skin.icon());
            if (skin.model() != null && skin.model().display() != null) {
                prewarmSpec(seen, skin.model().display().displayItem());
            }
            CosmeticsConfig.ArmorOverride armor = skin.armor();
            if (armor != null) {
                prewarmSpec(seen, armor.helmet());
                prewarmSpec(seen, armor.chestplate());
                prewarmSpec(seen, armor.leggings());
                prewarmSpec(seen, armor.boots());
                prewarmSpec(seen, armor.offHand());
            }
        }
    }

    private void prewarmJobArmor(java.util.Set<GuiItemSpec> seen, @Nullable JobSpec.ArmorSpec armor) {
        if (armor == null) return;
        prewarmSpec(seen, armor.helmet());
        prewarmSpec(seen, armor.chestplate());
        prewarmSpec(seen, armor.leggings());
        prewarmSpec(seen, armor.boots());
        prewarmSpec(seen, armor.offHand());
    }

    private void prewarmSpec(java.util.Set<GuiItemSpec> seen, @Nullable GuiItemSpec spec) {
        if (spec == null || !seen.add(spec)) return;
        try {
            itemFactory.toPacket(spec, (UUID) null, (String) null);
        } catch (RuntimeException ignored) {
        }
    }

    private void onFirstHologramViewerEnter(UUID minionId) {
        MinionActor actor = spatialRegistry.actor(minionId);
        if (actor == null) return;
        Runnable work = () -> {
            if (spatialRegistry.actor(minionId) == actor) {
                actor.onHologramViewerEnter();
            }
        };
        if (actor.shard().inEventLoop()) {
            work.run();
        } else {
            actor.shard().execute(work);
        }
    }

    public void reconcileHooks() {
        placeholderRegistrar.reconcileHooks(config.main().hooks());
    }

    @Override
    public void invalidatePlayerPapiCaches(UUID playerId) {
        placeholderRegistrar.invalidatePlayer(playerId);
    }

    public Map<String, Object> diagnosticsSnapshot() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("minions", spatialRegistry.size());
        out.put("shards", shardGroup.shardCount());
        out.put("chunkBuckets", spatialRegistry.chunkBucketCount());
        out.put("regionBuckets", spatialRegistry.regionBucketCount());
        out.put("flushCount", lifecycle.flushCount());
        out.put("identityCacheSize", playerIdentityCache.estimatedSize());
        out.put("txGates", transactions.snapshotAll().size());
        return out;
    }

    public boolean placeNewMinion(Player owner, MinionServiceImpl.PlaceItemPayload payload, BlockPos pos, MinionFacing facing) {
        return lifecycle.placeNewMinion(owner, payload, pos, facing, running);
    }

    public boolean removeAndDestroyMinion(UUID minionId, @Nullable UUID actorId, @Nullable String actorName, @Nullable MinionLogType reason) {
        return lifecycle.removeAndDestroyMinion(minionId, actorId, actorName, reason);
    }

    public boolean deleteMinion(UUID minionId) {
        return removeAndDestroyMinion(minionId, null, null, null);
    }

    public void startChestLink(UUID playerId, UUID minionId) { pendingChestLinks.put(playerId, minionId); }
    public void cancelChestLink(UUID playerId) { pendingChestLinks.invalidate(playerId); }
    public @Nullable UUID activeChestLinkMinion(UUID playerId) { return pendingChestLinks.getIfPresent(playerId); }

    public void updateOwnerName(UUID ownerId, String playerName) {
        playerIdentityCache.record(ownerId, playerName);
        Set<UUID> owned = spatialRegistry.ownerMinionIds(ownerId);
        for (UUID id : owned) {
            MinionActor actor = spatialRegistry.actor(id);
            if (actor != null) {
                actor.shard().execute(() -> actor.updateOwnerNameIfChanged(playerName));
            }
        }
    }

    public void teleportPlayerToMinion(Player player, UUID minionId) {
        lifecycle.teleportPlayerToMinion(player, minionId);
    }

    MinionSceneNode createSceneNode(MinionStorage.StoredMinion stored, EntityModelType initialModel) {
        return new MinionSceneNode(
            stored.id(), stored.position(), stored.facing(), initialModel,
            config.main().hologram().offsetY(), stored.settings().hologramEnabled(),
            entityIdAllocator, schemaRegistry
        );
    }

    EntityIdAllocator entityIdAllocator() { return entityIdAllocator; }

    private void applySpatialPerformance(MainConfig.PerformanceSettings perf) {
        spatialIndex.configurePerformance(
            perf.viewDistance(), perf.hologramViewDistance(),
            perf.entityMoveReconcileBlocks(), perf.hologramMoveReconcileBlocks(), perf.viewHysteresisBlocks()
        );
    }

    public void wakeActorAsync(UUID minionId) {
        MinionActor actor = spatialRegistry.actor(minionId);
        if (actor != null && actor.isDormant()) {
            actor.shard().execute(actor::wakeFromDormancy);
        }
    }

    public void wakeOwnerMinions(UUID ownerId) {
        for (UUID id : spatialRegistry.ownerMinionIds(ownerId)) {
            wakeActorAsync(id);
        }
    }

    @Override
    public void onActorDormancyChanged(UUID minionId, boolean dormant) {
        lifecycle.onActorDormancyChanged(minionId, dormant);
    }

    public void handleOwnerSkinUpdate(UUID ownerId) {
        skinService.invalidatePlayer(ownerId);
        for (UUID id : spatialRegistry.ownerMinionIds(ownerId)) {
            MinionActor actor = spatialRegistry.actor(id);
            if (actor != null) {
                actor.shard().execute(actor::refreshAppearanceOnReload);
            }
        }
    }

    public MinionSpatialRegistry spatialRegistry() { return spatialRegistry; }
    public @Nullable MinionActor actor(UUID id) { return spatialRegistry.actor(id); }
    public @Nullable UUID actorIdAt(BlockPos pos) { return spatialRegistry.actorIdAt(pos); }
    public boolean hasMinionWithinDistance(BlockPos target, double minDistance) { return spatialRegistry.hasMinionWithinDistance(target, minDistance); }
    public int countOwnerMinions(UUID ownerId, @Nullable String jobIdFilter) { return spatialRegistry.countOwnerMinions(ownerId, jobIdFilter); }
    public List<MinionSnapshot> snapshotsByOwner(UUID ownerId) { return spatialRegistry.snapshotsByOwner(ownerId); }
    public List<MinionSnapshot> allSnapshots() { return spatialRegistry.allSnapshots(); }
    public int countChunkMinions(ChunkKey chunkKey) { return spatialRegistry.countChunkMinions(chunkKey); }
    public Collection<MinionActor> chunkMinions(ChunkKey chunkKey) { return spatialRegistry.chunkMinions(chunkKey); }
    public int countAreaMinions(String worldName, int centerChunkX, int centerChunkZ, int radiusChunks) { return spatialRegistry.countAreaMinions(worldName, centerChunkX, centerChunkZ, radiusChunks); }
    public int countRegionMinions(RegionIdentity targetRegion, String worldName) { return spatialRegistry.countRegionMinions(targetRegion, worldName); }

    static <K> void addIndex(ConcurrentHashMap<K, Set<UUID>> index, K key, UUID id) {
        MinionSpatialRegistry.addIndex(index, key, id);
    }

    static <K> void removeIndex(ConcurrentHashMap<K, Set<UUID>> index, K key, UUID id) {
        MinionSpatialRegistry.removeIndex(index, key, id);
    }

    @Override
    public void scheduleSaleRetry(MinionActor actor, @Nullable UUID island, long seconds, long generation) {
        lifecycle.scheduleSaleRetry(actor, island, seconds, generation);
    }

    @Override
    public void cancelSaleRetry(UUID minionId) {
        lifecycle.cancelSaleRetry(minionId);
    }

    public void bankSpaceFreed(UUID islandId) {
        lifecycle.bankSpaceFreed(islandId);
    }

    public int resolveEffectiveRegionLimit(@Nullable Player player, @Nullable RegionIdentity region) {
        if (player != null && limitService.hasPermission(player, "aetherminions.bypass.limit")) {
            return Integer.MAX_VALUE;
        }
        int base = config.main().placeLimits().maxPerRegion();
        int resolved = regionQuotaService.resolveEffectiveCap(
            region, "minion_slots", Math.max(0, base), RegionQuotaService.CapMergeMode.MAX
        );
        return resolved <= 0 ? Integer.MAX_VALUE : resolved;
    }

    public void refreshRegionIndex() { lifecycle.refreshRegionIndex(running); }
    public void onChunkLoaded(String worldName, int chunkX, int chunkZ) { lifecycle.onChunkLoaded(worldName, chunkX, chunkZ, running); }
    public void onChunkUnloaded(String worldName, int chunkX, int chunkZ) { lifecycle.onChunkUnloaded(worldName, chunkX, chunkZ); }
    public void triggerOfflineCatchupForOwner(Player player) { lifecycle.triggerOfflineCatchupForOwner(player); }

    public MinionStorage storage() { return storage; }
    public LimitService limits() { return limitService; }
    public ShardedEventLoopGroup shardGroup() { return shardGroup; }
    public AetherScheduler scheduler() { return scheduler; }
    public BackgroundIoExecutor ioExecutor() { return ioExecutor; }
    public JobRegistry jobRegistry() { return jobRegistry; }
    public RegionQuotaService regionQuotaService() { return regionQuotaService; }

    @Override public Plugin plugin() { return plugin; }
    @Override public PluginConfig config() { return config; }
    @Override public RegionWorkDispatcher regionDispatcher() { return regionDispatcher; }
    @Override public ProtectionService protection() { return protectionService; }
    @Override public SellNotifierService sellNotifier() { return sellNotifier; }
    @Override public WorthService worth() { return worthService; }
    @Override public StaticMinionSpatialIndex spatialIndex() { return spatialIndex; }
    @Override public PacketDispatcher packetDispatcher() { return packetDispatcher; }
    @Override public PacketInteractionRouter<UUID> interactionRouter() { return interactionRouter; }
    @Override public SkinService skinService() { return skinService; }
    @Override public PacketItemFactory itemFactory() { return itemFactory; }
    @Override public OnlineOwnerRegistry onlineOwners() { return onlineOwners; }
    @Override public LoadedChunkRegistry loadedChunks() { return loadedChunks; }
    @Override public TransactionGate transactions() { return transactions; }
    @Override public PlayerIdentityCache playerIdentityCache() { return playerIdentityCache; }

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
        if (holoViewers.isEmpty()) return;
        List<PacketWrapper<?>> packets = new ArrayList<>(2);
        node.hologram().appendDirtyPackets(packets);
        if (node.isAlertIconVisible()) node.alertIcon().appendDirtyPackets(packets);
        if (!packets.isEmpty()) packetDispatcher.broadcastSharedBatch(holoViewers, packets);
    }

    @Override public void syncModelReplacement(MinionSceneNode node, int oldPrimaryId, @Nullable ShardedEventLoop shard) { spatialIndex.syncNodeModelReplacement(node, oldPrimaryId, shard); }
    @Override public void syncHologramToggle(MinionSceneNode node) { spatialIndex.syncHologramVisibilityToggle(node); }
    @Override public void syncAlertIconToggle(MinionSceneNode node) { spatialIndex.syncAlertIconToggle(node); }

    @Override
    public void sendNodeUpdatePackets(UUID minionId, List<PacketWrapper<?>> packets) {
        if (packets.isEmpty()) return;
        Collection<User> viewers = spatialIndex.viewersOf(minionId);
        if (!viewers.isEmpty()) packetDispatcher.broadcastSharedBatch(viewers, packets);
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

    @Override public void markDirty(UUID minionId) { markDirty(minionId, MinionStorage.DIRTY_ALL); }
    @Override public void markDirty(UUID minionId, int dirtyMask) { lifecycle.markDirty(minionId, dirtyMask); }

    @Override
    public void notifyOwner(UUID ownerId, String messageKey, TagResolver... resolvers) {
        if (Bukkit.getServer() == null) return;
        Player owner = Bukkit.getPlayer(ownerId);
        if (owner != null) {
            scheduler.runForEntity(owner, () -> {
                if (owner.isOnline()) config.messages().send(owner, messageKey, resolvers);
            }, null);
        }
    }

    @Override
    public Collection<MinionActor> worldMinions(String worldName) {
        return spatialRegistry.worldMinions(worldName);
    }

    @Override
    public void deliverFeedPulse(MinionActor target, UUID sourceMinionId, int hungerAmount) {
        target.shard().execute(() -> target.applyFeedPulse(hungerAmount, sourceMinionId));
    }
}
