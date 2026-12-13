package com.aether.minions.runtime;

import com.aether.loop.ShardedEventLoop;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.storage.MinionStorage;
import java.util.List;
import java.util.Map;
import static org.mockito.Mockito.*;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MinionIndexTest {
    @Test void capturesMutableStateOnlyOnItsOwnerShard() {
        var shard = new ShardedEventLoop(0, 1, "snapshot-test", null, null);
        var actor = mock(MinionActor.class);
        var row = mock(MinionStorage.StoredMinion.class);
        var id = UUID.randomUUID();
        when(actor.id()).thenReturn(id);
        when(actor.shard()).thenReturn(shard);
        when(actor.toStoredMinion(MinionStorage.DIRTY_STORAGE)).thenAnswer(_ -> {
            assertTrue(shard.inEventLoop());
            return row;
        });
        shard.start();
        try {
            assertEquals(List.of(row), MinionSnapshots.capture(Map.of(id, actor),
                    Map.of(id, MinionStorage.DIRTY_STORAGE)).join());
        } finally {
            shard.shutdown(2000);
        }
    }

    @Test void lastRemovalDoesNotOrphanConcurrentInsert() throws Exception {
        var index = new ConcurrentHashMap<String, Set<UUID>>();
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 500; i++) {
                UUID old = UUID.randomUUID(), next = UUID.randomUUID();
                MinionRuntime.addIndex(index, "region", old);
                var remove = pool.submit(() -> MinionRuntime.removeIndex(index, "region", old));
                var add = pool.submit(() -> MinionRuntime.addIndex(index, "region", next));
                remove.get();
                add.get();
                assertEquals(Set.of(next), index.get("region"));
                MinionRuntime.removeIndex(index, "region", next);
                assertTrue(index.isEmpty());
            }
        }
    }
}
