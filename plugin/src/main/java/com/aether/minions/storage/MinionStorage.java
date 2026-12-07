package com.aether.minions.storage;

import com.aether.runtime.spatial.BlockPos;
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

    int DIRTY_CORE = 1;
    int DIRTY_STORAGE = 1 << 1;
    int DIRTY_TRUSTED = 1 << 2;
    int DIRTY_UPGRADES = 1 << 3;
    int DIRTY_ALL = DIRTY_CORE | DIRTY_STORAGE | DIRTY_TRUSTED | DIRTY_UPGRADES;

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
        List<MinionUpgradeEntry> upgrades,
        List<MinionStorageEntry> recoveryEscrow,
        List<MinionStorageEntry> reviewEscrow,
        int dirtyMask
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
            List<MinionStorageEntry> storage,
            @Nullable byte[] customToolBytes,
            long lastWorkAt,
            List<MinionUpgradeEntry> upgrades,
            List<MinionStorageEntry> recoveryEscrow,
            List<MinionStorageEntry> reviewEscrow
        ) {
            this(
                id, ownerId, ownerName, jobId, customName, position, facing, level, stats, exp, hunger,
                skinId, linkedChest, settings, trustedPlayers, storage, customToolBytes, lastWorkAt,
                upgrades, recoveryEscrow, reviewEscrow, DIRTY_ALL
            );
        }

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
                skinId, linkedChest, settings, trustedPlayers, storage, null, 0L, List.of(), List.of(), List.of(), DIRTY_ALL
            );
        }
    }

    CompletableFuture<Void> init();

    CompletableFuture<List<StoredMinion>> loadAll();

    CompletableFuture<Void> saveBatch(Collection<StoredMinion> minions);

    CompletableFuture<Void> deleteMinion(UUID minionId);

    CompletableFuture<Void> appendLogs(Collection<MinionLogEntry> logs);

    default CompletableFuture<Integer> pruneLogsOlderThan(long cutoffTimestampMs) {
        return CompletableFuture.completedFuture(0);
    }

    default CompletableFuture<Integer> pruneLogsExceedingRows(int maxRows) {
        return CompletableFuture.completedFuture(0);
    }

    CompletableFuture<List<MinionLogEntry>> queryLogsByOwner(UUID ownerId, int page, int pageSize);

    CompletableFuture<Integer> countLogsByOwner(UUID ownerId);

    CompletableFuture<List<MinionLogEntry>> queryAllLogs(int page, int pageSize);

    CompletableFuture<Integer> countAllLogs();

    default List<MinionLogEntry> queryLogsByOwnerSync(UUID ownerId, int page, int pageSize) {
        return queryLogsByOwner(ownerId, page, pageSize).join();
    }

    default int countLogsByOwnerSync(UUID ownerId) {
        return countLogsByOwner(ownerId).join();
    }

    default List<MinionLogEntry> queryAllLogsSync(int page, int pageSize) {
        return queryAllLogs(page, pageSize).join();
    }

    default int countAllLogsSync() {
        return countAllLogs().join();
    }

    void close();
}
