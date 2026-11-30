package com.aether.minions.storage;

import com.aether.minions.api.model.BlockPos;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.api.model.MinionUpgradeEntry;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Pure async persistence port backed by HikariCP + SQLite WAL / MySQL without ORM reflection.
 */
public interface MinionStorage {

    record StoredMinion(
        UUID id,
        UUID ownerId,
        String ownerName,
        String jobId,
        String customName,
        BlockPos position,
        MinionFacing facing,
        int level,
        long stats,
        int exp,
        int hunger,
        @Nullable String skinId,
        @Nullable BlockPos linkedChest,
        MinionSettings settings,
        Set<UUID> trustedPlayers,
        List<MinionStorageEntry> storage,
        @Nullable byte[] customToolBytes,
        long lastWorkAt,
        List<MinionUpgradeEntry> upgrades
    ) {
        public StoredMinion(
            UUID id,
            UUID ownerId,
            String ownerName,
            String jobId,
            String customName,
            BlockPos position,
            MinionFacing facing,
            int level,
            long stats,
            int exp,
            int hunger,
            @Nullable String skinId,
            @Nullable BlockPos linkedChest,
            MinionSettings settings,
            Set<UUID> trustedPlayers,
            List<MinionStorageEntry> storage
        ) {
            this(
                id, ownerId, ownerName, jobId, customName, position, facing, level, stats, exp, hunger,
                skinId, linkedChest, settings, trustedPlayers, storage, null, 0L, List.of()
            );
        }
    }

    CompletableFuture<Void> init();

    CompletableFuture<List<StoredMinion>> loadAll();

    CompletableFuture<Void> saveBatch(Collection<StoredMinion> minions);

    CompletableFuture<Void> deleteMinion(UUID minionId);

    CompletableFuture<Void> appendLogs(Collection<MinionLogEntry> logs);

    CompletableFuture<List<MinionLogEntry>> queryLogsByOwner(UUID ownerId, int page, int pageSize);

    CompletableFuture<Integer> countLogsByOwner(UUID ownerId);

    CompletableFuture<List<MinionLogEntry>> queryAllLogs(int page, int pageSize);

    CompletableFuture<Integer> countAllLogs();

    void close();
}
