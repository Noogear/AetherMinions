package com.aether.minions.packet;

import com.aether.loop.ShardedEventLoop;
import com.aether.packet.PacketDispatcher;
import com.aether.packet.SpatialVisibilityTracker;
import com.aether.packet.VisibilityMode;
import com.aether.runtime.spatial.AsyncSpatialEngine;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.PlayerPose;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Two-tier static minion spatial visibility index delegating primary chunk-level entity visibility,
 * spatial indexing, and {@link User} resolution to AetherLib's {@link SpatialVisibilityTracker},
 * layered with a 2D horizontal-radius hologram tier and alert-icon delta tracking.
 */
public final class StaticMinionSpatialIndex {

    private final PacketDispatcher dispatcher;
    private final SpatialVisibilityTracker<UUID, MinionSceneNode> tracker;
    private final Map<UUID, Map<UUID, User>> secondaryViewers = new ConcurrentHashMap<>();
    private final Map<UUID, ShardedEventLoop> shards = new ConcurrentHashMap<>();
    private final Map<UUID, Set<User>> alertViewers = new ConcurrentHashMap<>();
    private final Map<UUID, Set<UUID>> playerVisibleNodes = new ConcurrentHashMap<>();

    private volatile @Nullable Consumer<UUID> onFirstViewerEnter;
    private volatile @Nullable Consumer<UUID> onFirstHologramViewerEnter;
    private volatile double hologramRadius = 12.0;
    private volatile double hologramHysteresis = 4.0;
    private volatile double hologramMoveThreshold = 2.0;

    public StaticMinionSpatialIndex(PacketDispatcher dispatcher) {
        this.dispatcher = dispatcher;
        this.tracker = new SpatialVisibilityTracker<>(
                new SpatialVisibilityTracker.Adapter<>() {
                    @Override public String worldName(MinionSceneNode n) { return n.position().world(); }
                    @Override public double x(MinionSceneNode n) { return n.position().x() + 0.5; }
                    @Override public double y(MinionSceneNode n) { return n.position().y(); }
                    @Override public double z(MinionSceneNode n) { return n.position().z() + 0.5; }
                    @Override public VisibilityMode visibilityMode(MinionSceneNode n) { return VisibilityMode.CHUNK_ONLY; }
                },
                new SpatialVisibilityTracker.Listener<>() {
                    @Override
                    public void onEnter(UUID id, MinionSceneNode node, UUID playerId, User user) {
                        handlePrimaryEnter(node, playerId, user);
                    }

                    @Override
                    public void onLeave(UUID id, MinionSceneNode node, UUID playerId, User user, boolean playerQuit) {
                        handlePrimaryLeave(node, playerId, user, playerQuit);
                    }

                    @Override
                    public void onPose(PlayerPose pose, @Nullable User user, Set<UUID> worldNodes) {
                        handlePlayerPose(pose, user, worldNodes);
                    }

                    @Override
                    public void onPlayerRemoved(UUID playerId) {
                        handlePlayerRemoved(playerId);
                    }
                }
        );
        setViewDistances(40, 12);
    }

    public void setOnFirstViewerEnter(@Nullable Consumer<UUID> callback) {
        onFirstViewerEnter = callback;
    }

    public void setOnFirstHologramViewerEnter(@Nullable Consumer<UUID> callback) {
        onFirstHologramViewerEnter = callback;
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
        tracker.configure(VisibilityMode.CHUNK_ONLY, entity, this.hologramMoveThreshold, this.hologramHysteresis);
    }

    public void registerNode(MinionSceneNode node, @Nullable ShardedEventLoop shard) {
        UUID id = node.minionId();
        if (shard != null) shards.put(id, shard);
        tracker.register(id, node);
    }

    public void unregisterNode(UUID id) {
        shards.remove(id);
        alertViewers.remove(id);
        MinionSceneNode removed = tracker.unregister(id);
        Map<UUID, User> prevSecondary = secondaryViewers.remove(id);
        if (removed != null && prevSecondary != null && !prevSecondary.isEmpty()) {
            dispatcher.broadcastSharedPacket(prevSecondary.values(), removed.buildDestroyHologramPacket());
        }
    }

    private void onActor(MinionSceneNode node, Runnable work) {
        var shard = shards.get(node.minionId());
        if (shard == null) return;
        shard.execute(() -> {
            if (tracker.get(node.minionId()) == node) work.run();
        });
    }

    private void executeForViewer(UUID viewerId, Runnable task) {
        AsyncSpatialEngine engine = tracker.spatialEngine();
        if (engine != null) {
            engine.execute(viewerId, task);
        } else {
            task.run();
        }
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
        List<PacketWrapper<?>> bundle = new ArrayList<>(spawn.size() + 1);
        bundle.add(remove);
        bundle.addAll(spawn);
        dispatcher.broadcastAtomicBundle(viewers, bundle);
    }

    public void syncHologramVisibilityToggle(MinionSceneNode node) {
        UUID id = node.minionId();
        for (UUID viewerId : tracker.viewerIds(id)) {
            User user = tracker.viewerUser(id, viewerId);
            PlayerPose pose = tracker.lastPose(viewerId);
            if (user != null && node.isHologramEnabled() && pose != null && withinHologramEnter(node, pose.x(), pose.z())) {
                enterSecondary(node, viewerId, user);
            } else {
                leaveSecondary(node, viewerId);
            }
        }
    }

    public void syncAlertIconToggle(MinionSceneNode node) {
        UUID nodeId = node.minionId();
        if (node.isAlertIconVisible()) {
            Map<UUID, User> holo = secondaryViewers.get(nodeId);
            if (holo == null || holo.isEmpty()) return;
            var packets = node.buildAlertIconSpawnPackets();
            Set<User> alerts = alertUsers(node);
            List<User> targets = new ArrayList<>(holo.size());
            for (Map.Entry<UUID, User> entry : holo.entrySet()) {
                User user = entry.getValue();
                if (user != null && tracker.isViewer(nodeId, entry.getKey(), user) && alerts.add(user)) {
                    targets.add(user);
                }
            }
            if (targets.isEmpty()) return;
            dispatcher.broadcastAtomicBundle(targets, packets);
        } else {
            var destroy = node.buildDestroyAlertIconPacket();
            Set<User> shown = alertViewers.remove(nodeId);
            if (shown != null && !shown.isEmpty()) {
                dispatcher.broadcastSharedPacket(shown, destroy);
            }
        }
    }

    private Set<User> alertUsers(MinionSceneNode node) {
        return alertViewers.computeIfAbsent(node.minionId(), _ -> ConcurrentHashMap.newKeySet());
    }

    public void attach(Plugin owner) {
        tracker.attach(owner);
    }

    public @Nullable BlockPos trackedPlayerPos(UUID id) {
        PlayerPose pose = tracker.lastPose(id);
        return pose != null ? new BlockPos(pose.worldKey(), pose.blockX(), pose.blockY(), pose.blockZ()) : null;
    }

    public boolean hasEntityViewers(UUID id) {
        return tracker.hasViewers(id);
    }

    public Collection<User> viewersOf(UUID id) {
        return tracker.viewerValues(id);
    }

    public boolean hasHologramViewers(UUID id) {
        Map<UUID, User> m = secondaryViewers.get(id);
        return m != null && !m.isEmpty();
    }

    public Collection<User> hologramViewersOf(UUID id) {
        Map<UUID, User> m = secondaryViewers.get(id);
        return m == null || m.isEmpty() ? List.of() : java.util.Collections.unmodifiableCollection(m.values());
    }

    public @Nullable MinionSceneNode node(UUID id) {
        return tracker.get(id);
    }

    public void clearAll() {
        for (UUID id : tracker.keys()) {
            unregisterNode(id);
        }
        tracker.clear();
        secondaryViewers.clear();
        shards.clear();
        alertViewers.clear();
        playerVisibleNodes.clear();
    }

    private void handlePrimaryEnter(MinionSceneNode node, UUID playerId, User user) {
        UUID id = node.minionId();
        playerVisibleNodes.compute(playerId, (_, set) -> {
            Set<UUID> visible = set != null ? set : ConcurrentHashMap.newKeySet();
            visible.add(id);
            return visible;
        });
        if (tracker.viewerCount(id) == 1) {
            Consumer<UUID> cb = onFirstViewerEnter;
            if (cb != null) cb.accept(id);
        }
        onActor(node, () -> {
            var packets = node.buildPrimarySpawnPackets();
            executeForViewer(playerId, () -> {
                if (!tracker.isViewer(id, playerId, user)) return;
                dispatcher.writeAtomicBundle(user, packets);
            });
        });
        PlayerPose pose = tracker.lastPose(playerId);
        if (pose != null && node.isHologramEnabled() && withinHologramEnter(node, pose.x(), pose.z())) {
            enterSecondary(node, playerId, user);
        }
    }

    private void handlePrimaryLeave(MinionSceneNode node, UUID playerId, User user, boolean playerQuit) {
        UUID id = node.minionId();
        removePlayerVisible(playerId, id);
        clearSecondaryState(id, playerId);
        if (!playerQuit) {
            dispatcher.writeOrSend(user, node.buildDestroyAllPacket());
        }
    }

    private void removePlayerVisible(UUID playerId, UUID nodeId) {
        playerVisibleNodes.computeIfPresent(playerId, (_, visible) -> {
            visible.remove(nodeId);
            return visible.isEmpty() ? null : visible;
        });
    }

    private void handlePlayerRemoved(UUID playerId) {
        playerVisibleNodes.remove(playerId);
        for (UUID nodeId : secondaryViewers.keySet()) {
            clearSecondaryState(nodeId, playerId);
        }
        for (Set<User> users : alertViewers.values()) {
            users.removeIf(u -> u != null && playerId.equals(u.getUUID()));
        }
    }

    private void clearSecondaryState(UUID nodeId, UUID playerId) {
        secondaryViewers.computeIfPresent(nodeId, (_, viewers) -> {
            User removed = viewers.remove(playerId);
            if (removed != null) {
                Set<User> alerts = alertViewers.get(nodeId);
                if (alerts != null) alerts.remove(removed);
            }
            return viewers.isEmpty() ? null : viewers;
        });
    }

    private void handlePlayerPose(PlayerPose pose, @Nullable User user, Set<UUID> worldNodes) {
        UUID playerId = pose.playerId();
        Set<UUID> visible = playerVisibleNodes.get(playerId);
        if (visible == null || visible.isEmpty()) return;
        for (UUID nodeId : visible) {
            if (!tracker.isViewer(nodeId, playerId)) {
                removePlayerVisible(playerId, nodeId);
                continue;
            }
            MinionSceneNode node = tracker.get(nodeId);
            if (node == null) {
                removePlayerVisible(playerId, nodeId);
                continue;
            }
            User activeUser = user != null ? user : tracker.viewerUser(nodeId, playerId);
            if (activeUser != null && node.isHologramEnabled() && withinHologramEnter(node, pose.x(), pose.z())) {
                enterSecondary(node, playerId, activeUser);
            } else if (!node.isHologramEnabled() || !withinHologramStay(node, pose.x(), pose.z())) {
                leaveSecondary(node, playerId);
            }
        }
    }

    private void enterSecondary(MinionSceneNode node, UUID playerId, User user) {
        if (!node.isHologramEnabled()) return;
        UUID nodeId = node.minionId();
        boolean[] firstHolder = {false};
        boolean[] changedHolder = {false};
        secondaryViewers.compute(nodeId, (_, existing) -> {
            Map<UUID, User> viewers = existing != null ? existing : new ConcurrentHashMap<>();
            User prev = viewers.get(playerId);
            if (prev == user) {
                return viewers;
            }
            viewers.put(playerId, user);
            firstHolder[0] = prev == null && viewers.size() == 1;
            changedHolder[0] = true;
            return viewers;
        });
        if (!changedHolder[0]) return;
        boolean firstHologramViewer = firstHolder[0];
        onActor(node, () -> {
            if (firstHologramViewer) {
                // Initialize lazy hologram text/state on the actor shard BEFORE building spawn metadata,
                // so the spawn snapshot already carries the rendered hologram.
                Consumer<UUID> cb = onFirstHologramViewerEnter;
                if (cb != null) cb.accept(nodeId);
            }
            var packets = node.buildHologramSpawnPackets();
            boolean alert = node.isAlertIconVisible();
            executeForViewer(playerId, () -> {
                if (!isSecondaryViewer(nodeId, playerId, user)) return;
                if (alert) alertUsers(node).add(user);
                dispatcher.writeAtomicBundle(user, packets);
            });
        });
    }

    private void leaveSecondary(MinionSceneNode node, UUID playerId) {
        UUID nodeId = node.minionId();
        User[] removedHolder = {null};
        secondaryViewers.computeIfPresent(nodeId, (_, viewers) -> {
            User removed = viewers.remove(playerId);
            removedHolder[0] = removed;
            if (removed != null) {
                Set<User> alerts = alertViewers.get(nodeId);
                if (alerts != null) alerts.remove(removed);
            }
            return viewers.isEmpty() ? null : viewers;
        });
        User removed = removedHolder[0];
        if (removed != null) {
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
}
