package com.aether.minions.storage;

import com.aether.database.DatabaseConfig;

import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.config.MainConfig;
import com.aether.loop.BackgroundIoExecutor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class SqlMinionStorageTest {

    @Test
    void sqliteWalSavesLoadsDeletesAndPaginatesLogs(@TempDir Path tempDir) throws Exception {
        BackgroundIoExecutor io = new BackgroundIoExecutor("AetherMinions-IO");
        SqlMinionStorage storage = new SqlMinionStorage(
            tempDir.toFile(),
            DatabaseConfig.defaults("aetherminions", "SQLITE", "data/minions.db", 10),
            io
        );

        try {
            storage.init().get(5, TimeUnit.SECONDS);

            UUID minionId = UUID.randomUUID();
            UUID ownerId = UUID.randomUUID();
            UUID friendId = UUID.randomUUID();

            MinionStorage.StoredMinion stored = new MinionStorage.StoredMinion(
                minionId,
                ownerId,
                "Alice",
                "miner",
                "Alice 的超级矿工",
                new BlockPos("world", 120, 64, -45),
                MinionFacing.EAST,
                3,
                512L,
                40,
                160,
                "cyber-knight",
                new BlockPos("world", 122, 64, -45),
                new MinionSettings(true, false, true, "CRIT", true),
                Set.of(friendId),
                List.of()
            );

            storage.saveBatch(List.of(stored)).get(5, TimeUnit.SECONDS);

            List<MinionStorage.StoredMinion> loaded = storage.loadAll().get(5, TimeUnit.SECONDS);
            assertEquals(1, loaded.size());
            MinionStorage.StoredMinion back = loaded.get(0);
            assertEquals(minionId, back.id());
            assertEquals("Alice 的超级矿工", back.customName());
            assertEquals(MinionFacing.EAST, back.facing());
            assertEquals(3, back.level());
            assertEquals(512L, back.stats());
            assertEquals("cyber-knight", back.skinId());
            assertEquals(new BlockPos("world", 122, 64, -45), back.linkedChest());
            assertTrue(back.trustedPlayers().contains(friendId));
            assertTrue(back.settings().working());
            assertFalse(back.settings().hologramEnabled());

            // Test 0-based paginated audit log queries
            long now = System.currentTimeMillis();
            storage.appendLogs(List.of(
                new MinionLogEntry(minionId, ownerId, ownerId, "Alice", MinionLogType.PLACE, "miner", now + 1),
                new MinionLogEntry(minionId, ownerId, ownerId, "Alice", MinionLogType.UPGRADE, "1 -> 2", now + 2),
                new MinionLogEntry(minionId, ownerId, ownerId, "Alice", MinionLogType.SELL, "64 -> 320.00", now + 3)
            )).get(5, TimeUnit.SECONDS);

            assertEquals(3, storage.countLogsByOwner(ownerId).get(5, TimeUnit.SECONDS));
            assertEquals(3, storage.countAllLogs().get(5, TimeUnit.SECONDS));

            List<MinionLogEntry> page0 = storage.queryLogsByOwner(ownerId, 0, 2).get(5, TimeUnit.SECONDS);
            assertEquals(2, page0.size());
            assertEquals(MinionLogType.SELL, page0.get(0).logType());
            assertEquals(MinionLogType.UPGRADE, page0.get(1).logType());

            List<MinionLogEntry> page1 = storage.queryLogsByOwner(ownerId, 1, 2).get(5, TimeUnit.SECONDS);
            assertEquals(1, page1.size());
            assertEquals(MinionLogType.PLACE, page1.get(0).logType());

            // Verify SQL v2 dirty bitmask selective persistence: DIRTY_CORE preserves trusted table without rewriting it
            MinionStorage.StoredMinion coreOnlyUpdate = new MinionStorage.StoredMinion(
                minionId, ownerId, "Alice", "miner", "Alice 的二级矿工",
                new BlockPos("world", 120, 64, -45), MinionFacing.SOUTH,
                4, 999L, 55, 140, "cyber-knight",
                new BlockPos("world", 122, 64, -45),
                new MinionSettings(true, false, true, "CRIT", true),
                Set.of(), // intentionally empty; DIRTY_TRUSTED is NOT set so existing DB trusted row stays intact
                List.of(), null, System.currentTimeMillis(), List.of(), List.of(), List.of(),
                MinionStorage.DIRTY_CORE
            );
            storage.saveBatch(List.of(coreOnlyUpdate)).get(5, TimeUnit.SECONDS);
            MinionStorage.StoredMinion afterCoreOnly = storage.loadAll().get(5, TimeUnit.SECONDS).getFirst();
            assertEquals("Alice 的二级矿工", afterCoreOnly.customName());
            assertEquals(4, afterCoreOnly.level());
            assertEquals(999L, afterCoreOnly.stats());
            assertTrue(afterCoreOnly.trustedPlayers().contains(friendId),
                "DIRTY_CORE-only batch must skip deleting/rewriting unmodified trusted child table");

            storage.deleteMinion(minionId).get(5, TimeUnit.SECONDS);
            assertTrue(storage.loadAll().get(5, TimeUnit.SECONDS).isEmpty());

            // Verify @Nullable @Embedded linkedChest == null round-trip and AppendBatcher flush on close
            UUID nullChestId = UUID.randomUUID();
            MinionStorage.StoredMinion noChest = new MinionStorage.StoredMinion(
                nullChestId, ownerId, "Alice", "lumberjack", "NoChest",
                new BlockPos("world", 10, 70, 10), MinionFacing.NORTH,
                1, 0L, 0, 100, null, null,
                new MinionSettings(true, true, false, "", false),
                Set.of(), List.of()
            );
            storage.saveBatch(List.of(noChest)).get(5, TimeUnit.SECONDS);
            MinionStorage.StoredMinion loadedNoChest = storage.loadAll().get(5, TimeUnit.SECONDS).getFirst();
            assertNull(loadedNoChest.linkedChest());
            assertNull(loadedNoChest.skinId());

            storage.appendLogs(List.of(
                new MinionLogEntry(nullChestId, ownerId, ownerId, "Alice", MinionLogType.PLACE, "close-flush", System.currentTimeMillis())
            ));
        } finally {
            storage.close();
            io.shutdownAndAwait(2000L);
        }

        // Reopen and confirm AppendBatcher flushed pending logs during close()
        BackgroundIoExecutor io2 = new BackgroundIoExecutor("AetherMinions-IO-2");
        SqlMinionStorage reopened = new SqlMinionStorage(
            tempDir.toFile(),
            DatabaseConfig.defaults("aetherminions", "SQLITE", "data/minions.db", 10),
            io2
        );
        try {
            reopened.init().get(5, TimeUnit.SECONDS);
            assertEquals(4, reopened.countAllLogs().get(5, TimeUnit.SECONDS));
        } finally {
            reopened.close();
            io2.shutdownAndAwait(2000L);
        }
    }
}
