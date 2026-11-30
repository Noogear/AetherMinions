package com.aether.minions.runtime;

import com.aether.runtime.spatial.LoadedChunkRegistry;

import com.aether.minions.api.model.BlockPos;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.plugin.Plugin;

import java.util.Locale;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Budgeted Chunk-Scoped Folia/Paper Region Bridge.
 * <p>
 * Groups queued region-thread tasks by {@code (world, chunkX, chunkZ)}—chunks never span multiple
 * Folia regions—and caps the number of world-mutating actions executed per chunk drain cycle so
 * dense minion farms cannot starve region or main ticks.
 */
public final class RegionWorkDispatcher {

    private final Plugin plugin;
    private final LoadedChunkRegistry loadedChunks;
    private final ConcurrentHashMap<ChunkBucketKey, ChunkQueue> chunkQueues = new ConcurrentHashMap<>();
    private final AtomicInteger maxActionsPerChunkDrain = new AtomicInteger(12);
    private final AtomicBoolean acceptingWork = new AtomicBoolean(true);

    public RegionWorkDispatcher(Plugin plugin, LoadedChunkRegistry loadedChunks, int maxActionsPerChunkDrain) {
        this.plugin = plugin;
        this.loadedChunks = loadedChunks;
        this.maxActionsPerChunkDrain.set(Math.max(1, maxActionsPerChunkDrain));
    }

    public void setMaxActionsPerChunkDrain(int budget) {
        maxActionsPerChunkDrain.set(Math.max(1, budget));
    }

    public int maxActionsPerChunkDrain() {
        return maxActionsPerChunkDrain.get();
    }

    public boolean submitChunkTask(BlockPos anchor, Runnable regionTask) {
        if (!acceptingWork.get() || anchor == null || regionTask == null || !loadedChunks.isLoaded(anchor.world(), anchor.chunkX(), anchor.chunkZ())) {
            return false;
        }
        ChunkBucketKey key = new ChunkBucketKey(
            anchor.world().toLowerCase(Locale.ROOT),
            anchor.chunkX(),
            anchor.chunkZ()
        );
        ChunkQueue bucket = chunkQueues.computeIfAbsent(key, ignored -> new ChunkQueue(anchor));
        bucket.tasks.offer(regionTask);
        scheduleDrainIfIdle(key, bucket);
        return true;
    }

    private void scheduleDrainIfIdle(ChunkBucketKey key, ChunkQueue bucket) {
        if (!acceptingWork.get() || !bucket.scheduled.compareAndSet(false, true)) {
            return;
        }
        World world = Bukkit.getServer() != null ? Bukkit.getWorld(bucket.worldName) : null;
        if (world == null || !plugin.isEnabled()) {
            bucket.scheduled.set(false);
            bucket.tasks.clear();
            return;
        }
        Location loc = new Location(world, (key.chunkX << 4) + 8.0, bucket.anchorY, (key.chunkZ << 4) + 8.0);
        Bukkit.getRegionScheduler().execute(plugin, loc, () -> drainBucket(key, bucket));
    }

    private void drainBucket(ChunkBucketKey key, ChunkQueue bucket) {
        try {
            if (!acceptingWork.get() || !loadedChunks.isLoaded(bucket.worldName, key.chunkX, key.chunkZ)) {
                bucket.tasks.clear();
                return;
            }
            int budget = maxActionsPerChunkDrain.get();
            int processed = 0;
            Runnable task;
            while (processed < budget && (task = bucket.tasks.poll()) != null) {
                try {
                    task.run();
                } catch (Throwable ex) {
                    plugin.getLogger().warning("Region task error at " + key + ": " + ex.getMessage());
                }
                processed++;
            }
        } finally {
            bucket.scheduled.set(false);
            if (!bucket.tasks.isEmpty() && acceptingWork.get()) {
                scheduleDrainIfIdle(key, bucket);
            } else if (bucket.tasks.isEmpty()) {
                chunkQueues.remove(key, bucket);
            }
        }
    }

    public void shutdown() {
        acceptingWork.set(false);
        for (ChunkQueue queue : chunkQueues.values()) {
            queue.tasks.clear();
        }
        chunkQueues.clear();
    }

    private record ChunkBucketKey(String worldLower, int chunkX, int chunkZ) {
    }

    private static final class ChunkQueue {
        private final String worldName;
        private final int anchorY;
        private final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
        private final AtomicBoolean scheduled = new AtomicBoolean(false);

        private ChunkQueue(BlockPos anchor) {
            this.worldName = anchor.world();
            this.anchorY = anchor.y();
        }
    }
}
