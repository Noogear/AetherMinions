package com.aether.minions.storage;

import com.aether.config.common.DatabaseConfigSection;

import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.config.MainConfig;
import com.aether.runtime.executor.BackgroundIoExecutor;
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
            DatabaseConfigSection.defaults("aetherminions", "SQLITE", "data/minions.db", 10),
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

            storage.deleteMinion(minionId).get(5, TimeUnit.SECONDS);
            assertTrue(storage.loadAll().get(5, TimeUnit.SECONDS).isEmpty());
        } finally {
            storage.close();
            io.shutdownAndAwait(2000L);
        }
    }
}
