package com.aether.minions.storage;

import com.aether.database.AetherDatabase;
import com.aether.database.DatabaseBackupHelper;
import com.aether.database.DatabaseConfig;
import com.aether.database.SchemaMigration;
import com.aether.database.SchemaMigrator;
import com.aether.database.SqlDialect;
import com.aether.item.InventorySerializer;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.api.model.MinionUpgradeEntry;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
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

/**
 * Zero-ORM batched SQL persistence using Paper's native {@link ItemStack#serializeAsBytes()}
 * over SQLite WAL (single synchronized connection) or HikariCP MySQL/MariaDB pool.
 */
public final class SqlMinionStorage implements MinionStorage {

    private final AetherDatabase database;
    private final Path dataRoot;
    private final DatabaseConfig dbConfig;
    private final Executor ioExecutor;
    private final @Nullable com.aether.loop.BackgroundIoExecutor sqliteWriter;
    private final String minionsTable;
    private final String upgradesTable;
    private final String storageTable;
    private final String trustedTable;
    private final String logsTable;

    public SqlMinionStorage(File dataFolder, DatabaseConfig settings, Executor ioExecutor) {
        Objects.requireNonNull(dataFolder, "dataFolder");
        Objects.requireNonNull(settings, "settings");
        this.dbConfig = settings.withDefaultPrefix("aetherminions_");
        this.sqliteWriter = "SQLITE".equals(dbConfig.normalizedType())
                ? new com.aether.loop.BackgroundIoExecutor("AetherMinions-SQLite", 1) : null;
        this.ioExecutor = sqliteWriter != null ? sqliteWriter : Objects.requireNonNull(ioExecutor, "ioExecutor");
        this.dataRoot = dataFolder.toPath();
        this.database = new AetherDatabase(dataFolder.toPath(), dbConfig, "AetherMinionsPool");
        this.minionsTable = database.table("minions");
        this.upgradesTable = database.table("upgrades");
        this.storageTable = database.table("storage");
        this.trustedTable = database.table("trusted");
        this.logsTable = database.table("logs");
    }

    @Override
    public CompletableFuture<Void> init() {
        return CompletableFuture.runAsync(() -> {
            try {
                database.initialize();
                if ("SQLITE".equals(dbConfig.normalizedType())) {
                    Path dbFile = dataRoot.resolve(dbConfig.file());
                    if (Files.isRegularFile(dbFile)) {
                        try {
                            if (Files.size(dbFile) > 0L) {
                                Path backupsDir = dataRoot.resolve("backups");
                                Path backupTarget = backupsDir.resolve(
                                    DatabaseBackupHelper.resolveBackupFileName("startup-db", null, ".db")
                                );
                                withConnection(conn -> {
                                    DatabaseBackupHelper.backupSqliteOnline(conn, backupTarget);
                                    return null;
                                });
                                DatabaseBackupHelper.pruneOldBackups(backupsDir, ".db", 3);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
                SchemaMigrator.migrate(database, List.of(
                    new SchemaMigration() {
                        @Override
                        public int version() {
                            return 1;
                        }

                        @Override
                        public void apply(Connection conn, SqlDialect dialect, String prefix) throws SQLException {
                            try (Statement st = conn.createStatement()) {
                                createSchema(st, dialect);
                            }
                        }
                    }
                ));
            } catch (Exception ex) {
                throw new IllegalStateException("初始化 AetherMinions 数据库失败", ex);
            }
        }, ioExecutor);
    }

    private void createSchema(Statement st, SqlDialect dialect) throws SQLException {
        String blob = dialect.blobType();
        st.execute("""
            CREATE TABLE IF NOT EXISTS %s (
              uuid VARCHAR(36) PRIMARY KEY,
              owner_id VARCHAR(36) NOT NULL,
              owner_name VARCHAR(32) NOT NULL,
              job_id VARCHAR(64) NOT NULL,
              custom_name VARCHAR(128) NOT NULL,
              world VARCHAR(128) NOT NULL,
              x INT NOT NULL,
              y INT NOT NULL,
              z INT NOT NULL,
              facing VARCHAR(16) NOT NULL,
              level INT NOT NULL,
              stats BIGINT NOT NULL,
              exp INT NOT NULL,
              hunger INT NOT NULL,
              skin_id VARCHAR(64),
              chest_world VARCHAR(128),
              chest_x INT,
              chest_y INT,
              chest_z INT,
              working BOOLEAN NOT NULL,
              hologram_enabled BOOLEAN NOT NULL,
              particle_enabled BOOLEAN NOT NULL,
              selected_particle VARCHAR(64),
              storage_enabled BOOLEAN NOT NULL,
              custom_tool %s,
              last_work_at BIGINT NOT NULL DEFAULT 0
            )
            """.formatted(minionsTable, blob));

        st.execute("""
            CREATE TABLE IF NOT EXISTS %s (
              minion_id VARCHAR(36) NOT NULL,
              slot_index INT NOT NULL,
              module_id VARCHAR(64) NOT NULL,
              item_bytes %s NOT NULL,
              expire_at BIGINT NOT NULL,
              PRIMARY KEY (minion_id, slot_index)
            )
            """.formatted(upgradesTable, blob));

        st.execute("""
            CREATE TABLE IF NOT EXISTS %s (
              entry_id VARCHAR(36) PRIMARY KEY,
              minion_id VARCHAR(36) NOT NULL,
              item_bytes %s NOT NULL,
              amount INT NOT NULL,
              recovery_escrow BOOLEAN NOT NULL DEFAULT FALSE,
              review_required BOOLEAN NOT NULL DEFAULT FALSE
            )
            """.formatted(storageTable, blob));
        SchemaMigrator.ensureIndex(st.getConnection(), dialect, storageTable, "idx_" + storageTable + "_minion", false, "minion_id");
        SchemaMigrator.ensureIndex(st.getConnection(), dialect, minionsTable, "idx_" + minionsTable + "_owner", false, "owner_id");
        SchemaMigrator.ensureIndex(st.getConnection(), dialect, minionsTable, "idx_" + minionsTable + "_world_pos", false, "world", "x", "z");

        st.execute("""
            CREATE TABLE IF NOT EXISTS %s (
              minion_id VARCHAR(36) NOT NULL,
              player_id VARCHAR(36) NOT NULL,
              PRIMARY KEY (minion_id, player_id)
            )
            """.formatted(trustedTable));

        String autoId = dialect.autoIncrementPrimaryKey();
        st.execute("""
            CREATE TABLE IF NOT EXISTS %s (
              id %s,
              minion_id VARCHAR(36) NOT NULL,
              owner_id VARCHAR(36) NOT NULL,
              actor_id VARCHAR(36) NOT NULL,
              actor_name VARCHAR(32) NOT NULL,
              log_type VARCHAR(32) NOT NULL,
              detail VARCHAR(255),
              created_at BIGINT NOT NULL
            )
            """.formatted(logsTable, autoId));
        SchemaMigrator.ensureIndex(st.getConnection(), dialect, logsTable, "idx_" + logsTable + "_owner_time",
                false, "owner_id", "created_at DESC");
    }

    @Override
    public CompletableFuture<List<StoredMinion>> loadAll() {
        return CompletableFuture.supplyAsync(() -> withConnection(conn -> {
            Map<UUID, Set<UUID>> trustedByMinion = new HashMap<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT minion_id, player_id FROM " + trustedTable);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID minionId = UUID.fromString(rs.getString(1));
                    UUID playerId = UUID.fromString(rs.getString(2));
                    trustedByMinion.computeIfAbsent(minionId, ignored -> new HashSet<>()).add(playerId);
                }
            }

            Map<UUID, List<MinionStorageEntry>> storageByMinion = new HashMap<>();
            Map<UUID, List<MinionStorageEntry>> escrowByMinion = new HashMap<>();
            Map<UUID, List<MinionStorageEntry>> reviewByMinion = new HashMap<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT entry_id, minion_id, item_bytes, amount, recovery_escrow, review_required FROM " + storageTable);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID entryId = UUID.fromString(rs.getString(1));
                    UUID minionId = UUID.fromString(rs.getString(2));
                    byte[] raw = rs.getBytes(3);
                    int amount = rs.getInt(4);
                    if (raw != null && raw.length > 0 && amount > 0) {
                        try {
                            ItemStack item = InventorySerializer.deserializeItem(raw);
                            if (item != null) {
                                MinionStorageEntry entry = new MinionStorageEntry(entryId, item, amount, raw);
                                var inventory = rs.getBoolean(6) ? reviewByMinion : rs.getBoolean(5) ? escrowByMinion : storageByMinion;
                                inventory.computeIfAbsent(minionId, ignored -> new ArrayList<>())
                                    .add(entry);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }

            Map<UUID, List<MinionUpgradeEntry>> upgradesByMinion = new HashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT minion_id, slot_index, module_id, item_bytes, expire_at FROM " + upgradesTable + " ORDER BY slot_index ASC");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID minionId = UUID.fromString(rs.getString(1));
                    int slotIndex = rs.getInt(2);
                    String moduleId = rs.getString(3);
                    byte[] raw = rs.getBytes(4);
                    long expireAt = rs.getLong(5);
                    if (moduleId != null && !moduleId.isBlank()) {
                        upgradesByMinion.computeIfAbsent(minionId, ignored -> new ArrayList<>())
                            .add(new MinionUpgradeEntry(slotIndex, moduleId, raw != null ? raw : new byte[0], expireAt));
                    }
                }
            }

            List<StoredMinion> result = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("""
                     SELECT uuid, owner_id, owner_name, job_id, custom_name, world, x, y, z, facing,
                            level, stats, exp, hunger, skin_id, chest_world, chest_x, chest_y, chest_z,
                            working, hologram_enabled, particle_enabled, selected_particle, storage_enabled,
                            custom_tool, last_work_at
                     FROM %s
                     """.formatted(minionsTable));
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID id = UUID.fromString(rs.getString(1));
                    UUID ownerId = UUID.fromString(rs.getString(2));
                    String ownerName = rs.getString(3);
                    String jobId = rs.getString(4);
                    String customName = rs.getString(5);
                    BlockPos pos = new BlockPos(rs.getString(6), rs.getInt(7), rs.getInt(8), rs.getInt(9));
                    MinionFacing facing = MinionFacing.valueOf(rs.getString(10));
                    int level = rs.getInt(11);
                    long stats = rs.getLong(12);
                    int exp = rs.getInt(13);
                    int hunger = rs.getInt(14);
                    String skinId = rs.getString(15);
                    String chestWorld = rs.getString(16);
                    BlockPos linkedChest = chestWorld != null
                        ? new BlockPos(chestWorld, rs.getInt(17), rs.getInt(18), rs.getInt(19))
                        : null;
                    MinionSettings settings = new MinionSettings(
                        rs.getBoolean(20),
                        rs.getBoolean(21),
                        rs.getBoolean(22),
                        rs.getString(23),
                        rs.getBoolean(24)
                    );
                    byte[] customTool = rs.getBytes(25);
                    long lastWorkAt = rs.getLong(26);
                    result.add(new StoredMinion(
                        id, ownerId, ownerName, jobId, customName, pos, facing, level, stats, exp, hunger, skinId,
                        linkedChest, settings,
                        trustedByMinion.getOrDefault(id, Set.of()),
                        storageByMinion.getOrDefault(id, List.of()),
                        customTool,
                        lastWorkAt,
                        upgradesByMinion.getOrDefault(id, List.of()),
                        escrowByMinion.getOrDefault(id, List.of()),
                        reviewByMinion.getOrDefault(id, List.of())
                    ));
                }
            }
            return result;
        }), ioExecutor);
    }

    @Override
    public CompletableFuture<Void> saveBatch(Collection<StoredMinion> minions) {
        if (minions == null || minions.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        List<StoredMinion> pending = List.copyOf(minions);
        return CompletableFuture.runAsync(() -> pending.stream()
                .gather(java.util.stream.Gatherers.windowFixed(256))
                .forEach(this::saveChunk), ioExecutor);
    }

    private void saveChunk(List<StoredMinion> snapshot) {
        withTransaction(conn -> {
            String upsertSql = database.dialect().upsertSql(
                minionsTable,
                List.of(
                    "uuid", "owner_id", "owner_name", "job_id", "custom_name", "world", "x", "y", "z", "facing",
                    "level", "stats", "exp", "hunger", "skin_id", "chest_world", "chest_x", "chest_y", "chest_z",
                    "working", "hologram_enabled", "particle_enabled", "selected_particle", "storage_enabled",
                    "custom_tool", "last_work_at"
                ),
                List.of("uuid"),
                List.of(
                    "owner_name", "job_id", "custom_name", "world", "x", "y", "z", "facing",
                    "level", "stats", "exp", "hunger", "skin_id", "chest_world", "chest_x", "chest_y", "chest_z",
                    "working", "hologram_enabled", "particle_enabled", "selected_particle", "storage_enabled",
                    "custom_tool", "last_work_at"
                )
            );

            try (PreparedStatement ps = conn.prepareStatement(upsertSql);
                 PreparedStatement delStorage = conn.prepareStatement("DELETE FROM " + storageTable + " WHERE minion_id = ?");
                 PreparedStatement insStorage = conn.prepareStatement("INSERT INTO " + storageTable + " (entry_id, minion_id, item_bytes, amount, recovery_escrow, review_required) VALUES (?, ?, ?, ?, ?, ?)");
                 PreparedStatement delTrusted = conn.prepareStatement("DELETE FROM " + trustedTable + " WHERE minion_id = ?");
                 PreparedStatement insTrusted = conn.prepareStatement("INSERT INTO " + trustedTable + " (minion_id, player_id) VALUES (?, ?)");
                 PreparedStatement delUpgrades = conn.prepareStatement("DELETE FROM " + upgradesTable + " WHERE minion_id = ?");
                 PreparedStatement insUpgrades = conn.prepareStatement("INSERT INTO " + upgradesTable + " (minion_id, slot_index, module_id, item_bytes, expire_at) VALUES (?, ?, ?, ?, ?)")) {

                boolean hasStorageBatch = false;
                boolean hasStorageInsert = false;
                boolean hasTrustedBatch = false;
                boolean hasTrustedInsert = false;
                boolean hasUpgradesBatch = false;
                boolean hasUpgradesInsert = false;

                for (StoredMinion m : snapshot) {
                    int mask = m.dirtyMask() == 0 ? DIRTY_ALL : m.dirtyMask();
                    ps.setString(1, m.id().toString());
                    ps.setString(2, m.ownerId().toString());
                    ps.setString(3, m.ownerName());
                    ps.setString(4, m.jobId());
                    ps.setString(5, m.customName());
                    ps.setString(6, m.position().world());
                    ps.setInt(7, m.position().x());
                    ps.setInt(8, m.position().y());
                    ps.setInt(9, m.position().z());
                    ps.setString(10, m.facing().name());
                    ps.setInt(11, m.level());
                    ps.setLong(12, m.stats());
                    ps.setInt(13, m.exp());
                    ps.setInt(14, m.hunger());
                    setNullableString(ps, 15, m.skinId());
                    if (m.linkedChest() != null) {
                        ps.setString(16, m.linkedChest().world());
                        ps.setInt(17, m.linkedChest().x());
                        ps.setInt(18, m.linkedChest().y());
                        ps.setInt(19, m.linkedChest().z());
                    } else {
                        ps.setNull(16, Types.VARCHAR);
                        ps.setNull(17, Types.INTEGER);
                        ps.setNull(18, Types.INTEGER);
                        ps.setNull(19, Types.INTEGER);
                    }
                    ps.setBoolean(20, m.settings().working());
                    ps.setBoolean(21, m.settings().hologramEnabled());
                    ps.setBoolean(22, m.settings().particleEnabled());
                    setNullableString(ps, 23, m.settings().selectedParticle());
                    ps.setBoolean(24, m.settings().storageEnabled());
                    if (m.customToolBytes() != null && m.customToolBytes().length > 0) {
                        ps.setBytes(25, m.customToolBytes());
                    } else {
                        ps.setNull(25, Types.BLOB);
                    }
                    ps.setLong(26, m.lastWorkAt());
                    ps.addBatch();

                    String idStr = m.id().toString();
                    if ((mask & DIRTY_STORAGE) != 0) {
                        delStorage.setString(1, idStr);
                        delStorage.addBatch();
                        hasStorageBatch = true;
                        hasStorageInsert |= storeItems(insStorage, idStr, m.storage(), false, false);
                        hasStorageInsert |= storeItems(insStorage, idStr, m.recoveryEscrow(), true, false);
                        hasStorageInsert |= storeItems(insStorage, idStr, m.reviewEscrow(), true, true);
                    }

                    if ((mask & DIRTY_TRUSTED) != 0) {
                        delTrusted.setString(1, idStr);
                        delTrusted.addBatch();
                        hasTrustedBatch = true;
                        for (UUID trusted : m.trustedPlayers()) {
                            insTrusted.setString(1, idStr);
                            insTrusted.setString(2, trusted.toString());
                            insTrusted.addBatch();
                            hasTrustedInsert = true;
                        }
                    }

                    if ((mask & DIRTY_UPGRADES) != 0) {
                        delUpgrades.setString(1, idStr);
                        delUpgrades.addBatch();
                        hasUpgradesBatch = true;
                        if (m.upgrades() != null) {
                            for (MinionUpgradeEntry upg : m.upgrades()) {
                                insUpgrades.setString(1, idStr);
                                insUpgrades.setInt(2, upg.slotIndex());
                                insUpgrades.setString(3, upg.moduleId());
                                insUpgrades.setBytes(4, upg.itemBytes());
                                insUpgrades.setLong(5, upg.expireAt());
                                insUpgrades.addBatch();
                                hasUpgradesInsert = true;
                            }
                        }
                    }
                }
                ps.executeBatch();
                if (hasStorageBatch) delStorage.executeBatch();
                if (hasTrustedBatch) delTrusted.executeBatch();
                if (hasUpgradesBatch) delUpgrades.executeBatch();
                if (hasStorageInsert) insStorage.executeBatch();
                if (hasTrustedInsert) insTrusted.executeBatch();
                if (hasUpgradesInsert) insUpgrades.executeBatch();
            }
            return null;
        });
    }

    private static boolean storeItems(PreparedStatement insStorage, String idStr,
                                      List<MinionStorageEntry> entries, boolean escrow, boolean review) throws SQLException {
        boolean any = false;
        for (MinionStorageEntry entry : entries) {
            if (entry.amount() <= 0) continue;
            if (com.aether.item.ItemComponents.isAir(entry.material())) continue;
            byte[] bytes = entry.serializedBytesReadOnly();
            insStorage.setString(1, entry.entryId().toString());
            insStorage.setString(2, idStr);
            insStorage.setBytes(3, bytes);
            insStorage.setInt(4, entry.amount());
            insStorage.setBoolean(5, escrow);
            insStorage.setBoolean(6, review);
            insStorage.addBatch();
            any = true;
        }
        return any;
    }

    @Override
    public CompletableFuture<Void> deleteMinion(UUID minionId) {
        return CompletableFuture.runAsync(() -> withTransaction(conn -> {
            String idStr = minionId.toString();
            try (PreparedStatement s1 = conn.prepareStatement("DELETE FROM " + storageTable + " WHERE minion_id = ?");
                 PreparedStatement s2 = conn.prepareStatement("DELETE FROM " + trustedTable + " WHERE minion_id = ?");
                 PreparedStatement s3 = conn.prepareStatement("DELETE FROM " + upgradesTable + " WHERE minion_id = ?");
                 PreparedStatement s4 = conn.prepareStatement("DELETE FROM " + minionsTable + " WHERE uuid = ?")) {
                s1.setString(1, idStr);
                s2.setString(1, idStr);
                s3.setString(1, idStr);
                s4.setString(1, idStr);
                s1.executeUpdate();
                s2.executeUpdate();
                s3.executeUpdate();
                s4.executeUpdate();
            }
            return null;
        }), ioExecutor);
    }

    @Override
    public CompletableFuture<Void> appendLogs(Collection<MinionLogEntry> logs) {
        if (logs == null || logs.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        List<MinionLogEntry> all = List.copyOf(logs);
        return CompletableFuture.runAsync(() -> {
            String sql = """
                    INSERT INTO %s (minion_id, owner_id, actor_id, actor_name, log_type, detail, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """.formatted(logsTable);
            var chunks = all.stream().gather(java.util.stream.Gatherers.windowFixed(256)).iterator();
            while (chunks.hasNext()) {
                List<MinionLogEntry> batch = chunks.next();
                withTransaction(conn -> {
                    try (PreparedStatement ps = conn.prepareStatement(sql)) {
                        for (MinionLogEntry entry : batch) {
                            ps.setString(1, entry.minionId().toString());
                            ps.setString(2, entry.ownerId().toString());
                            ps.setString(3, entry.actorId().toString());
                            ps.setString(4, entry.actorName());
                            ps.setString(5, entry.logType().name());
                            setNullableString(ps, 6, entry.detail());
                            ps.setLong(7, entry.timestampMs());
                            ps.addBatch();
                        }
                        ps.executeBatch();
                    }
                    return null;
                });
            }
        }, ioExecutor);
    }

    @Override
    public CompletableFuture<Integer> pruneLogsOlderThan(long cutoffTimestampMs) {
        return CompletableFuture.supplyAsync(() -> withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("DELETE FROM " + logsTable + " WHERE created_at < ?")) {
                ps.setLong(1, cutoffTimestampMs);
                return ps.executeUpdate();
            }
        }), ioExecutor);
    }

    @Override
    public CompletableFuture<Integer> pruneLogsExceedingRows(int maxRows) {
        if (maxRows <= 0) {
            return CompletableFuture.completedFuture(0);
        }
        return CompletableFuture.supplyAsync(() -> withConnection(conn -> {
            int total;
            try (Statement countSt = conn.createStatement();
                 ResultSet rs = countSt.executeQuery("SELECT COUNT(*) FROM " + logsTable)) {
                total = rs.next() ? rs.getInt(1) : 0;
            }
            if (total <= maxRows) {
                return 0;
            }
            try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM " + logsTable + " WHERE id NOT IN (SELECT id FROM (SELECT id FROM " + logsTable + " ORDER BY id DESC LIMIT ?) AS keep_rows)"
            )) {
                ps.setInt(1, maxRows);
                return ps.executeUpdate();
            }
        }), ioExecutor);
    }

    @Override
    public CompletableFuture<List<MinionLogEntry>> queryLogsByOwner(UUID ownerId, int page, int pageSize) {
        return CompletableFuture.supplyAsync(() -> queryLogsByOwnerSync(ownerId, page, pageSize), ioExecutor);
    }

    @Override
    public List<MinionLogEntry> queryLogsByOwnerSync(UUID ownerId, int page, int pageSize) {
        int limit = Math.max(1, pageSize);
        int offset = Math.max(0, page) * limit;
        return withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                     SELECT minion_id, owner_id, actor_id, actor_name, log_type, detail, created_at
                     FROM %s WHERE owner_id = ? ORDER BY created_at DESC LIMIT ? OFFSET ?
                     """.formatted(logsTable))) {
                ps.setString(1, ownerId.toString());
                ps.setInt(2, limit);
                ps.setInt(3, offset);
                return readLogRows(ps);
            }
        });
    }

    @Override
    public CompletableFuture<Integer> countLogsByOwner(UUID ownerId) {
        return CompletableFuture.supplyAsync(() -> countLogsByOwnerSync(ownerId), ioExecutor);
    }

    @Override
    public int countLogsByOwnerSync(UUID ownerId) {
        return withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM " + logsTable + " WHERE owner_id = ?")) {
                ps.setString(1, ownerId.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        });
    }

    @Override
    public CompletableFuture<List<MinionLogEntry>> queryAllLogs(int page, int pageSize) {
        return CompletableFuture.supplyAsync(() -> queryAllLogsSync(page, pageSize), ioExecutor);
    }

    @Override
    public List<MinionLogEntry> queryAllLogsSync(int page, int pageSize) {
        int limit = Math.max(1, pageSize);
        int offset = Math.max(0, page) * limit;
        return withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                     SELECT minion_id, owner_id, actor_id, actor_name, log_type, detail, created_at
                     FROM %s ORDER BY created_at DESC LIMIT ? OFFSET ?
                     """.formatted(logsTable))) {
                ps.setInt(1, limit);
                ps.setInt(2, offset);
                return readLogRows(ps);
            }
        });
    }

    @Override
    public CompletableFuture<Integer> countAllLogs() {
        return CompletableFuture.supplyAsync(this::countAllLogsSync, ioExecutor);
    }

    @Override
    public int countAllLogsSync() {
        return withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM " + logsTable);
                 ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        });
    }

    @Override
    public void close() {
        if (sqliteWriter != null) sqliteWriter.shutdownAndAwait(10_000L);
        database.close();
    }

    private List<MinionLogEntry> readLogRows(PreparedStatement ps) throws SQLException {
        List<MinionLogEntry> list = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                list.add(new MinionLogEntry(
                    UUID.fromString(rs.getString(1)),
                    UUID.fromString(rs.getString(2)),
                    UUID.fromString(rs.getString(3)),
                    rs.getString(4),
                    MinionLogType.valueOf(rs.getString(5)),
                    rs.getString(6),
                    rs.getLong(7)
                ));
            }
        }
        return list;
    }

    private <T> T withConnection(SqlWork<T> work) {
        try {
            return database.withConnection(conn -> {
                try {
                    return work.apply(conn);
                } catch (SQLException ex) {
                    throw ex;
                } catch (Exception ex) {
                    throw new SQLException(ex);
                }
            });
        } catch (Exception ex) {
            throw new IllegalStateException("数据库操作失败", ex);
        }
    }

    private void withTransaction(SqlWork<Void> work) {
        withConnection(conn -> {
            boolean prevAuto = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                work.apply(conn);
                conn.commit();
                return null;
            } catch (Throwable ex) {
                try {
                    conn.rollback();
                } catch (SQLException suppressed) {
                    ex.addSuppressed(suppressed);
                }
                if (ex instanceof Exception e) {
                    throw e;
                }
                throw new RuntimeException(ex);
            } finally {
                try {
                    conn.setAutoCommit(prevAuto);
                } catch (SQLException ignored) {
                }
            }
        });
    }

    private static void setNullableString(PreparedStatement ps, int idx, @Nullable String value) throws SQLException {
        if (value == null) {
            ps.setNull(idx, Types.VARCHAR);
        } else {
            ps.setString(idx, value);
        }
    }

    @FunctionalInterface
    private interface SqlWork<T> {
        T apply(Connection conn) throws Exception;
    }
}
