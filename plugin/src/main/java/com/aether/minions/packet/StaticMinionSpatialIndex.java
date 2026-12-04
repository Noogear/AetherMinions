package com.aether.minions.packet;

import com.aether.packet.PacketDispatcher;
import com.aether.loop.ShardedEventLoop;
import com.aether.runtime.spatial.BlockPos;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Chunk-bucketed spatial tracker optimized specifically for <b>stationary</b> minions:
 * players moving inside a chunk incur zero spatial scanning; view-set diffs run only on
 * chunk crossing, world switch, teleport, login/quit, or minion lifecycle events.
 */
public final class StaticMinionSpatialIndex {

    private static final int DEFAULT_ENTITY_RADIUS_BLOCKS = 40;
    private static final int DEFAULT_HOLOGRAM_RADIUS_BLOCKS = 12;

    private final PacketDispatcher dispatcher;
    private final ConcurrentHashMap<String, ConcurrentHashMap<Long, Set<MinionSceneNode>>> worldChunkNodes = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, MinionSceneNode> nodesById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<User>> nodeViewers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<User>> nodeHologramViewers = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, PlayerViewSession> sessions = new ConcurrentHashMap<>();
    private final AtomicInteger entityViewDistanceSq = new AtomicInteger(DEFAULT_ENTITY_RADIUS_BLOCKS * DEFAULT_ENTITY_RADIUS_BLOCKS);
    private final AtomicInteger hologramViewDistanceSq = new AtomicInteger(DEFAULT_HOLOGRAM_RADIUS_BLOCKS * DEFAULT_HOLOGRAM_RADIUS_BLOCKS);

    public StaticMinionSpatialIndex(PacketDispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    public void setViewDistances(int entityRadiusBlocks, int hologramRadiusBlocks) {
        int e = Math.max(8, Math.min(128, entityRadiusBlocks));
        int h = Math.max(2, Math.min(e, hologramRadiusBlocks));
        entityViewDistanceSq.set(e * e);
        hologramViewDistanceSq.set(h * h);
    }

    public void registerNode(MinionSceneNode node, @Nullable ShardedEventLoop scheduleShard) {
        UUID id = node.minionId();
        nodesById.put(id, node);
        nodeViewers.putIfAbsent(id, ConcurrentHashMap.newKeySet());
        nodeHologramViewers.putIfAbsent(id, ConcurrentHashMap.newKeySet());

        String worldKey = normalizeWorld(node.position().world());
        long chunkKey = node.position().packedChunkKey();
        worldChunkNodes
            .computeIfAbsent(worldKey, ignored -> new ConcurrentHashMap<>())
            .computeIfAbsent(chunkKey, ignored -> ConcurrentHashMap.newKeySet())
            .add(node);

        int maxEntitySq = entityViewDistanceSq.get();
        int maxHoloSq = hologramViewDistanceSq.get();
        for (PlayerViewSession session : sessions.values()) {
            if (!session.worldName.equalsIgnoreCase(node.position().world())) {
                continue;
            }
            double distSq = session.horizontalDistSq(node.position());
            if (distSq <= maxEntitySq) {
                spawnNodeForSession(session, node, distSq <= maxHoloSq, scheduleShard);
            }
        }
    }

    public void unregisterNode(UUID minionId) {
        MinionSceneNode node = nodesById.remove(minionId);
        Set<User> viewers = nodeViewers.remove(minionId);
        nodeHologramViewers.remove(minionId);

        if (node != null) {
            String worldKey = normalizeWorld(node.position().world());
            ConcurrentHashMap<Long, Set<MinionSceneNode>> chunks = worldChunkNodes.get(worldKey);
            if (chunks != null) {
                Set<MinionSceneNode> bucket = chunks.get(node.position().packedChunkKey());
                if (bucket != null) {
                    bucket.remove(node);
                }
            }
            if (viewers != null && !viewers.isEmpty()) {
                dispatcher.broadcastSharedPacket(viewers, node.buildDestroyAllPacket());
            }
        }

        for (PlayerViewSession session : sessions.values()) {
            session.spawnedNodes.remove(minionId);
            session.spawnedHolograms.remove(minionId);
            session.spawnedAlertIcons.remove(minionId);
        }
    }

    public void syncNodeModelReplacement(
        MinionSceneNode node,
        int oldPrimaryId,
        @Nullable ShardedEventLoop scheduleShard
    ) {
        Set<User> viewers = nodeViewers.get(node.minionId());
        if (viewers == null || viewers.isEmpty()) {
            return;
        }
        List<PacketWrapper<?>> spawnNew = node.buildPrimarySpawnPackets();
        PacketWrapper<?> removeOld = node.buildDestroyPrimaryAndHitboxPacket(oldPrimaryId);
        for (User viewer : viewers) {
            dispatcher.writeOrSend(viewer, removeOld);
            dispatcher.writeAtomicBundle(viewer, spawnNew);
            PacketWrapper<?> removeInfo = node.primary().buildDelayedPlayerInfoRemove();
            if (removeInfo != null && scheduleShard != null) {
                scheduleShard.scheduleDelayedMillis(() -> dispatcher.writeOrSend(viewer, removeInfo), 1000L);
            }
        }
    }

    public void syncHologramVisibilityToggle(MinionSceneNode node) {
        UUID id = node.minionId();
        Set<User> primaryViewers = nodeViewers.get(id);
        Set<User> holoViewers = nodeHologramViewers.get(id);
        if (primaryViewers == null || holoViewers == null) {
            return;
        }

        if (!node.isHologramEnabled()) {
            if (!holoViewers.isEmpty()) {
                dispatcher.broadcastSharedPacket(holoViewers, node.buildDestroyHologramPacket());
                holoViewers.clear();
            }
            for (PlayerViewSession session : sessions.values()) {
                session.spawnedHolograms.remove(id);
                session.spawnedAlertIcons.remove(id);
            }
            return;
        }

        int maxHoloSq = hologramViewDistanceSq.get();
        List<PacketWrapper<?>> spawnHolo = node.buildHologramSpawnPackets();
        boolean alertVisible = node.isAlertIconVisible();
        for (PlayerViewSession session : sessions.values()) {
            if (!session.spawnedNodes.contains(id)) {
                continue;
            }
            if (session.horizontalDistSq(node.position()) <= maxHoloSq && session.spawnedHolograms.add(id)) {
                holoViewers.add(session.user);
                if (alertVisible) {
                    session.spawnedAlertIcons.add(id);
                }
                dispatcher.writeAtomicBundle(session.user, spawnHolo);
            }
        }
    }

    public void syncAlertIconToggle(MinionSceneNode node) {
        UUID id = node.minionId();
        Set<User> holoViewers = nodeHologramViewers.get(id);
        if (holoViewers == null || holoViewers.isEmpty()) {
            return;
        }
        if (!node.isAlertIconVisible()) {
            dispatcher.broadcastSharedPacket(holoViewers, node.buildDestroyAlertIconPacket());
            for (PlayerViewSession session : sessions.values()) {
                session.spawnedAlertIcons.remove(id);
            }
            return;
        }
        List<PacketWrapper<?>> spawnIcon = node.buildAlertIconSpawnPackets();
        for (PlayerViewSession session : sessions.values()) {
            if (!session.spawnedHolograms.contains(id)) {
                continue;
            }
            if (session.spawnedAlertIcons.add(id)) {
                dispatcher.writeAtomicBundle(session.user, spawnIcon);
            }
        }
    }

    public void trackPlayerJoinOrTeleport(Player player, Location loc, @Nullable ShardedEventLoop scheduleShard) {
        if (player == null || loc == null || loc.getWorld() == null) {
            return;
        }
        User user = resolveUser(player);
        if (user == null) {
            return;
        }
        PlayerViewSession session = sessions.compute(player.getUniqueId(), (uuid, existing) -> {
            if (existing == null || existing.user != user) {
                return new PlayerViewSession(uuid, user, loc.getWorld().getName(), loc.getX(), loc.getY(), loc.getZ());
            }
            boolean worldChanged = !existing.worldName.equalsIgnoreCase(loc.getWorld().getName());
            existing.updatePos(loc.getWorld().getName(), loc.getX(), loc.getY(), loc.getZ());
            if (worldChanged) {
                despawnAllForSession(existing, false);
            }
            return existing;
        });
        reconcileSession(session, scheduleShard);
    }

    public void trackPlayerMove(Player player, Location from, Location to, @Nullable ShardedEventLoop scheduleShard) {
        if (player == null || to == null || to.getWorld() == null) {
            return;
        }
        PlayerViewSession session = sessions.get(player.getUniqueId());
        if (session == null) {
            trackPlayerJoinOrTeleport(player, to, scheduleShard);
            return;
        }

        int toChunkX = to.getBlockX() >> 4;
        int toChunkZ = to.getBlockZ() >> 4;
        boolean worldChanged = !session.worldName.equalsIgnoreCase(to.getWorld().getName());
        boolean chunkChanged = worldChanged || toChunkX != session.chunkX || toChunkZ != session.chunkZ;
        boolean blockChanged = chunkChanged
            || to.getBlockX() != from.getBlockX()
            || to.getBlockZ() != from.getBlockZ()
            || Math.abs(to.getBlockY() - from.getBlockY()) >= 1;

        session.updatePos(to.getWorld().getName(), to.getX(), to.getY(), to.getZ());
        if (worldChanged) {
            despawnAllForSession(session, false);
        }
        if (blockChanged) {
            reconcileSession(session, scheduleShard);
        }
    }

    public void untrackPlayer(UUID playerId) {
        PlayerViewSession session = sessions.remove(playerId);
        if (session != null) {
            despawnAllForSession(session, false);
        }
    }

    /**
     * Lock-free, Folia-async-safe lookup of the last tracked block position for {@code playerId}.
     */
    public @Nullable BlockPos trackedPlayerPos(UUID playerId) {
        PlayerViewSession session = sessions.get(playerId);
        if (session == null) {
            return null;
        }
        String world = session.worldName;
        if (world == null || world.isEmpty()) {
            return null;
        }
        return new BlockPos(
            world,
            (int) Math.floor(session.x),
            (int) Math.floor(session.y),
            (int) Math.floor(session.z)
        );
    }

    public Collection<User> viewersOf(UUID minionId) {
        Set<User> set = nodeViewers.get(minionId);
        return set == null ? List.of() : set;
    }

    public boolean hasHologramViewers(UUID minionId) {
        return !hologramViewersOf(minionId).isEmpty();
    }

    public Collection<User> hologramViewersOf(UUID minionId) {
        Set<User> set = nodeHologramViewers.get(minionId);
        return set == null ? List.of() : set;
    }

    public @Nullable MinionSceneNode node(UUID minionId) {
        return nodesById.get(minionId);
    }

    public void clearAll() {
        for (PlayerViewSession session : sessions.values()) {
            despawnAllForSession(session, true);
        }
        sessions.clear();
        worldChunkNodes.clear();
        nodesById.clear();
        nodeViewers.clear();
        nodeHologramViewers.clear();
    }

    private void reconcileSession(PlayerViewSession session, @Nullable ShardedEventLoop scheduleShard) {
        int maxEntitySq = entityViewDistanceSq.get();
        int maxHoloSq = hologramViewDistanceSq.get();
        int chunkRadius = Math.max(1, (int) Math.ceil(Math.sqrt(maxEntitySq) / 16.0) + 1);

        ConcurrentHashMap<Long, Set<MinionSceneNode>> worldChunks = worldChunkNodes.get(normalizeWorld(session.worldName));
        Set<UUID> desiredEntities = new HashSet<>();
        Set<UUID> desiredHolograms = new HashSet<>();

        if (worldChunks != null && !worldChunks.isEmpty()) {
            for (int dx = -chunkRadius; dx <= chunkRadius; dx++) {
                for (int dz = -chunkRadius; dz <= chunkRadius; dz++) {
                    long key = BlockPos.packChunkKey(session.chunkX + dx, session.chunkZ + dz);
                    Set<MinionSceneNode> bucket = worldChunks.get(key);
                    if (bucket == null || bucket.isEmpty()) {
                        continue;
                    }
                    for (MinionSceneNode node : bucket) {
                        double distSq = session.horizontalDistSq(node.position());
                        if (distSq <= maxEntitySq) {
                            desiredEntities.add(node.minionId());
                            if (node.isHologramEnabled() && distSq <= maxHoloSq) {
                                desiredHolograms.add(node.minionId());
                            }
                        }
                    }
                }
            }
        }

        Iterator<UUID> itHolo = session.spawnedHolograms.iterator();
        while (itHolo.hasNext()) {
            UUID id = itHolo.next();
            if (!desiredHolograms.contains(id) || !desiredEntities.contains(id)) {
                itHolo.remove();
                session.spawnedAlertIcons.remove(id);
                Set<User> holoSet = nodeHologramViewers.get(id);
                if (holoSet != null) {
                    holoSet.remove(session.user);
                }
                if (desiredEntities.contains(id)) {
                    MinionSceneNode node = nodesById.get(id);
                    if (node != null) {
                        dispatcher.writeOrSend(session.user, node.buildDestroyHologramPacket());
                    }
                }
            }
        }

        Iterator<UUID> itNodes = session.spawnedNodes.iterator();
        while (itNodes.hasNext()) {
            UUID id = itNodes.next();
            if (!desiredEntities.contains(id)) {
                itNodes.remove();
                session.spawnedAlertIcons.remove(id);
                Set<User> viewerSet = nodeViewers.get(id);
                if (viewerSet != null) {
                    viewerSet.remove(session.user);
                }
                MinionSceneNode node = nodesById.get(id);
                if (node != null) {
                    dispatcher.writeOrSend(session.user, node.buildDestroyAllPacket());
                }
            }
        }

        for (UUID id : desiredEntities) {
            MinionSceneNode node = nodesById.get(id);
            if (node == null) {
                continue;
            }
            boolean wantHolo = desiredHolograms.contains(id);
            if (!session.spawnedNodes.contains(id)) {
                spawnNodeForSession(session, node, wantHolo, scheduleShard);
            } else if (wantHolo && session.spawnedHolograms.add(id)) {
                nodeHologramViewers.computeIfAbsent(id, ignored -> ConcurrentHashMap.newKeySet()).add(session.user);
                if (node.isAlertIconVisible()) {
                    session.spawnedAlertIcons.add(id);
                }
                dispatcher.writeAtomicBundle(session.user, node.buildHologramSpawnPackets());
            } else if (wantHolo && node.isAlertIconVisible() && session.spawnedAlertIcons.add(id)) {
                dispatcher.writeAtomicBundle(session.user, node.buildAlertIconSpawnPackets());
            } else if ((!wantHolo || !node.isAlertIconVisible()) && session.spawnedAlertIcons.remove(id)) {
                dispatcher.writeOrSend(session.user, node.buildDestroyAlertIconPacket());
            }
        }
    }

    private void spawnNodeForSession(
        PlayerViewSession session,
        MinionSceneNode node,
        boolean withHologram,
        @Nullable ShardedEventLoop scheduleShard
    ) {
        UUID id = node.minionId();
        if (!session.spawnedNodes.add(id)) {
            return;
        }
        nodeViewers.computeIfAbsent(id, ignored -> ConcurrentHashMap.newKeySet()).add(session.user);

        List<PacketWrapper<?>> packets = new ArrayList<>(node.buildPrimarySpawnPackets());
        if (withHologram && node.isHologramEnabled() && session.spawnedHolograms.add(id)) {
            nodeHologramViewers.computeIfAbsent(id, ignored -> ConcurrentHashMap.newKeySet()).add(session.user);
            if (node.isAlertIconVisible()) {
                session.spawnedAlertIcons.add(id);
            }
            packets.addAll(node.buildHologramSpawnPackets());
        }
        dispatcher.writeAtomicBundle(session.user, packets);

        PacketWrapper<?> removeInfo = node.primary().buildDelayedPlayerInfoRemove();
        if (removeInfo != null && scheduleShard != null) {
            scheduleShard.scheduleDelayedMillis(() -> dispatcher.writeOrSend(session.user, removeInfo), 1000L);
        }
    }

    private void despawnAllForSession(PlayerViewSession session, boolean sendDestroy) {
        for (UUID id : session.spawnedNodes) {
            Set<User> viewers = nodeViewers.get(id);
            if (viewers != null) {
                viewers.remove(session.user);
            }
            Set<User> holoViewers = nodeHologramViewers.get(id);
            if (holoViewers != null) {
                holoViewers.remove(session.user);
            }
            if (sendDestroy) {
                MinionSceneNode node = nodesById.get(id);
                if (node != null) {
                    dispatcher.writeOrSend(session.user, node.buildDestroyAllPacket());
                }
            }
        }
        session.spawnedNodes.clear();
        session.spawnedHolograms.clear();
        session.spawnedAlertIcons.clear();
    }

    private static @Nullable User resolveUser(Player player) {
        try {
            return PacketEvents.getAPI().getPlayerManager().getUser(player);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String normalizeWorld(String world) {
        return world.toLowerCase(Locale.ROOT);
    }

    private static final class PlayerViewSession {
        private final UUID playerId;
        private final User user;
        private final Set<UUID> spawnedNodes = Collections.synchronizedSet(new HashSet<>());
        private final Set<UUID> spawnedHolograms = Collections.synchronizedSet(new HashSet<>());
        private final Set<UUID> spawnedAlertIcons = Collections.synchronizedSet(new HashSet<>());
        private volatile String worldName;
        private volatile double x;
        private volatile double y;
        private volatile double z;
        private volatile int chunkX;
        private volatile int chunkZ;

        private PlayerViewSession(UUID playerId, User user, String worldName, double x, double y, double z) {
            this.playerId = playerId;
            this.user = user;
            updatePos(worldName, x, y, z);
        }

        void updatePos(String worldName, double x, double y, double z) {
            this.worldName = worldName;
            this.x = x;
            this.y = y;
            this.z = z;
            this.chunkX = ((int) Math.floor(x)) >> 4;
            this.chunkZ = ((int) Math.floor(z)) >> 4;
        }

        double horizontalDistSq(BlockPos pos) {
            double dx = pos.centerX() - x;
            double dz = pos.centerZ() - z;
            return dx * dx + dz * dz;
        }
    }
}
