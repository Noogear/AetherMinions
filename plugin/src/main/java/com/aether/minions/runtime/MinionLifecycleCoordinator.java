package com.aether.minions.runtime;

import com.aether.config.paper.MessageBundle;
import com.aether.database.DirtyMaskBatcher;
import com.aether.loop.GroupBackoffScheduler;
import com.aether.loop.ShardedEventLoop;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.event.MinionPlaceEvent;
import com.aether.minions.api.model.EntityModelType;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.packet.MinionSceneNode;
import com.aether.minions.service.MinionServiceImpl;
import com.aether.minions.storage.MinionStorage;
import com.aether.protection.RegionIdentity;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.ChunkKey;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates actor materialization, placement/removal lifecycle, periodic dirty persistence,
 * chunk dormancy/catchup, region index binding, and sale retry backoff for {@link MinionRuntime}.
 */
final class MinionLifecycleCoordinator {

    private record SaleRetry(MinionActor actor, long generation) {}

    private final MinionRuntime runtime;
    private final MinionSpatialRegistry registry;
    private final DirtyMaskBatcher<UUID> dirtyMasks = new DirtyMaskBatcher<>();
    private final ConcurrentHashMap<UUID, ShardedEventLoop.TickHandle> tickHandles = new ConcurrentHashMap<>();
    private final GroupBackoffScheduler<UUID, UUID, SaleRetry> saleRetries = new GroupBackoffScheduler<>();
    private final AtomicLong flushTicksCounter = new AtomicLong(0L);
    private CompletableFuture<Void> currentFlush = CompletableFuture.completedFuture(null);

    MinionLifecycleCoordinator(MinionRuntime runtime, MinionSpatialRegistry registry) {
        this.runtime = runtime;
        this.registry = registry;
    }

    CompletableFuture<Void> loadAndBootstrapStorage(AtomicBoolean running) {
        PluginConfig config = runtime.config();
        return runtime.storage().init()
            .thenCompose(_ -> {
                int retentionDays = config.main().gameplay().auditLogRetentionDays();
                if (retentionDays > 0) {
                    long cutoff = System.currentTimeMillis() - (retentionDays * 86_400_000L);
                    runtime.storage().pruneLogsOlderThan(cutoff).thenAccept(pruned -> {
                        if (pruned != null && pruned > 0) {
                            runtime.plugin().getSLF4JLogger().info("Pruned " + pruned + " expired audit log entries (retention=" + retentionDays + "d).");
                        }
                    });
                }
                int maxAuditRows = config.main().gameplay().auditLogMaxRows();
                if (maxAuditRows > 0) {
                    runtime.storage().pruneLogsExceedingRows(maxAuditRows).thenAccept(pruned -> {
                        if (pruned != null && pruned > 0) {
                            runtime.plugin().getSLF4JLogger().info("Pruned " + pruned + " excess audit log entries (max-rows=" + maxAuditRows + ").");
                        }
                    });
                }
                return runtime.storage().loadAll();
            })
            .thenAcceptAsync(loaded -> {
                if (!running.get()) return;
                for (MinionStorage.StoredMinion stored : loaded) {
                    materializeStoredMinion(stored, running);
                }
                for (Player p : Bukkit.getOnlinePlayers()) {
                    runtime.playerIdentityCache().record(p.getUniqueId(), p.getName());
                    runtime.scheduler().runForEntity(p, () -> runtime.skinService().cachePlayerTextures(p), null);
                }
                runtime.plugin().getSLF4JLogger().info("已加载 " + loaded.size() + " 个工偶实例，分片工作线程数: " + runtime.shardGroup().shardCount());
            }, runtime.scheduler()::runGlobal)
            .exceptionally(ex -> {
                runtime.plugin().getSLF4JLogger().error("AetherMinions 启动加载数据库失败", ex);
                return null;
            });
    }

    void teleportPlayerToMinion(Player player, UUID minionId) {
        MinionActor actor = registry.actor(minionId);
        if (actor == null) return;
        MinionSnapshot snap = actor.snapshot();
        BlockPos pos = snap.position();
        Location loc = pos.toCenterLocation();
        PluginConfig config = runtime.config();
        if (loc == null || loc.getWorld() == null) {
            config.messages().send(player, "teleport.world-missing", MessageBundle.unparsed("world", pos.world()));
            return;
        }
        double cost = config.main().gameplay().teleportPrice();
        String formattedCost = config.formatMoney(cost);
        if (cost > 0.0 && !player.hasPermission("aetherminions.bypass.teleportcost")) {
            if (!com.aether.minions.hook.MachineDeposits.chargePlayer(
                runtime.ledger(), player, pos, cost, com.aether.economy.ledger.TxChannel.MANUAL_GUI, "minion_teleport")) {
                config.messages().send(player, "teleport.no-money", MessageBundle.unparsed("price", formattedCost));
                return;
            }
        }
        player.teleportAsync(loc);
        config.messages().send(player, "teleport.success",
            MessageBundle.unparsed("name", snap.displayName()),
            MessageBundle.unparsed("price", formattedCost));
        config.playSound(player, "minion-rotated");
    }

    void schedulePeriodicFlush(ShardedEventLoop primary, AtomicBoolean running) {
        if (!running.get()) return;
        long intervalMs = Math.max(1000L, runtime.config().main().database().autoSaveIntervalTicks() * 50L);
        primary.scheduleDelayedMillis(() -> {
            if (!running.get()) return;
            flushDirtyAndLogsAsync(running);
            schedulePeriodicFlush(primary, running);
        }, intervalMs);
    }

    synchronized CompletableFuture<Void> flushDirtyAndLogsAsync(AtomicBoolean running) {
        if (!running.get() || !currentFlush.isDone()) return currentFlush.copy();
        var dirty = dirtyMasks.drain(200);
        if (dirty.isEmpty()) return CompletableFuture.completedFuture(null);
        currentFlush = MinionSnapshots.capture(registry.actorsMapView(), dirty)
            .thenCompose(runtime.storage()::saveBatch)
            .whenComplete((_, error) -> {
                flushTicksCounter.incrementAndGet();
                if (error != null) {
                    dirty.forEach((id, mask) -> {
                        if (registry.containsActor(id)) dirtyMasks.markDirty(id, mask);
                    });
                    runtime.plugin().getSLF4JLogger().warn("Cannot persist minion snapshots", error);
                }
            });
        return currentFlush.copy();
    }

    CompletableFuture<Void> stopAndCapturePreviousFlush(AtomicBoolean running) {
        synchronized (this) {
            running.set(false);
            return currentFlush;
        }
    }

    void cancelTicksAndFlushFinal(CompletableFuture<Void> previous) {
        tickHandles.values().forEach(ShardedEventLoop.TickHandle::cancel);
        try {
            var all = new HashMap<UUID, Integer>();
            registry.actorIds().forEach(id -> all.put(id, MinionStorage.DIRTY_ALL));
            var snapshots = MinionSnapshots.capture(registry.actorsMapView(), all);
            previous.handle((_, _) -> null)
                .thenCombine(snapshots, (_, rows) -> rows)
                .thenCompose(runtime.storage()::saveBatch)
                .get(10, TimeUnit.SECONDS);
        } catch (Exception error) {
            if (error instanceof InterruptedException) Thread.currentThread().interrupt();
            runtime.plugin().getSLF4JLogger().error("Final minion persistence failed", error);
        }
    }

    void clearState() {
        tickHandles.clear();
        saleRetries.clear();
        dirtyMasks.clear();
    }

    long flushCount() {
        return flushTicksCounter.get();
    }

    void advanceSaleRetries() {
        saleRetries.advanceOneTick(error -> runtime.plugin().getSLF4JLogger().warn("Minion sale retry failed", error));
    }

    boolean placeNewMinion(
        Player owner,
        MinionServiceImpl.PlaceItemPayload payload,
        BlockPos pos,
        MinionFacing facing,
        AtomicBoolean running
    ) {
        if (registry.containsPosition(pos)) return false;
        PluginConfig config = runtime.config();
        JobSpec job = config.job(payload.jobId());
        if (job == null) return false;
        JobSpec.JobLevelSpec lv = job.levelConfig(payload.level());
        MainConfig main = config.main();

        int initialHunger = payload.hunger() >= 0 ? Math.min(lv.maxHunger(), payload.hunger()) : lv.maxHunger();
        long initialStats = main.gameplay().keepStatsOnPickup() ? payload.stats() : 0L;
        int initialExp = payload.exp();
        String customName = payload.customName() != null && !payload.customName().isBlank()
            ? payload.customName()
            : job.customName();
        String normalizedCustomName = customName.replace("{player}", owner.getName()).replace("{owner}", owner.getName());

        MainConfig.DefaultSettings def = main.defaults();
        MinionSettings initialSettings = new MinionSettings(
            def.working(), def.hologramEnabled(), def.particleEnabled(), def.defaultParticle(), def.storageEnabled()
        );

        UUID id = UUID.randomUUID();
        int clampedLevel = Math.max(1, Math.min(job.maxLevel(), payload.level()));
        MinionSnapshot candidateSnapshot = new MinionSnapshot(
            id, owner.getUniqueId(), owner.getName(), job.id(), normalizedCustomName, pos, facing,
            clampedLevel, initialStats, initialExp, initialHunger, lv.maxHunger(), payload.skinId(),
            Set.of(), null, initialSettings, List.of(), lv.maxStorage(), 0, 1L
        );
        if (Bukkit.getServer() != null) {
            MinionPlaceEvent placeEvent = new MinionPlaceEvent(owner, candidateSnapshot);
            Bukkit.getPluginManager().callEvent(placeEvent);
            if (placeEvent.isCancelled()) return false;
        }

        MinionStorage.StoredMinion stored = new MinionStorage.StoredMinion(
            id, owner.getUniqueId(), owner.getName(), job.id(), normalizedCustomName, pos, facing,
            clampedLevel, initialStats, initialExp, initialHunger, payload.skinId(), null,
            initialSettings, Set.of(), List.of()
        );
        materializeStoredMinion(stored, running);
        markDirty(id, MinionStorage.DIRTY_ALL);
        runtime.invalidatePlayerPapiCaches(owner.getUniqueId());
        runtime.appendLog(new MinionLogEntry(id, owner.getUniqueId(), owner.getUniqueId(), owner.getName(), MinionLogType.PLACE, job.id(), System.currentTimeMillis()));
        return true;
    }

    boolean removeAndDestroyMinion(
        UUID minionId,
        @Nullable UUID actorId,
        @Nullable String actorName,
        @Nullable MinionLogType reason
    ) {
        MinionActor actor = registry.unregister(minionId);
        if (actor == null) return false;
        MinionSnapshot snap = actor.snapshot();
        runtime.invalidatePlayerPapiCaches(snap.ownerId());

        dirtyMasks.remove(minionId);
        ShardedEventLoop.TickHandle handle = tickHandles.remove(minionId);
        if (handle != null) {
            handle.cancel(actor.shard()::decrementAssignedLoad);
        }
        saleRetries.cancel(minionId);
        MinionSceneNode node = actor.sceneNode();
        if (node != null) {
            runtime.interactionRouter().unregisterAll(node.allEntityIds());
            runtime.spatialIndex().unregisterNode(minionId);
        }
        if (actorId != null && actorName != null && reason != null && runtime.config().main().gameplay().enableAuditLogs()) {
            runtime.appendLog(new MinionLogEntry(minionId, snap.ownerId(), actorId, actorName, reason, snap.jobId(), System.currentTimeMillis()));
        }
        synchronized (this) {
            currentFlush = currentFlush.handle((_, _) -> null)
                .thenCompose(_ -> runtime.storage().deleteMinion(minionId))
                .whenComplete((_, failure) -> {
                    if (failure != null) runtime.plugin().getSLF4JLogger().error("Cannot delete minion {}", minionId, failure);
                });
        }
        return true;
    }

    void materializeStoredMinion(MinionStorage.StoredMinion stored, AtomicBoolean running) {
        PluginConfig config = runtime.config();
        if (runtime.playerIdentityCache() != null) {
            runtime.playerIdentityCache().record(stored.ownerId(), stored.ownerName());
        }
        JobSpec job = config.job(stored.jobId());
        var strategy = runtime.jobRegistry().findOrDefault(job != null ? job.strategy() : stored.jobId());
        ShardedEventLoop shard = runtime.shardGroup().assignLeastLoaded();

        EntityModelType initialModel = job != null ? job.modelType() : EntityModelType.ARMOR_STAND;
        if (stored.skinId() != null) {
            var skinSpec = config.skins().get(stored.skinId().toLowerCase(Locale.ROOT));
            if (skinSpec != null) initialModel = skinSpec.modelType();
        }

        MinionSceneNode sceneNode = runtime.createSceneNode(stored, initialModel);
        MinionActor actor = new MinionActor(stored, strategy, shard, runtime, runtime.entityIdAllocator(), sceneNode);
        registry.register(actor);
        scheduleRegionIndex(actor, running);
        boolean initiallyDormant = config.main().performance().enableDormancy()
            && !runtime.loadedChunks().isLoaded(stored.position().world(), stored.position().chunkX(), stored.position().chunkZ());
        runtime.interactionRouter().registerAll(stored.id(), sceneNode.clickableEntityIds());
        tickHandles.put(stored.id(), shard.registerTickHandle(stored.id(), actor::onShardTick, initiallyDormant));
        if (initiallyDormant) {
            actor.setDormant(true);
        }
        runtime.spatialIndex().registerNode(sceneNode, shard);
    }

    void onActorDormancyChanged(UUID minionId, boolean dormant) {
        ShardedEventLoop.TickHandle handle = tickHandles.get(minionId);
        if (handle != null) {
            if (dormant) handle.pause();
            else handle.resume();
        }
    }

    void markDirty(UUID minionId, int dirtyMask) {
        dirtyMasks.markDirty(minionId, dirtyMask == 0 ? MinionStorage.DIRTY_CORE : dirtyMask);
    }

    void scheduleSaleRetry(MinionActor actor, @Nullable UUID island, long seconds, long generation) {
        if (registry.actor(actor.id()) == actor) {
            saleRetries.schedule(actor.id(), island, seconds, new SaleRetry(actor, generation),
                (id, retry) -> dispatchSaleRetry(id, retry, false));
            if (registry.actor(actor.id()) != actor) {
                saleRetries.cancel(actor.id());
            }
        }
    }

    void cancelSaleRetry(UUID minionId) {
        saleRetries.cancel(minionId);
    }

    void bankSpaceFreed(UUID islandId) {
        saleRetries.wakeGroup(islandId, (id, retry) -> dispatchSaleRetry(id, retry, true));
    }

    private void dispatchSaleRetry(UUID id, SaleRetry retry, boolean bankSpaceFreed) {
        MinionActor actor = retry.actor();
        actor.shard().execute(() -> {
            if (registry.actor(id) == actor) {
                actor.retrySale(retry.generation(), bankSpaceFreed);
            }
        });
    }

    void refreshRegionIndex(AtomicBoolean running) {
        runtime.regionQuotaService().invalidateProviders();
        if (!running.get()) return;
        runtime.scheduler().runGlobal(() -> {
            if (running.get()) registry.actors().forEach(a -> scheduleRegionIndex(a, running));
        });
    }

    void scheduleRegionIndex(MinionActor actor, AtomicBoolean running) {
        Location location = actor.snapshot().position().toCenterLocation();
        if (location == null) return;
        runtime.scheduler().runHereOrAtLocation(location, () -> {
            if (!running.get() || registry.actor(actor.id()) != actor) return;
            RegionIdentity region = runtime.regionQuotaService().resolveRegion(location);
            registry.updateRegionBinding(actor, region == null ? null : region.compositeKey());
        });
    }

    void onChunkLoaded(String worldName, int chunkX, int chunkZ, AtomicBoolean running) {
        ChunkKey key = new ChunkKey(worldName, chunkX, chunkZ);
        PluginConfig config = runtime.config();
        boolean catchup = config.main().gameplay().offlineCatchup().enabled();
        long now = System.currentTimeMillis();
        for (MinionActor actor : registry.chunkMinions(key)) {
            scheduleRegionIndex(actor, running);
            actor.shard().execute(() -> {
                actor.setDormant(false);
                if (catchup) {
                    OfflineCatchupService.runForActor(actor, config, now);
                }
            });
        }
    }

    void onChunkUnloaded(String worldName, int chunkX, int chunkZ) {
        ChunkKey key = new ChunkKey(worldName, chunkX, chunkZ);
        for (MinionActor actor : registry.chunkMinions(key)) {
            actor.shard().execute(() -> actor.setDormant(true));
        }
    }

    void triggerOfflineCatchupForOwner(Player player) {
        PluginConfig config = runtime.config();
        if (!config.main().gameplay().offlineCatchup().enabled()) return;
        Set<UUID> owned = registry.ownerMinionIds(player.getUniqueId());
        if (owned.isEmpty()) return;
        long now = System.currentTimeMillis();
        AtomicInteger totalItems = new AtomicInteger();
        AtomicInteger activeCount = new AtomicInteger();
        AtomicInteger pending = new AtomicInteger(owned.size());
        for (UUID id : owned) {
            MinionActor actor = registry.actor(id);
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
                    runtime.scheduler().runForEntity(player, () -> {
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
}
