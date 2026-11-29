package com.aetherminions.storage;

import com.aetherminions.api.model.BlockPos;
import com.aetherminions.api.model.MinionFacing;
import com.aetherminions.api.model.MinionLogEntry;
import com.aetherminions.api.model.MinionLogType;
import com.aetherminions.api.model.MinionSettings;
import com.aetherminions.api.model.MinionStorageEntry;
import com.aetherminions.api.model.MinionUpgradeEntry;
import com.aetherminions.config.MainConfig;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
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

    private final File dataFolder;
    private final MainConfig.DatabaseSettings settings;
    private final Executor ioExecutor;
    private final boolean isSqlite;
    private final Object sqliteLock = new Object();

    private @Nullable Connection sqliteConn;
    private @Nullable HikariDataSource hikariDataSource;

    public SqlMinionStorage(File dataFolder, MainConfig.DatabaseSettings settings, Executor ioExecutor) {
        this.dataFolder = Objects.requireNonNull(dataFolder, "dataFolder");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
        this.isSqlite = settings.type() == MainConfig.DatabaseType.SQLITE;
    }

    @Override
    public CompletableFuture<Void> init() {
        return CompletableFuture.runAsync(() -> {
            try {
                if (isSqlite) {
                    Class.forName("org.sqlite.JDBC");
                    if (!dataFolder.exists()) {
                        dataFolder.mkdirs();
                    }
                    File dbFile = new File(dataFolder, settings.file());
                    sqliteConn = DriverManager.getConnection("jdbc:sqlite:" + dbFile.getAbsolutePath());
                    try (Statement st = sqliteConn.createStatement()) {
                        st.execute("PRAGMA journal_mode=WAL;");
                        st.execute("PRAGMA synchronous=NORMAL;");
                        st.execute("PRAGMA foreign_keys=ON;");
                        st.execute("PRAGMA busy_timeout=5000;");
                        createSchema(st);
                    }
                } else {
                    HikariConfig hc = new HikariConfig();
                    String scheme = settings.type() == MainConfig.DatabaseType.MARIADB ? "mariadb" : "mysql";
                    hc.setJdbcUrl("jdbc:" + scheme + "://" + settings.host() + ":" + settings.port() + "/" + settings.database()
                        + "?useSSL=false&allowPublicKeyRetrieval=true&rewriteBatchedStatements=true&characterEncoding=utf8");
                    hc.setUsername(settings.username());
                    hc.setPassword(settings.password());
                    hc.setMaximumPoolSize(Math.max(2, settings.poolSize()));
                    hc.setPoolName("AetherMinionsPool");
                    hikariDataSource = new HikariDataSource(hc);
                    try (Connection conn = hikariDataSource.getConnection();
                         Statement st = conn.createStatement()) {
                        createSchema(st);
                    }
                }
            } catch (Exception ex) {
                throw new IllegalStateException("初始化 AetherMinions 数据库失败", ex);
            }
        }, ioExecutor);
    }

    private void createSchema(Statement st) throws SQLException {
        st.execute("""
            CREATE TABLE IF NOT EXISTS aetherminions_minions (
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
              custom_tool BLOB,
              last_work_at BIGINT NOT NULL DEFAULT 0
            )
            """);
        try {
            st.execute("ALTER TABLE aetherminions_minions ADD COLUMN custom_tool BLOB");
        } catch (SQLException ignored) {
        }
        try {
            st.execute("ALTER TABLE aetherminions_minions ADD COLUMN last_work_at BIGINT NOT NULL DEFAULT 0");
        } catch (SQLException ignored) {
        }

        st.execute("""
            CREATE TABLE IF NOT EXISTS aetherminions_upgrades (
              minion_id VARCHAR(36) NOT NULL,
              slot_index INT NOT NULL,
              module_id VARCHAR(64) NOT NULL,
              item_bytes BLOB NOT NULL,
              expire_at BIGINT NOT NULL,
              PRIMARY KEY (minion_id, slot_index)
            )
            """);

        st.execute("""
            CREATE TABLE IF NOT EXISTS aetherminions_storage (
              entry_id VARCHAR(36) PRIMARY KEY,
              minion_id VARCHAR(36) NOT NULL,
              item_bytes BLOB NOT NULL,
              amount INT NOT NULL
            )
            """);
        try {
            st.execute("CREATE INDEX idx_am_storage_minion ON aetherminions_storage(minion_id)");
        } catch (SQLException ignored) {
        }

        st.execute("""
            CREATE TABLE IF NOT EXISTS aetherminions_trusted (
              minion_id VARCHAR(36) NOT NULL,
              player_id VARCHAR(36) NOT NULL,
              PRIMARY KEY (minion_id, player_id)
            )
            """);

        String autoId = isSqlite
            ? "INTEGER PRIMARY KEY AUTOINCREMENT"
            : "BIGINT PRIMARY KEY AUTO_INCREMENT";
        st.execute("""
            CREATE TABLE IF NOT EXISTS aetherminions_logs (
              id %s,
              minion_id VARCHAR(36) NOT NULL,
              owner_id VARCHAR(36) NOT NULL,
              actor_id VARCHAR(36) NOT NULL,
              actor_name VARCHAR(32) NOT NULL,
              log_type VARCHAR(32) NOT NULL,
              detail VARCHAR(255),
              created_at BIGINT NOT NULL
            )
            """.formatted(autoId));
        try {
            st.execute("CREATE INDEX idx_am_logs_owner_time ON aetherminions_logs(owner_id, created_at DESC)");
        } catch (SQLException ignored) {
        }
    }

    @Override
    public CompletableFuture<List<StoredMinion>> loadAll() {
        return CompletableFuture.supplyAsync(() -> withConnection(conn -> {
            Map<UUID, Set<UUID>> trustedByMinion = new HashMap<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT minion_id, player_id FROM aetherminions_trusted");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID minionId = UUID.fromString(rs.getString(1));
                    UUID playerId = UUID.fromString(rs.getString(2));
                    trustedByMinion.computeIfAbsent(minionId, ignored -> new HashSet<>()).add(playerId);
                }
            }

            Map<UUID, List<MinionStorageEntry>> storageByMinion = new HashMap<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT entry_id, minion_id, item_bytes, amount FROM aetherminions_storage");
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID entryId = UUID.fromString(rs.getString(1));
                    UUID minionId = UUID.fromString(rs.getString(2));
                    byte[] raw = rs.getBytes(3);
                    int amount = rs.getInt(4);
                    if (raw != null && raw.length > 0 && amount > 0) {
                        try {
                            ItemStack item = ItemStack.deserializeBytes(raw);
                            storageByMinion.computeIfAbsent(minionId, ignored -> new ArrayList<>())
                                .add(new MinionStorageEntry(entryId, item, amount));
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }

            Map<UUID, List<MinionUpgradeEntry>> upgradesByMinion = new HashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT minion_id, slot_index, module_id, item_bytes, expire_at FROM aetherminions_upgrades ORDER BY slot_index ASC");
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
                     FROM aetherminions_minions
                     """);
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
                        upgradesByMinion.getOrDefault(id, List.of())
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
        List<StoredMinion> snapshot = List.copyOf(minions);
        return CompletableFuture.runAsync(() -> withTransaction(conn -> {
            String upsertSql = isSqlite
                ? """
                  INSERT INTO aetherminions_minions (
                    uuid, owner_id, owner_name, job_id, custom_name, world, x, y, z, facing,
                    level, stats, exp, hunger, skin_id, chest_world, chest_x, chest_y, chest_z,
                    working, hologram_enabled, particle_enabled, selected_particle, storage_enabled,
                    custom_tool, last_work_at
                  ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                  ON CONFLICT(uuid) DO UPDATE SET
                    owner_name = excluded.owner_name,
                    job_id = excluded.job_id,
                    custom_name = excluded.custom_name,
                    world = excluded.world, x = excluded.x, y = excluded.y, z = excluded.z,
                    facing = excluded.facing,
                    level = excluded.level,
                    stats = excluded.stats,
                    exp = excluded.exp,
                    hunger = excluded.hunger,
                    skin_id = excluded.skin_id,
                    chest_world = excluded.chest_world,
                    chest_x = excluded.chest_x,
                    chest_y = excluded.chest_y,
                    chest_z = excluded.chest_z,
                    working = excluded.working,
                    hologram_enabled = excluded.hologram_enabled,
                    particle_enabled = excluded.particle_enabled,
                    selected_particle = excluded.selected_particle,
                    storage_enabled = excluded.storage_enabled,
                    custom_tool = excluded.custom_tool,
                    last_work_at = excluded.last_work_at
                  """
                : """
                  INSERT INTO aetherminions_minions (
                    uuid, owner_id, owner_name, job_id, custom_name, world, x, y, z, facing,
                    level, stats, exp, hunger, skin_id, chest_world, chest_x, chest_y, chest_z,
                    working, hologram_enabled, particle_enabled, selected_particle, storage_enabled,
                    custom_tool, last_work_at
                  ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                  ON DUPLICATE KEY UPDATE
                    owner_name = VALUES(owner_name),
                    job_id = VALUES(job_id),
                    custom_name = VALUES(custom_name),
                    world = VALUES(world), x = VALUES(x), y = VALUES(y), z = VALUES(z),
                    facing = VALUES(facing),
                    level = VALUES(level),
                    stats = VALUES(stats),
                    exp = VALUES(exp),
                    hunger = VALUES(hunger),
                    skin_id = VALUES(skin_id),
                    chest_world = VALUES(chest_world),
                    chest_x = VALUES(chest_x),
                    chest_y = VALUES(chest_y),
                    chest_z = VALUES(chest_z),
                    working = VALUES(working),
                    hologram_enabled = VALUES(hologram_enabled),
                    particle_enabled = VALUES(particle_enabled),
                    selected_particle = VALUES(selected_particle),
                    storage_enabled = VALUES(storage_enabled),
                    custom_tool = VALUES(custom_tool),
                    last_work_at = VALUES(last_work_at)
                  """;

            try (PreparedStatement ps = conn.prepareStatement(upsertSql);
                 PreparedStatement delStorage = conn.prepareStatement("DELETE FROM aetherminions_storage WHERE minion_id = ?");
                 PreparedStatement insStorage = conn.prepareStatement("INSERT INTO aetherminions_storage (entry_id, minion_id, item_bytes, amount) VALUES (?, ?, ?, ?)");
                 PreparedStatement delTrusted = conn.prepareStatement("DELETE FROM aetherminions_trusted WHERE minion_id = ?");
                 PreparedStatement insTrusted = conn.prepareStatement("INSERT INTO aetherminions_trusted (minion_id, player_id) VALUES (?, ?)");
                 PreparedStatement delUpgrades = conn.prepareStatement("DELETE FROM aetherminions_upgrades WHERE minion_id = ?");
                 PreparedStatement insUpgrades = conn.prepareStatement("INSERT INTO aetherminions_upgrades (minion_id, slot_index, module_id, item_bytes, expire_at) VALUES (?, ?, ?, ?, ?)")) {

                for (StoredMinion m : snapshot) {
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
                    delStorage.setString(1, idStr);
                    delStorage.addBatch();
                    for (MinionStorageEntry entry : m.storage()) {
                        if (entry.amount() <= 0) continue;
                        insStorage.setString(1, entry.entryId().toString());
                        insStorage.setString(2, idStr);
                        insStorage.setBytes(3, entry.prototype().serializeAsBytes());
                        insStorage.setInt(4, entry.amount());
                        insStorage.addBatch();
                    }

                    delTrusted.setString(1, idStr);
                    delTrusted.addBatch();
                    for (UUID trusted : m.trustedPlayers()) {
                        insTrusted.setString(1, idStr);
                        insTrusted.setString(2, trusted.toString());
                        insTrusted.addBatch();
                    }

                    delUpgrades.setString(1, idStr);
                    delUpgrades.addBatch();
                    if (m.upgrades() != null) {
                        for (MinionUpgradeEntry upg : m.upgrades()) {
                            insUpgrades.setString(1, idStr);
                            insUpgrades.setInt(2, upg.slotIndex());
                            insUpgrades.setString(3, upg.moduleId());
                            insUpgrades.setBytes(4, upg.itemBytes());
                            insUpgrades.setLong(5, upg.expireAt());
                            insUpgrades.addBatch();
                        }
                    }
                }
                ps.executeBatch();
                delStorage.executeBatch();
                delTrusted.executeBatch();
                delUpgrades.executeBatch();
                insStorage.executeBatch();
                insTrusted.executeBatch();
                insUpgrades.executeBatch();
            }
            return null;
        }), ioExecutor);
    }

    @Override
    public CompletableFuture<Void> deleteMinion(UUID minionId) {
        return CompletableFuture.runAsync(() -> withTransaction(conn -> {
            String idStr = minionId.toString();
            try (PreparedStatement s1 = conn.prepareStatement("DELETE FROM aetherminions_storage WHERE minion_id = ?");
                 PreparedStatement s2 = conn.prepareStatement("DELETE FROM aetherminions_trusted WHERE minion_id = ?");
                 PreparedStatement s3 = conn.prepareStatement("DELETE FROM aetherminions_upgrades WHERE minion_id = ?");
                 PreparedStatement s4 = conn.prepareStatement("DELETE FROM aetherminions_minions WHERE uuid = ?")) {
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
        List<MinionLogEntry> batch = List.copyOf(logs);
        return CompletableFuture.runAsync(() -> withTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                     INSERT INTO aetherminions_logs (minion_id, owner_id, actor_id, actor_name, log_type, detail, created_at)
                     VALUES (?, ?, ?, ?, ?, ?, ?)
                     """)) {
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
        }), ioExecutor);
    }

    @Override
    public CompletableFuture<List<MinionLogEntry>> queryLogsByOwner(UUID ownerId, int page, int pageSize) {
        int limit = Math.max(1, pageSize);
        int offset = Math.max(0, page) * limit;
        return CompletableFuture.supplyAsync(() -> withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                     SELECT minion_id, owner_id, actor_id, actor_name, log_type, detail, created_at
                     FROM aetherminions_logs WHERE owner_id = ? ORDER BY created_at DESC LIMIT ? OFFSET ?
                     """)) {
                ps.setString(1, ownerId.toString());
                ps.setInt(2, limit);
                ps.setInt(3, offset);
                return readLogRows(ps);
            }
        }), ioExecutor);
    }

    @Override
    public CompletableFuture<Integer> countLogsByOwner(UUID ownerId) {
        return CompletableFuture.supplyAsync(() -> withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM aetherminions_logs WHERE owner_id = ?")) {
                ps.setString(1, ownerId.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        }), ioExecutor);
    }

    @Override
    public CompletableFuture<List<MinionLogEntry>> queryAllLogs(int page, int pageSize) {
        int limit = Math.max(1, pageSize);
        int offset = Math.max(0, page) * limit;
        return CompletableFuture.supplyAsync(() -> withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("""
                     SELECT minion_id, owner_id, actor_id, actor_name, log_type, detail, created_at
                     FROM aetherminions_logs ORDER BY created_at DESC LIMIT ? OFFSET ?
                     """)) {
                ps.setInt(1, limit);
                ps.setInt(2, offset);
                return readLogRows(ps);
            }
        }), ioExecutor);
    }

    @Override
    public CompletableFuture<Integer> countAllLogs() {
        return CompletableFuture.supplyAsync(() -> withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM aetherminions_logs");
                 ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }), ioExecutor);
    }

    @Override
    public void close() {
        if (sqliteConn != null) {
            synchronized (sqliteLock) {
                try {
                    sqliteConn.close();
                } catch (SQLException ignored) {
                }
                sqliteConn = null;
            }
        }
        if (hikariDataSource != null) {
            hikariDataSource.close();
            hikariDataSource = null;
        }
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
            if (isSqlite) {
                synchronized (sqliteLock) {
                    if (sqliteConn == null) {
                        throw new IllegalStateException("SQLite connection is closed");
                    }
                    return work.apply(sqliteConn);
                }
            }
            if (hikariDataSource == null) {
                throw new IllegalStateException("HikariDataSource is closed");
            }
            try (Connection conn = hikariDataSource.getConnection()) {
                return work.apply(conn);
            }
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
