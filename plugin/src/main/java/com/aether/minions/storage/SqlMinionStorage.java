package com.aether.minions.storage;

import com.aether.database.AetherDatabase;
import com.aether.database.AppendBatcher;
import com.aether.database.DatabaseBackupHelper;
import com.aether.database.DatabaseConfig;
import com.aether.database.SchemaMigration;
import com.aether.database.SchemaMigrator;
import com.aether.database.SqlExpr;
import com.aether.database.SqlReadSession;
import com.aether.database.SqlWriteSession;
import com.aether.item.InventorySerializer;
import com.aether.item.ItemComponents;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.api.model.MinionUpgradeEntry;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.stream.Gatherers;

public final class SqlMinionStorage implements MinionStorage {
    private final AetherDatabase database;
    private final Path dataRoot;
    private final Executor ioExecutor;
    private final AppendBatcher<MinionLogRow> logs;

    public SqlMinionStorage(File dataFolder, DatabaseConfig settings, Executor ioExecutor) {
        this.ioExecutor = Objects.requireNonNull(ioExecutor);
        dataRoot = dataFolder.toPath();
        database = AetherDatabase.builder(dataRoot, settings.withDefaultPrefix("aetherminions_"))
                .poolName("AetherMinionsPool").build();
        logs = new AppendBatcher<>(1_024, Duration.ofSeconds(1),
                rows -> database.repo(MinionLogRowTable.INSTANCE).insertBatchAsyncOwned(rows));
    }

    @Override
    public CompletableFuture<Void> init() {
        return CompletableFuture.runAsync(() -> {
            try {
                database.initialize();
                backupSqlite();
                SchemaMigrator.migrate(database, List.of(SchemaMigration.of(1, tx -> tx.ensureTables(
                        MinionRowTable.INSTANCE, MinionUpgradeRowTable.INSTANCE, MinionStorageRowTable.INSTANCE,
                        MinionTrustedRowTable.INSTANCE, MinionLogRowTable.INSTANCE))));
            } catch (SQLException | RuntimeException ex) {
                database.close();
                throw new IllegalStateException("初始化 AetherMinions 数据库失败", ex);
            }
        }, ioExecutor);
    }

    private void backupSqlite() {
        var config = database.config();
        if (!config.isSqlite()) {
            return;
        }
        try {
            Path dbFile = config.resolvedSqlitePath(dataRoot);
            if (Files.isRegularFile(dbFile) && Files.size(dbFile) > 0) {
                Path backupsDir = dataRoot.resolve("backups");
                Path target = backupsDir.resolve(DatabaseBackupHelper.resolveBackupFileName("startup-db", null, ".db"));
                DatabaseBackupHelper.backupSqliteOnline(database, target);
                DatabaseBackupHelper.pruneOldBackups(backupsDir, ".db", 3);
            }
        } catch (Exception ex) {
            System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING, "Minion startup backup failed", ex);
        }
    }

    @Override
    public CompletableFuture<List<StoredMinion>> loadAll() {
        return database.readAsync(session -> {
            Map<UUID, Set<UUID>> trusted = new HashMap<>();
            session.repo(MinionTrustedRowTable.INSTANCE).findAll(row ->
                    trusted.computeIfAbsent(row.minionId(), ignored -> new HashSet<>()).add(row.playerId()));

            Map<UUID, List<MinionStorageEntry>> inventory = new HashMap<>();
            Map<UUID, List<MinionStorageEntry>> escrow = new HashMap<>();
            Map<UUID, List<MinionStorageEntry>> review = new HashMap<>();
            session.repo(MinionStorageRowTable.INSTANCE).findAll(row -> {
                if (row.amount() <= 0 || row.itemBytes().length == 0) {
                    return;
                }
                try {
                    var item = InventorySerializer.deserializeItem(row.itemBytes());
                    if (item != null) {
                        var target = row.reviewRequired() ? review : row.recoveryEscrow() ? escrow : inventory;
                        target.computeIfAbsent(row.minionId(), ignored -> new ArrayList<>())
                                .add(new MinionStorageEntry(row.entryId(), item, row.amount(), row.itemBytes()));
                    }
                } catch (RuntimeException ex) {
                    System.getLogger(getClass().getName()).log(System.Logger.Level.WARNING,
                            "Cannot deserialize minion storage item " + row.entryId(), ex);
                }
            });

            Map<UUID, List<MinionUpgradeEntry>> upgrades = new HashMap<>();
            session.select(MinionUpgradeRowTable.INSTANCE).orderBy(MinionUpgradeRowTable.SLOT_INDEX, false)
                    .forEach(row -> upgrades.computeIfAbsent(row.minionId(), ignored -> new ArrayList<>())
                            .add(new MinionUpgradeEntry(row.slotIndex(), row.moduleId(), row.itemBytes(), row.expireAt())));

            List<StoredMinion> result = new ArrayList<>();
            session.repo(MinionRowTable.INSTANCE).findAll(row -> {
                UUID id = row.uuid();
                result.add(new StoredMinion(id, row.ownerId(), row.ownerName(), row.jobId(), row.customName(),
                        row.position(), row.facing(), row.level(), row.stats(), row.exp(), row.hunger(), row.skinId(),
                        row.linkedChest(), row.settings(), trusted.getOrDefault(id, Set.of()), inventory.getOrDefault(id, List.of()),
                        row.customTool(), row.lastWorkAt(), upgrades.getOrDefault(id, List.of()),
                        escrow.getOrDefault(id, List.of()), review.getOrDefault(id, List.of())));
            });
            return result;
        });
    }

    @Override
    public CompletableFuture<Void> saveBatch(Collection<StoredMinion> minions) {
        if (minions == null || minions.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        var snapshots = List.copyOf(minions);
        return database.transactionAsync(tx -> {
            var chunks = snapshots.stream().gather(Gatherers.windowFixed(1_024)).iterator();
            while (chunks.hasNext()) {
                saveChunk(tx, chunks.next());
            }
            return null;
        });
    }

    private static void saveChunk(SqlWriteSession tx, List<StoredMinion> minions) throws SQLException {
        tx.repo(MinionRowTable.INSTANCE).upsertBatch(minions.stream().map(MinionRow::from).toList());
        List<UUID> dirtyStorage = new ArrayList<>();
        List<UUID> dirtyTrusted = new ArrayList<>();
        List<UUID> dirtyUpgrades = new ArrayList<>();
        List<MinionStorageRow> items = new ArrayList<>();
        List<MinionTrustedRow> trusted = new ArrayList<>();
        List<MinionUpgradeRow> upgrades = new ArrayList<>();
        for (var minion : minions) {
            var id = minion.id();
            int mask = minion.dirtyMask() == 0 ? DIRTY_ALL : minion.dirtyMask();
            if ((mask & DIRTY_STORAGE) != 0) {
                dirtyStorage.add(id);
                snapshotItems(items, id, minion.storage(), false, false);
                snapshotItems(items, id, minion.recoveryEscrow(), true, false);
                snapshotItems(items, id, minion.reviewEscrow(), true, true);
            }
            if ((mask & DIRTY_TRUSTED) != 0) {
                dirtyTrusted.add(id);
                for (UUID player : minion.trustedPlayers()) {
                    trusted.add(new MinionTrustedRow(id, player));
                }
            }
            if ((mask & DIRTY_UPGRADES) != 0) {
                dirtyUpgrades.add(id);
                if (minion.upgrades() != null) {
                    for (var upgrade : minion.upgrades()) {
                        upgrades.add(new MinionUpgradeRow(id, upgrade.slotIndex(), upgrade.moduleId(),
                                upgrade.itemBytes(), upgrade.expireAt()));
                    }
                }
            }
        }
        if (!dirtyStorage.isEmpty()) {
            tx.delete(MinionStorageRowTable.INSTANCE).executeBatchBy(MinionStorageRowTable.MINION_ID, dirtyStorage);
            tx.repo(MinionStorageRowTable.INSTANCE).insertBatch(items);
        }
        if (!dirtyTrusted.isEmpty()) {
            tx.delete(MinionTrustedRowTable.INSTANCE).executeBatchBy(MinionTrustedRowTable.MINION_ID, dirtyTrusted);
            tx.repo(MinionTrustedRowTable.INSTANCE).insertBatch(trusted);
        }
        if (!dirtyUpgrades.isEmpty()) {
            tx.delete(MinionUpgradeRowTable.INSTANCE).executeBatchBy(MinionUpgradeRowTable.MINION_ID, dirtyUpgrades);
            tx.repo(MinionUpgradeRowTable.INSTANCE).insertBatch(upgrades);
        }
    }

    private static void snapshotItems(List<MinionStorageRow> rows, UUID id, List<MinionStorageEntry> entries,
                                      boolean escrow, boolean review) {
        for (var item : entries) {
            if (item.amount() > 0 && !ItemComponents.isAir(item.material())) {
                rows.add(new MinionStorageRow(item.entryId(), id, item.serializedBytesReadOnly(), item.amount(), escrow, review));
            }
        }
    }

    @Override
    public CompletableFuture<Void> deleteMinion(UUID minionId) {
        return database.repo(MinionRowTable.INSTANCE).deleteByIdGroupedAsync(minionId).thenApply(_ -> null);
    }

    @Override
    public CompletableFuture<Void> appendLogs(Collection<MinionLogEntry> entries) {
        if (entries == null || entries.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        List<MinionLogRow> rows = new ArrayList<>(entries.size());
        for (MinionLogEntry entry : entries) {
            rows.add(MinionLogRow.from(entry));
        }
        return logs.appendAll(rows);
    }

    @Override
    public CompletableFuture<Integer> pruneLogsOlderThan(long cutoffTimestampMs) {
        return database.writeAsync(tx -> tx.delete(MinionLogRowTable.INSTANCE)
                .where(MinionLogRowTable.CREATED_AT.lt(cutoffTimestampMs)).execute());
    }

    @Override
    public CompletableFuture<Integer> pruneLogsExceedingRows(int maxRows) {
        if (maxRows <= 0) {
            return CompletableFuture.completedFuture(0);
        }
        return database.writeAsync(tx -> tx.exec("""
                DELETE FROM {{logs}}
                WHERE id < (SELECT MIN(id) FROM (SELECT id FROM {{logs}} ORDER BY id DESC LIMIT :keep) AS keep_rows)
                """).bind("keep", maxRows).execute());
    }

    @Override
    public CompletableFuture<List<MinionLogEntry>> queryLogsByOwner(UUID ownerId, int page, int pageSize) {
        return queryLogs(MinionLogRowTable.OWNER_ID.eq(ownerId), page, pageSize);
    }

    @Override
    public CompletableFuture<Integer> countLogsByOwner(UUID ownerId) {
        return database.readAsync(s -> Math.toIntExact(s.select(MinionLogRowTable.INSTANCE)
                .where(MinionLogRowTable.OWNER_ID.eq(ownerId)).count()));
    }

    @Override
    public CompletableFuture<List<MinionLogEntry>> queryAllLogs(int page, int pageSize) {
        return queryLogs(null, page, pageSize);
    }

    private CompletableFuture<List<MinionLogEntry>> queryLogs(SqlExpr<MinionLogRow> filter, int page, int pageSize) {
        int limit = Math.max(1, pageSize);
        int offset = Math.multiplyExact(Math.max(0, page), limit);
        return database.readAsync(s -> logPage(s, filter, limit, offset));
    }

    private static List<MinionLogEntry> logPage(SqlReadSession session, SqlExpr<MinionLogRow> filter,
                                                int limit, int offset) throws SQLException {
        return session.select(MinionLogRowTable.INSTANCE).where(filter)
                .orderBy(MinionLogRowTable.CREATED_AT, true).orderBy(MinionLogRowTable.ID, true)
                .limit(limit).offset(offset).list().stream().map(MinionLogRow::toDomain).toList();
    }

    @Override
    public CompletableFuture<Integer> countAllLogs() {
        return database.readAsync(s -> Math.toIntExact(s.repo(MinionLogRowTable.INSTANCE).count()));
    }

    @Override
    public void close() {
        try {
            logs.close();
        } finally {
            database.close();
        }
    }
}
