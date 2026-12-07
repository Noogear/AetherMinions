package com.aether.minions.runtime;

import com.aether.runtime.OnlineOwnerRegistry;
import com.aether.loop.ShardedEventLoop;
import com.aether.loop.ShardedEventLoopGroup;
import com.aether.loop.TickWheel;

import com.aether.runtime.spatial.LoadedChunkRegistry;

import com.aether.runtime.spatial.BlockPos;
import com.aether.packet.EntityIdAllocator;
import com.aether.packet.MetadataSchemaRegistry;
import com.aether.packet.PacketDispatcher;
import com.aether.minions.packet.StaticMinionSpatialIndex;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class RuntimeAndSpatialTest {

    @Test
    void tickWheelHandlesShortAndOverflowTimersDeterministically() {
        TickWheel wheel = new TickWheel();
        AtomicInteger hits = new AtomicInteger();

        wheel.schedule(hits::incrementAndGet, 5);
        var cancelledHandle = wheel.schedule(hits::incrementAndGet, 10);
        cancelledHandle.cancel();
        wheel.schedule(hits::incrementAndGet, 300);

        wheel.advanceBy(4, err -> fail(err));
        assertEquals(0, hits.get());

        wheel.advanceBy(1, err -> fail(err));
        assertEquals(1, hits.get());

        wheel.advanceBy(10, err -> fail(err));
        assertEquals(1, hits.get(), "Cancelled timer must never fire");

        wheel.advanceBy(284, err -> fail(err));
        assertEquals(1, hits.get());

        wheel.advanceBy(1, err -> fail(err));
        assertEquals(2, hits.get(), "Overflow timer must fire on exact tick 300");
    }

    @Test
    void workerShardGroupExecutesTasksAndBalancedLoad() throws InterruptedException {
        PacketDispatcher dispatcher = new PacketDispatcher();
        ShardedEventLoopGroup group = new ShardedEventLoopGroup("TestMinions", 2, dispatcher, err -> fail(err));
        group.startAll();
        try {
            assertEquals(ShardedEventLoopGroup.resolveWorkerCount(2), group.shardCount());
            ShardedEventLoop s1 = group.assignLeastLoaded();
            ShardedEventLoop s2 = group.assignLeastLoaded();
            if (group.shardCount() > 1) {
                assertNotSame(s1, s2, "Least-loaded assignment should balance across shards");
            }

            CountDownLatch latch = new CountDownLatch(2);
            s1.execute(() -> {
                assertTrue(s1.inEventLoop());
                latch.countDown();
            });
            s2.execute(() -> {
                assertTrue(s2.inEventLoop());
                latch.countDown();
            });
            assertTrue(latch.await(3, TimeUnit.SECONDS));
        } finally {
            group.shutdownAll(1500L);
        }
    }

    @Test
    void metadataSchemaAndIdAllocatorWorkWithoutLivePacketEvents() {
        MetadataSchemaRegistry schema = new MetadataSchemaRegistry(ServerVersion.V_26_3);
        assertEquals(16, schema.playerSkinPartsIndex());

        EntityIdAllocator allocator = new EntityIdAllocator();
        int id1 = allocator.nextEntityId();
        int id2 = allocator.nextEntityId();
        assertTrue(id1 >= EntityIdAllocator.DEFAULT_MIN_ID && id1 <= EntityIdAllocator.DEFAULT_MAX_ID);
        assertNotEquals(id1, id2);

        StaticMinionSpatialIndex spatial = new StaticMinionSpatialIndex(new PacketDispatcher());
        spatial.setViewDistances(40, 12);
        spatial.configurePerformance(40, 12, 4.0, 2.0, 4.0);
        UUID randomId = UUID.randomUUID();
        assertNull(spatial.node(randomId));
        assertFalse(spatial.hasEntityViewers(randomId));

        // Verify schema constants, look-at math, pose presets & declarative animations without live PacketEvents
        assertEquals(16, MetadataSchemaRegistry.DISPLAY_BRIGHTNESS);
        assertEquals((15 << 4) | (15 << 20), MetadataSchemaRegistry.FULL_BRIGHT_OVERRIDE);
        assertEquals(0x08, MetadataSchemaRegistry.TEXT_ALIGN_LEFT);
        assertEquals(23, MetadataSchemaRegistry.ITEM_DISPLAY_STACK);

        float[] eastLook = com.aether.minions.packet.MinionSceneNode.computeLookYawPitch(
            new BlockPos("world", 0, 64, 0),
            new BlockPos("world", 4, 65, 0),
            1.62
        );
        assertEquals(-90.0f, eastLook[0], 0.5f);
        var compiledAnims = com.aether.minions.config.CosmeticsConfig.DEFAULT.compileAnimations(2);
        assertTrue(compiledAnims.containsKey("chop"));
        assertTrue(compiledAnims.containsKey("mech_pulse"));
        assertFalse(compiledAnims.get("chop").isNone());
        assertTrue(compiledAnims.get("mech_pulse").displayFrames().length > 0);
        assertTrue(com.aether.minions.config.MinionPoseSpec.PAUSED_DROOP.crouching());
    }

    @Test
    void protectionExcludesSelfAndRegisteredPluginsFromSyntheticProbes() {
        org.bukkit.plugin.Plugin self = pluginProxy("AetherMinions");
        org.bukkit.plugin.Plugin aetherChests = pluginProxy("AetherChests");
        org.bukkit.plugin.Plugin craftEngine = pluginProxy("CraftEngine");
        org.bukkit.plugin.Plugin worldGuard = pluginProxy("WorldGuard");

        com.aether.protection.ProtectionService service =
            new com.aether.protection.ProtectionService(self, org.slf4j.LoggerFactory.getLogger("test"), null);
        service.excludePlugin("CraftEngine");
        service.excludePlugin("AetherChests");

        assertTrue(service.isExcludedProbeListener(null, self));
        assertTrue(service.isExcludedProbeListener(self, self));
        assertTrue(service.isExcludedProbeListener(self, aetherChests));
        assertTrue(service.isExcludedProbeListener(self, craftEngine));
        assertFalse(service.isExcludedProbeListener(self, worldGuard));
    }

    private static org.bukkit.plugin.Plugin pluginProxy(String name) {
        return (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
            org.bukkit.plugin.Plugin.class.getClassLoader(),
            new Class<?>[]{org.bukkit.plugin.Plugin.class},
            (proxy, method, args) -> "getName".equals(method.getName()) ? name : null
        );
    }

    @Test
    void chunkAndOnlineRegistriesTrackStateAccurately() {
        LoadedChunkRegistry chunks = new LoadedChunkRegistry();
        BlockPos pos = new BlockPos("world", 32, 64, -17);
        assertFalse(chunks.isLoaded(pos.world(), pos.chunkX(), pos.chunkZ()));
        chunks.markLoaded("WORLD", 2, -2);
        assertTrue(chunks.isLoaded(pos.world(), pos.chunkX(), pos.chunkZ()));
        chunks.markUnloaded("world", 2, -2);
        assertFalse(chunks.isLoaded(pos.world(), pos.chunkX(), pos.chunkZ()));
        chunks.markLoaded("world", 2, -2);
        chunks.removeWorld("WORLD");
        assertFalse(chunks.isLoaded(pos.world(), pos.chunkX(), pos.chunkZ()));

        OnlineOwnerRegistry owners = new OnlineOwnerRegistry();
        UUID id = UUID.randomUUID();
        assertFalse(owners.isOnline(id));
        owners.markOnline(id);
        assertTrue(owners.isOnline(id));
        owners.markOffline(id);
        assertFalse(owners.isOnline(id));
    }
}
