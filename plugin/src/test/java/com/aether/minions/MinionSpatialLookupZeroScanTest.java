package com.aether.minions;

import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.runtime.MinionSpatialRegistry;
import com.aether.protection.RegionIdentity;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.ChunkKey;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * P0-19 regression test: verifies {@link MinionSpatialRegistry} chunk and region lookups execute
 * in O(1)/bounded-chunk time with zero full-world fallback scans, and atomically prune empty
 * bucket sets on deletion and shutdown.
 */
class MinionSpatialLookupZeroScanTest {

    @Test
    void countRegionMinionsReturnsZeroWithoutFullWorldScanWhenRegionIsEmpty() {
        MinionSpatialRegistry registry = new MinionSpatialRegistry();
        AtomicInteger snapshotReadsAfterRegister = new AtomicInteger();
        UUID ownerId = UUID.randomUUID();

        // Populate 200 actors in other regions of the same world
        for (int i = 0; i < 200; i++) {
            MinionActor actor = mockActor(ownerId, new BlockPos("skyblock", i * 32, 64, 0), snapshotReadsAfterRegister);
            registry.register(actor);
            registry.updateRegionBinding(actor, "aethersky:island-" + (i % 10));
        }

        // Reset counter after initial registration
        snapshotReadsAfterRegister.set(0);

        RegionIdentity emptyIsland = new RegionIdentity("aethersky", "island-empty");
        for (int i = 0; i < 100; i++) {
            assertEquals(0, registry.countRegionMinions(emptyIsland, "skyblock"));
        }
        assertEquals(0, snapshotReadsAfterRegister.get(),
            "Empty region lookup must NEVER fall back to scanning actors in the world");

        RegionIdentity populatedIsland = new RegionIdentity("aethersky", "island-0");
        assertEquals(20, registry.countRegionMinions(populatedIsland, "skyblock"));
        assertEquals(0, snapshotReadsAfterRegister.get(),
            "Populated region lookup must read indexed set size directly without scanning actors");
    }

    @Test
    void hasMinionWithinDistanceChecksOnlyNearbyChunksAndNeverScansDistantActors() {
        MinionSpatialRegistry registry = new MinionSpatialRegistry();
        AtomicInteger distantReads = new AtomicInteger();
        AtomicInteger nearbyReads = new AtomicInteger();
        UUID ownerId = UUID.randomUUID();

        // Register 300 distant actors spread across far-away chunks in the SAME world
        for (int i = 0; i < 300; i++) {
            BlockPos farPos = new BlockPos("world", 10_000 + i * 32, 64, 10_000);
            registry.register(mockActor(ownerId, farPos, distantReads));
        }
        // Register 1 nearby actor at (5, 64, 5)
        MinionActor nearActor = mockActor(ownerId, new BlockPos("world", 5, 64, 5), nearbyReads);
        registry.register(nearActor);

        distantReads.set(0);
        nearbyReads.set(0);

        // Query at (0, 64, 0) with radius 10 blocks -> finds nearActor, touches ZERO distant actors
        assertTrue(registry.hasMinionWithinDistance(new BlockPos("world", 0, 64, 0), 10.0));
        assertEquals(0, distantReads.get(), "Nearby distance check must NOT scan distant chunks in the same world");
        assertTrue(nearbyReads.get() > 0, "Nearby chunk actor should be inspected");

        // Query at (500, 64, 500) where no minions exist -> returns false with ZERO scans
        distantReads.set(0);
        nearbyReads.set(0);
        assertFalse(registry.hasMinionWithinDistance(new BlockPos("world", 500, 64, 500), 16.0));
        assertEquals(0, distantReads.get());
        assertEquals(0, nearbyReads.get());
    }

    @Test
    void unregisterPrunesEmptyBucketsAcrossAllIndexesAndClearEmptiesEverything() {
        MinionSpatialRegistry registry = new MinionSpatialRegistry();
        UUID owner1 = UUID.randomUUID();
        UUID owner2 = UUID.randomUUID();
        BlockPos pos1 = new BlockPos("world", 10, 64, 10);
        BlockPos pos2 = new BlockPos("world", 12, 64, 10);
        BlockPos pos3 = new BlockPos("nether", 100, 64, 100);

        MinionActor a1 = mockActor(owner1, pos1, new AtomicInteger());
        MinionActor a2 = mockActor(owner1, pos2, new AtomicInteger());
        MinionActor a3 = mockActor(owner2, pos3, new AtomicInteger());

        registry.register(a1);
        registry.register(a2);
        registry.register(a3);
        registry.updateRegionBinding(a1, "aethersky:r1");
        registry.updateRegionBinding(a2, "aethersky:r1");
        registry.updateRegionBinding(a3, "aethersky:r2");

        assertEquals(3, registry.size());
        assertEquals(2, registry.ownerBucketCount());
        assertEquals(2, registry.worldBucketCount());
        assertEquals(2, registry.chunkBucketCount());
        assertEquals(2, registry.regionBucketCount());
        assertEquals(2, registry.countChunkMinions(new ChunkKey("world", pos1.chunkX(), pos1.chunkZ())));

        // Remove a1 -> r1/world/owner1 buckets still have a2
        assertSame(a1, registry.unregister(a1.id()));
        assertEquals(1, registry.countRegionMinions(new RegionIdentity("aethersky", "r1"), "world"));
        assertEquals(2, registry.regionBucketCount());

        // Remove a2 -> r1, world, chunk(0,0), owner1 buckets MUST be pruned completely
        assertSame(a2, registry.unregister(a2.id()));
        assertEquals(0, registry.countRegionMinions(new RegionIdentity("aethersky", "r1"), "world"));
        assertEquals(1, registry.ownerBucketCount());
        assertEquals(1, registry.worldBucketCount());
        assertEquals(1, registry.chunkBucketCount());
        assertEquals(1, registry.regionBucketCount());

        // Moving a3 to null region prunes r2 bucket
        registry.updateRegionBinding(a3, null);
        assertEquals(0, registry.regionBucketCount());

        // Clear empties remaining maps completely
        registry.clear();
        assertEquals(0, registry.size());
        assertEquals(0, registry.ownerBucketCount());
        assertEquals(0, registry.worldBucketCount());
        assertEquals(0, registry.chunkBucketCount());
        assertEquals(0, registry.regionBucketCount());
    }

    @Test
    void concurrentLastRemovalAndInsertNeverOrphansIndexEntry() throws Exception {
        var index = new ConcurrentHashMap<String, Set<UUID>>();
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 400; i++) {
                UUID oldId = UUID.randomUUID();
                UUID newId = UUID.randomUUID();
                MinionSpatialRegistry.addIndex(index, "region-key", oldId);
                var remove = pool.submit(() -> MinionSpatialRegistry.removeIndex(index, "region-key", oldId));
                var insert = pool.submit(() -> MinionSpatialRegistry.addIndex(index, "region-key", newId));
                remove.get();
                insert.get();
                assertEquals(Set.of(newId), index.get("region-key"));
                MinionSpatialRegistry.removeIndex(index, "region-key", newId);
                assertTrue(index.isEmpty());
            }
        }
    }

    private static MinionActor mockActor(UUID ownerId, BlockPos pos, AtomicInteger snapshotCounter) {
        UUID id = UUID.randomUUID();
        MinionSnapshot snap = new MinionSnapshot(
            id, ownerId, "Owner", "miner", "Miner", pos, MinionFacing.NORTH,
            1, 0L, 0, 100, 100, null, Set.of(), null, MinionSettings.DEFAULTS, List.of(), 64, 0, 1L
        );
        MinionActor actor = mock(MinionActor.class);
        when(actor.id()).thenReturn(id);
        when(actor.ownerId()).thenReturn(ownerId);
        when(actor.snapshot()).thenAnswer(_ -> {
            snapshotCounter.incrementAndGet();
            return snap;
        });
        return actor;
    }
}
