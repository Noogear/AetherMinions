package com.aether.minions.packet;

import com.aether.loop.ShardedEventLoop;
import com.aether.packet.ChunkSpatialVisibilityIndex;
import com.aether.packet.PacketDispatcher;
import com.aether.packet.VisibilityMode;
import com.aether.runtime.spatial.BlockPos;
import com.github.retrooper.packetevents.protocol.player.User;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

public final class StaticMinionSpatialIndex {
    private final PacketDispatcher dispatcher;
    private final Map<UUID, ShardedEventLoop> shards = new ConcurrentHashMap<>();
    private final Map<UUID, Set<User>> alertViewers = new ConcurrentHashMap<>();
    private volatile @Nullable Consumer<UUID> onFirstViewerEnter;

    private final ChunkSpatialVisibilityIndex<UUID, MinionSceneNode> index = new ChunkSpatialVisibilityIndex<>(
        new ChunkSpatialVisibilityIndex.Adapter<>() {
            @Override public UUID idOf(MinionSceneNode node) { return node.minionId(); }
            @Override public String worldOf(MinionSceneNode node) { return node.position().world(); }
            @Override public double xOf(MinionSceneNode node) { return node.position().x() + 0.5; }
            @Override public double yOf(MinionSceneNode node) { return node.position().y(); }
            @Override public double zOf(MinionSceneNode node) { return node.position().z() + 0.5; }
            @Override public boolean horizontalDistanceOnly() { return true; }

            @Override
            public boolean canViewSecondary(MinionSceneNode node, UUID id) {
                return node.isHologramEnabled();
            }

            @Override
            public void onEnterPrimary(MinionSceneNode node, UUID id, @Nullable User user) {
                if (user == null) return;
                onActor(node, () -> {
                    var packets = node.buildPrimarySpawnPackets();
                    index.executeForViewer(id, () -> {
                        if (!index.isPrimaryViewer(node.minionId(), id, user)) return;
                        dispatcher.writeAtomicBundle(user, packets);
                    });
                });
            }

            @Override
            public void onLeavePrimary(MinionSceneNode node, UUID id, @Nullable User user) {
                if (user != null) dispatcher.writeOrSend(user, node.buildDestroyAllPacket());
            }

            @Override
            public void onEnterSecondary(MinionSceneNode node, UUID id, @Nullable User user) {
                if (user == null) return;
                onActor(node, () -> {
                    var packets = node.buildHologramSpawnPackets();
                    boolean alert = node.isAlertIconVisible();
                    index.executeForViewer(id, () -> {
                        if (!index.isSecondaryViewer(node.minionId(), id, user)) return;
                        if (alert) alertUsers(node).add(user);
                        dispatcher.writeAtomicBundle(user, packets);
                    });
                });
            }

            @Override
            public void onLeaveSecondary(MinionSceneNode node, UUID id, @Nullable User user) {
                if (user != null) {
                    Set<User> viewers = alertViewers.get(node.minionId());
                    if (viewers != null) viewers.remove(user);
                    dispatcher.writeOrSend(user, node.buildDestroyHologramPacket());
                }
            }

            @Override
            public void onFirstViewer(MinionSceneNode node) {
                Consumer<UUID> callback = onFirstViewerEnter;
                if (callback != null) callback.accept(node.minionId());
            }
        });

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
        double hologram = Math.clamp(hologramRadius, 2, entity);
        double buffer = Math.clamp(hysteresis, 0.0, 16.0);
        double primaryMove = Math.clamp(entityMove, 0.5, 16.0);
        index.configure(VisibilityMode.CHUNK_ONLY, entity, hologram, primaryMove, Math.clamp(hologramMove, 0.5, primaryMove),
                buffer, Math.min(buffer, Math.max(1.0, hologram * 0.5)));
    }

    public void registerNode(MinionSceneNode node, @Nullable ShardedEventLoop shard) {
        if (shard != null) shards.put(node.minionId(), shard);
        index.register(node);
    }

    public void unregisterNode(UUID id) {
        index.unregister(id);
        shards.remove(id);
        alertViewers.remove(id);
    }

    private void onActor(MinionSceneNode node, Runnable work) {
        var shard = shards.get(node.minionId());
        if (shard == null) return;
        shard.execute(() -> {
            if (index.get(node.minionId()) == node) work.run();
        });
    }

    public void syncNodeModelReplacement(MinionSceneNode node, int oldPrimaryId, @Nullable ShardedEventLoop shard) {
        Collection<User> viewers = viewersOf(node.minionId());
        if (viewers.isEmpty()) return;
        var remove = node.buildDestroyPrimaryAndHitboxPacket(oldPrimaryId);
        var spawn = node.buildPrimarySpawnPackets();
        for (User user : viewers) {
            index.executeForViewer(user.getUUID(), () -> {
                if (!index.isPrimaryViewer(node.minionId(), user.getUUID(), user)) return;
                dispatcher.writeOrSend(user, remove);
                dispatcher.writeAtomicBundle(user, spawn);
            });
        }
    }

    public void syncHologramVisibilityToggle(MinionSceneNode node) {
        index.refreshNodeForWorld(node.minionId());
    }

    public void syncAlertIconToggle(MinionSceneNode node) {
        boolean visible = node.isAlertIconVisible();
        if (visible) {
            var packets = node.buildAlertIconSpawnPackets();
            for (User user : hologramViewersOf(node.minionId())) {
                index.executeForViewer(user.getUUID(), () -> {
                    if (index.isSecondaryViewer(node.minionId(), user.getUUID(), user) && alertUsers(node).add(user)) {
                        dispatcher.writeAtomicBundle(user, packets);
                    }
                });
            }
        } else {
            var destroy = node.buildDestroyAlertIconPacket();
            var shown = alertUsers(node);
            for (User user : shown) {
                index.executeForViewer(user.getUUID(), () -> {
                    if (shown.remove(user)) dispatcher.writeOrSend(user, destroy);
                });
            }
        }
    }

    private Set<User> alertUsers(MinionSceneNode node) {
        return alertViewers.computeIfAbsent(node.minionId(), ignored -> ConcurrentHashMap.newKeySet());
    }

    public void attach(org.bukkit.plugin.Plugin owner) {
        index.attach(owner, com.aether.packet.PaperChunkVisibilityBridge.sharedOrLocal(owner), true);
    }

    public @Nullable BlockPos trackedPlayerPos(UUID id) {
        var pos = index.viewerPosition(id);
        return pos == null ? null : new BlockPos(pos.world(), (int) Math.floor(pos.x()),
                (int) Math.floor(pos.y()), (int) Math.floor(pos.z()));
    }

    public boolean hasEntityViewers(UUID id) { return index.hasPrimaryViewers(id); }
    public Collection<User> viewersOf(UUID id) { return index.primaryViewers(id); }
    public boolean hasHologramViewers(UUID id) { return !index.secondaryViewers(id).isEmpty(); }
    public Collection<User> hologramViewersOf(UUID id) { return index.secondaryViewers(id); }
    public @Nullable MinionSceneNode node(UUID id) { return index.get(id); }

    public void clearAll() {
        index.clear();
        shards.clear();
        alertViewers.clear();
    }
}
