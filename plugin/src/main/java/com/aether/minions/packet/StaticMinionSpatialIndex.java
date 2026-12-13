package com.aether.minions.packet;

import com.aether.loop.ShardedEventLoop;
import com.aether.packet.PacketDispatcher;
import com.aether.packet.PaperChunkVisibilityBridge;
import com.aether.packet.WorldSpatialGrid;
import com.aether.runtime.spatial.AsyncSpatialEngine;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.PlayerPose;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Chunk-bucketed static minion spatial visibility index backed by AetherLib's
 * {@link WorldSpatialGrid}, {@link PaperChunkVisibilityBridge}, and {@link AsyncSpatialEngine}.
 */
public final class StaticMinionSpatialIndex {
    private record ChunkBucketKey(String worldLower, long chunkKey) {}

    private final PacketDispatcher dispatcher;
    private final WorldSpatialGrid spatialGrid = new WorldSpatialGrid();
    private final Map<UUID, MinionSceneNode> nodes = new ConcurrentHashMap<>();
    private final Map<UUID, ChunkBucketKey> nodeBuckets = new ConcurrentHashMap<>();
    private final Map<ChunkBucketKey, Set<UUID>> byChunk = new ConcurrentHashMap<>();
    private final Map<String, Set<UUID>> byWorld = new ConcurrentHashMap<>();
    private final Map<UUID, Map<UUID, User>> primaryViewers = new ConcurrentHashMap<>();
    private final Map<UUID, Map<UUID, User>> secondaryViewers = new ConcurrentHashMap<>();
    private final Map<UUID, BlockPos> trackedPositions = new ConcurrentHashMap<>();
    private final Map<UUID, ShardedEventLoop> shards = new ConcurrentHashMap<>();
    private final Map<UUID, Set<User>> alertViewers = new ConcurrentHashMap<>();

    private volatile @Nullable Consumer<UUID> onFirstViewerEnter;
    private volatile @Nullable AsyncSpatialEngine spatialEngine;
    private volatile @Nullable PaperChunkVisibilityBridge visibilityBridge;
    private volatile double hologramRadius = 12.0;
    private volatile double hologramHysteresis = 4.0;
    private volatile double hologramMoveThreshold = 2.0;

    public StaticMinionSpatialIndex(PacketDispatcher dispatcher) {
        this.dispatcher = dispatcher;
        setViewDistances(40, 12);
    }

    public void setOnFirstViewerEnter(@Nullable Consumer<UUID> callback) {
        onFirstViewerEnter = callback;
    }

    public void setViewDistances(int entityRadiusBlocks, int hologramRadiusBlocks) {
        configurePerformance(entityRadiusBlocks, hologramRadiusBlocks, 4, 2, 4);
    }

    public void configurePerformance(int entityRadius, int hologramRadius, double entityMove, double hologramMove,
                                     double hysteresis) {
        double entity = Math.clamp(entityRadius, 8, 128);
        double holo = Math.clamp(hologramRadius, 2, entity);
        double buffer = Math.clamp(hysteresis, 0.0, 16.0);
        double primaryMove = Math.clamp(entityMove, 0.5, 16.0);
        this.hologramRadius = holo;
        this.hologramMoveThreshold = Math.clamp(hologramMove, 0.5, primaryMove);
        this.hologramHysteresis = Math.min(buffer, Math.max(1.0, holo * 0.5));
    }

    public void registerNode(MinionSceneNode node, @Nullable ShardedEventLoop shard) {
        UUID id = node.minionId();
        if (shard != null) shards.put(id, shard);
        MinionSceneNode prev = nodes.put(id, node);
        if (prev != null && prev != node) {
            unindex(id);
        }
        index(node);
        refreshNodeViewers(node);
    }

    public void unregisterNode(UUID id) {
        MinionSceneNode node = nodes.remove(id);
        unindex(id);
        shards.remove(id);
        alertViewers.remove(id);
        Map<UUID, User> prevSecondary = secondaryViewers.remove(id);
        if (node != null && prevSecondary != null) {
            var destroyHolo = node.buildDestroyHologramPacket();
            for (User u : prevSecondary.values()) {
                dispatcher.writeOrSend(u, destroyHolo);
            }
        }
        Map<UUID, User> prevPrimary = primaryViewers.remove(id);
        if (node != null && prevPrimary != null) {
            var destroyAll = node.buildDestroyAllPacket();
            for (User u : prevPrimary.values()) {
                dispatcher.writeOrSend(u, destroyAll);
            }
        }
    }

    private void onActor(MinionSceneNode node, Runnable work) {
        var shard = shards.get(node.minionId());
        if (shard == null) return;
        shard.execute(() -> {
            if (nodes.get(node.minionId()) == node) work.run();
        });
    }

    private void executeForViewer(UUID viewerId, Runnable task) {
        AsyncSpatialEngine engine = this.spatialEngine;
        if (engine != null) {
            engine.execute(viewerId, task);
        } else {
            task.run();
        }
    }

    private boolean isPrimaryViewer(UUID nodeId, UUID viewerId, User user) {
        Map<UUID, User> map = primaryViewers.get(nodeId);
        return map != null && map.get(viewerId) == user;
    }

    private boolean isSecondaryViewer(UUID nodeId, UUID viewerId, User user) {
        Map<UUID, User> map = secondaryViewers.get(nodeId);
        return map != null && map.get(viewerId) == user;
    }

    public void syncNodeModelReplacement(MinionSceneNode node, int oldPrimaryId, @Nullable ShardedEventLoop shard) {
        Collection<User> viewers = viewersOf(node.minionId());
        if (viewers.isEmpty()) return;
        var remove = node.buildDestroyPrimaryAndHitboxPacket(oldPrimaryId);
        var spawn = node.buildPrimarySpawnPackets();
        for (User user : viewers) {
            executeForViewer(user.getUUID(), () -> {
                if (!isPrimaryViewer(node.minionId(), user.getUUID(), user)) return;
                dispatcher.writeOrSend(user, remove);
                dispatcher.writeAtomicBundle(user, spawn);
            });
        }
    }

    public void syncHologramVisibilityToggle(MinionSceneNode node) {
        refreshNodeViewers(node);
    }

    public void syncAlertIconToggle(MinionSceneNode node) {
        boolean visible = node.isAlertIconVisible();
        if (visible) {
            var packets = node.buildAlertIconSpawnPackets();
            for (User user : hologramViewersOf(node.minionId())) {
                executeForViewer(user.getUUID(), () -> {
                    if (isSecondaryViewer(node.minionId(), user.getUUID(), user) && alertUsers(node).add(user)) {
                        dispatcher.writeAtomicBundle(user, packets);
                    }
                });
            }
        } else {
            var destroy = node.buildDestroyAlertIconPacket();
            var shown = alertUsers(node);
            for (User user : List.copyOf(shown)) {
                executeForViewer(user.getUUID(), () -> {
                    if (shown.remove(user)) dispatcher.writeOrSend(user, destroy);
                });
            }
        }
    }

    private Set<User> alertUsers(MinionSceneNode node) {
        return alertViewers.computeIfAbsent(node.minionId(), _ -> ConcurrentHashMap.newKeySet());
    }

    public void attach(Plugin owner) {
        this.spatialEngine = AsyncSpatialEngine.sharedOrLocal(owner);
        this.visibilityBridge = PaperChunkVisibilityBridge.sharedOrLocal(owner);
        visibilityBridge.subscribe(owner, this::onChunkChange, this::onPlayerQuit);
        spatialEngine.subscribeAsync(owner, hologramMoveThreshold, 100L, null, this::onPlayerPose);
    }

    public @Nullable BlockPos trackedPlayerPos(UUID id) {
        return trackedPositions.get(id);
    }

    public boolean hasEntityViewers(UUID id) {
        Map<UUID, User> m = primaryViewers.get(id);
        return m != null && !m.isEmpty();
    }

    public Collection<User> viewersOf(UUID id) {
        Map<UUID, User> m = primaryViewers.get(id);
        return m == null || m.isEmpty() ? List.of() : List.copyOf(m.values());
    }

    public boolean hasHologramViewers(UUID id) {
        Map<UUID, User> m = secondaryViewers.get(id);
        return m != null && !m.isEmpty();
    }

    public Collection<User> hologramViewersOf(UUID id) {
        Map<UUID, User> m = secondaryViewers.get(id);
        return m == null || m.isEmpty() ? List.of() : List.copyOf(m.values());
    }

    public @Nullable MinionSceneNode node(UUID id) {
        return nodes.get(id);
    }

    public void clearAll() {
        for (UUID id : List.copyOf(nodes.keySet())) {
            unregisterNode(id);
        }
        nodes.clear();
        nodeBuckets.clear();
        byChunk.clear();
        byWorld.clear();
        primaryViewers.clear();
        secondaryViewers.clear();
        trackedPositions.clear();
        spatialGrid.clear();
        shards.clear();
        alertViewers.clear();
    }

    private void onChunkChange(UUID playerId, String worldLower, long chunkKey, boolean sent) {
        Set<UUID> ids = byChunk.get(new ChunkBucketKey(worldLower, chunkKey));
        if (ids == null || ids.isEmpty()) return;
        User user = sent ? resolveUser(playerId) : null;
        for (UUID nodeId : ids) {
            MinionSceneNode node = nodes.get(nodeId);
            if (node == null) continue;
            if (sent && user != null) {
                enterPrimary(node, playerId, user);
                BlockPos pos = trackedPositions.get(playerId);
                if (pos != null && withinHologramEnter(node, pos.x(), pos.z())) {
                    enterSecondary(node, playerId, user);
                }
            } else {
                leaveSecondary(node, playerId);
                leavePrimary(node, playerId);
            }
        }
    }

    private void onPlayerPose(PlayerPose pose) {
        UUID playerId = pose.playerId();
        String worldLower = pose.worldKey().toLowerCase(Locale.ROOT);
        User user = resolveUser(playerId);
        trackedPositions.put(playerId, new BlockPos(pose.worldKey(), pose.blockX(), pose.blockY(), pose.blockZ()));
        spatialGrid.updatePlayer(playerId, user, worldId(worldLower), pose.x(), pose.y(), pose.z());
        Set<UUID> worldNodes = byWorld.get(worldLower);
        if (worldNodes == null || worldNodes.isEmpty()) return;
        for (UUID nodeId : worldNodes) {
            MinionSceneNode node = nodes.get(nodeId);
            if (node == null) continue;
            Map<UUID, User> prim = primaryViewers.get(nodeId);
            if (prim == null || !prim.containsKey(playerId)) continue;
            User activeUser = user != null ? user : prim.get(playerId);
            if (activeUser != null && node.isHologramEnabled() && withinHologramEnter(node, pose.x(), pose.z())) {
                enterSecondary(node, playerId, activeUser);
            } else if (!node.isHologramEnabled() || !withinHologramStay(node, pose.x(), pose.z())) {
                leaveSecondary(node, playerId);
            }
        }
    }

    private void onPlayerQuit(UUID playerId) {
        trackedPositions.remove(playerId);
        spatialGrid.removePlayer(playerId);
        for (MinionSceneNode node : nodes.values()) {
            Map<UUID, User> sec = secondaryViewers.get(node.minionId());
            if (sec != null) {
                User removed = sec.remove(playerId);
                if (removed != null) {
                    Set<User> alerts = alertViewers.get(node.minionId());
                    if (alerts != null) alerts.remove(removed);
                }
            }
            Map<UUID, User> prim = primaryViewers.get(node.minionId());
            if (prim != null) {
                prim.remove(playerId);
            }
        }
    }

    private void refreshNodeViewers(MinionSceneNode node) {
        PaperChunkVisibilityBridge bridge = this.visibilityBridge;
        if (bridge == null) return;
        String worldLower = node.position().world().toLowerCase(Locale.ROOT);
        long cKey = packChunkKey(node.position().x() >> 4, node.position().z() >> 4);
        Set<UUID> chunkViewers = bridge.viewers(worldLower, cKey);
        for (UUID viewerId : chunkViewers) {
            User user = resolveUser(viewerId);
            if (user == null) continue;
            enterPrimary(node, viewerId, user);
            BlockPos pos = trackedPositions.get(viewerId);
            if (node.isHologramEnabled() && pos != null && withinHologramEnter(node, pos.x(), pos.z())) {
                enterSecondary(node, viewerId, user);
            } else {
                leaveSecondary(node, viewerId);
            }
        }
    }

    private void enterPrimary(MinionSceneNode node, UUID playerId, User user) {
        Map<UUID, User> viewers = primaryViewers.computeIfAbsent(node.minionId(), _ -> new ConcurrentHashMap<>());
        boolean wasEmpty = viewers.isEmpty();
        User prev = viewers.put(playerId, user);
        if (prev == user) return;
        if (wasEmpty) {
            Consumer<UUID> cb = onFirstViewerEnter;
            if (cb != null) cb.accept(node.minionId());
        }
        onActor(node, () -> {
            var packets = node.buildPrimarySpawnPackets();
            executeForViewer(playerId, () -> {
                if (!isPrimaryViewer(node.minionId(), playerId, user)) return;
                dispatcher.writeAtomicBundle(user, packets);
            });
        });
    }

    private void leavePrimary(MinionSceneNode node, UUID playerId) {
        Map<UUID, User> viewers = primaryViewers.get(node.minionId());
        if (viewers == null) return;
        User removed = viewers.remove(playerId);
        if (removed != null) {
            dispatcher.writeOrSend(removed, node.buildDestroyAllPacket());
        }
    }

    private void enterSecondary(MinionSceneNode node, UUID playerId, User user) {
        if (!node.isHologramEnabled()) return;
        Map<UUID, User> viewers = secondaryViewers.computeIfAbsent(node.minionId(), _ -> new ConcurrentHashMap<>());
        if (viewers.put(playerId, user) == user) return;
        onActor(node, () -> {
            var packets = node.buildHologramSpawnPackets();
            boolean alert = node.isAlertIconVisible();
            executeForViewer(playerId, () -> {
                if (!isSecondaryViewer(node.minionId(), playerId, user)) return;
                if (alert) alertUsers(node).add(user);
                dispatcher.writeAtomicBundle(user, packets);
            });
        });
    }

    private void leaveSecondary(MinionSceneNode node, UUID playerId) {
        Map<UUID, User> viewers = secondaryViewers.get(node.minionId());
        if (viewers == null) return;
        User removed = viewers.remove(playerId);
        if (removed != null) {
            Set<User> alerts = alertViewers.get(node.minionId());
            if (alerts != null) alerts.remove(removed);
            dispatcher.writeOrSend(removed, node.buildDestroyHologramPacket());
        }
    }

    private boolean withinHologramEnter(MinionSceneNode node, double px, double pz) {
        double dx = px - (node.position().x() + 0.5);
        double dz = pz - (node.position().z() + 0.5);
        return dx * dx + dz * dz <= hologramRadius * hologramRadius;
    }

    private boolean withinHologramStay(MinionSceneNode node, double px, double pz) {
        double dx = px - (node.position().x() + 0.5);
        double dz = pz - (node.position().z() + 0.5);
        double limit = hologramRadius + hologramHysteresis;
        return dx * dx + dz * dz <= limit * limit;
    }

    private void index(MinionSceneNode node) {
        String worldLower = node.position().world().toLowerCase(Locale.ROOT);
        ChunkBucketKey bucket = new ChunkBucketKey(worldLower, packChunkKey(node.position().x() >> 4, node.position().z() >> 4));
        nodeBuckets.put(node.minionId(), bucket);
        byChunk.computeIfAbsent(bucket, _ -> ConcurrentHashMap.newKeySet()).add(node.minionId());
        byWorld.computeIfAbsent(worldLower, _ -> ConcurrentHashMap.newKeySet()).add(node.minionId());
    }

    private void unindex(UUID id) {
        ChunkBucketKey bucket = nodeBuckets.remove(id);
        if (bucket != null) {
            byChunk.computeIfPresent(bucket, (_, set) -> {
                set.remove(id);
                return set.isEmpty() ? null : set;
            });
            byWorld.computeIfPresent(bucket.worldLower(), (_, set) -> {
                set.remove(id);
                return set.isEmpty() ? null : set;
            });
        }
    }

    private @Nullable User resolveUser(UUID playerId) {
        User cached = spatialGrid.cachedUser(playerId);
        if (cached != null) return cached;
        if (Bukkit.getServer() == null) return null;
        Player player = Bukkit.getPlayer(playerId);
        if (player == null) return null;
        try {
            return PacketEvents.getAPI().getPlayerManager().getUser(player);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static long packChunkKey(int cx, int cz) {
        return (cx & 0xFFFFFFFFL) | (((long) cz) << 32);
    }

    private static UUID worldId(String worldLower) {
        return UUID.nameUUIDFromBytes(worldLower.getBytes(StandardCharsets.UTF_8));
    }
}
