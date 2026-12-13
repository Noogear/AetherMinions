package com.aether.minions.runtime;

import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.protection.RegionIdentity;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.ChunkKey;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe spatial, owner, chunk, world, and region index for live {@link MinionActor} instances.
 * All range and region lookups operate strictly on indexed buckets (zero full-world scans),
 * and empty bucket sets are removed atomically on last-element deletion.
 */
public final class MinionSpatialRegistry {

    private final ConcurrentHashMap<UUID, MinionActor> actorsById = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Set<UUID>> actorIdsByOwner = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<UUID>> actorIdsByWorld = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ChunkKey, Set<UUID>> actorIdsByChunk = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<UUID>> actorIdsByRegion = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, String> regionKeyByActorId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<BlockPos, UUID> actorIdByPos = new ConcurrentHashMap<>();

    public void register(MinionActor actor) {
        MinionSnapshot snap = actor.snapshot();
        UUID id = actor.id();
        BlockPos pos = snap.position();
        actorsById.put(id, actor);
        actorIdByPos.put(pos, id);
        addIndex(actorIdsByOwner, snap.ownerId(), id);
        addIndex(actorIdsByWorld, pos.world().toLowerCase(Locale.ROOT), id);
        addIndex(actorIdsByChunk, new ChunkKey(pos.world(), pos.chunkX(), pos.chunkZ()), id);
    }

    public @Nullable MinionActor unregister(UUID minionId) {
        MinionActor actor = actorsById.remove(minionId);
        if (actor == null) {
            return null;
        }
        MinionSnapshot snap = actor.snapshot();
        BlockPos pos = snap.position();
        actorIdByPos.remove(pos, minionId);
        removeIndex(actorIdsByOwner, snap.ownerId(), minionId);
        removeIndex(actorIdsByWorld, pos.world().toLowerCase(Locale.ROOT), minionId);
        removeIndex(actorIdsByChunk, new ChunkKey(pos.world(), pos.chunkX(), pos.chunkZ()), minionId);
        String regionKey = regionKeyByActorId.remove(minionId);
        if (regionKey != null) {
            removeIndex(actorIdsByRegion, regionKey, minionId);
        }
        return actor;
    }

    public void updateRegionBinding(MinionActor actor, @Nullable String nextRegionKey) {
        regionKeyByActorId.compute(actor.id(), (id, previous) -> {
            if (actorsById.get(id) != actor || Objects.equals(previous, nextRegionKey)) {
                return previous;
            }
            if (previous != null) {
                removeIndex(actorIdsByRegion, previous, id);
            }
            if (nextRegionKey != null) {
                addIndex(actorIdsByRegion, nextRegionKey, id);
            }
            return nextRegionKey;
        });
    }

    public @Nullable MinionActor actor(UUID id) {
        return actorsById.get(id);
    }

    public @Nullable UUID actorIdAt(BlockPos pos) {
        return actorIdByPos.get(pos);
    }

    public boolean containsPosition(BlockPos pos) {
        return actorIdByPos.containsKey(pos);
    }

    public Collection<MinionActor> actors() {
        return actorsById.values();
    }

    public Set<UUID> actorIds() {
        return actorsById.keySet();
    }

    public Map<UUID, MinionActor> actorsMapView() {
        return Collections.unmodifiableMap(actorsById);
    }

    public boolean containsActor(UUID minionId) {
        return actorsById.containsKey(minionId);
    }

    public Set<UUID> ownerMinionIds(UUID ownerId) {
        Set<UUID> ids = actorIdsByOwner.get(ownerId);
        return ids == null ? Set.of() : ids;
    }

    public boolean hasMinionWithinDistance(@Nullable BlockPos target, double minDistance) {
        if (target == null || !(minDistance > 0.0)) return false;
        double square = minDistance * minDistance;
        int radius = (int) Math.ceil(minDistance / 16.0);
        // For huge configured radii visit occupied chunks only.
        if (radius > 64) {
            for (var entry : actorIdsByChunk.entrySet()) {
                if (nearby(entry.getValue(), target, square)) {
                    return true;
                }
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

    public List<MinionSnapshot> allSnapshots() {
        List<MinionSnapshot> out = new ArrayList<>(actorsById.size());
        for (MinionActor actor : actorsById.values()) {
            out.add(actor.snapshot());
        }
        return out;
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

    public int countAreaMinions(@Nullable String worldName, int centerChunkX, int centerChunkZ, int radiusChunks) {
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

    public int countRegionMinions(@Nullable RegionIdentity targetRegion, @Nullable String worldName) {
        if (targetRegion == null || worldName == null) {
            return 0;
        }
        Set<UUID> indexed = actorIdsByRegion.get(targetRegion.compositeKey());
        return indexed == null ? 0 : indexed.size();
    }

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

    public @Nullable MinionSnapshot findNearestSnapshotForOwner(UUID ownerId, BlockPos origin) {
        Set<UUID> ids = actorIdsByOwner.get(ownerId);
        if (ids == null || ids.isEmpty()) {
            return null;
        }
        MinionSnapshot best = null;
        double bestDistSq = Double.MAX_VALUE;
        for (UUID id : ids) {
            MinionActor actor = actorsById.get(id);
            if (actor == null) continue;
            MinionSnapshot s = actor.snapshot();
            if (!s.position().isSameWorld(origin)) continue;
            double distSq = s.position().distanceSquared(origin);
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                best = s;
            }
        }
        return best;
    }

    public int size() { return actorsById.size(); }
    public int ownerBucketCount() { return actorIdsByOwner.size(); }
    public int worldBucketCount() { return actorIdsByWorld.size(); }
    public int chunkBucketCount() { return actorIdsByChunk.size(); }
    public int regionBucketCount() { return actorIdsByRegion.size(); }

    public void clear() {
        actorsById.clear();
        actorIdsByOwner.clear();
        actorIdsByWorld.clear();
        actorIdsByChunk.clear();
        actorIdsByRegion.clear();
        regionKeyByActorId.clear();
        actorIdByPos.clear();
    }

    public static <K> void addIndex(ConcurrentHashMap<K, Set<UUID>> index, K key, UUID id) {
        index.compute(key, (_, ids) -> {
            if (ids == null) ids = ConcurrentHashMap.newKeySet();
            ids.add(id);
            return ids;
        });
    }

    public static <K> void removeIndex(ConcurrentHashMap<K, Set<UUID>> index, K key, UUID id) {
        index.computeIfPresent(key, (_, ids) -> {
            ids.remove(id);
            return ids.isEmpty() ? null : ids;
        });
    }
}
