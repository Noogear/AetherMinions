package com.aetherminions.runtime;

import com.aetherminions.packet.PacketDispatcher;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Pool of phased single-writer {@link WorkerShard} event loops with least-loaded actor binding.
 */
public final class WorkerShardGroup {

    private final WorkerShard[] shards;

    public WorkerShardGroup(
        int configuredWorkers,
        @Nullable PacketDispatcher packetDispatcher,
        @Nullable Consumer<Throwable> errorHandler
    ) {
        int count = resolveWorkerCount(configuredWorkers);
        this.shards = new WorkerShard[count];
        for (int i = 0; i < count; i++) {
            this.shards[i] = new WorkerShard(i, count, "AetherMinions-Shard-" + i, packetDispatcher, errorHandler);
        }
    }

    public static int resolveWorkerCount(int configured) {
        if (configured <= 0) {
            int auto = Runtime.getRuntime().availableProcessors() / 2;
            return Math.max(1, Math.min(4, auto));
        }
        return Math.max(1, Math.min(8, configured));
    }

    public void startAll() {
        for (WorkerShard shard : shards) {
            shard.start();
        }
    }

    public WorkerShard assignLeastLoaded() {
        WorkerShard best = shards[0];
        int bestLoad = best.assignedLoad();
        for (int i = 1; i < shards.length; i++) {
            int load = shards[i].assignedLoad();
            if (load < bestLoad) {
                best = shards[i];
                bestLoad = load;
            }
        }
        best.incrementAssignedLoad();
        return best;
    }

    public WorkerShard primaryShard() {
        return shards[0];
    }

    public WorkerShard shardFor(UUID id) {
        int idx = Math.floorMod(id.hashCode(), shards.length);
        return shards[idx];
    }

    public int workerCount() {
        return shards.length;
    }

    public List<WorkerShard> shards() {
        return Arrays.asList(shards);
    }

    public void shutdownAll(long timeoutMillis) {
        long perShard = Math.max(200L, timeoutMillis / Math.max(1, shards.length));
        for (WorkerShard shard : shards) {
            shard.shutdown(perShard);
        }
    }
}
