package com.aether.minions.runtime;

import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.loop.ShardedEventLoop;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.job.JobServices;
import com.aether.minions.job.JobStrategy;
import com.aether.minions.job.MinerJob;
import com.aether.minions.storage.MinionStorage;
import com.aether.protection.RegionIdentity;
import com.aether.protection.RegionQuotaProvider;
import com.aether.protection.RegionQuotaService;
import com.aether.runtime.spatial.BlockPos;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MinionV2OptimizationTest {

    private static MinionActor createActor(Path tempDir, JobServices services, ShardedEventLoop shard) {
        MinionStorage.StoredMinion stored = new MinionStorage.StoredMinion(
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Alice",
                "miner",
                "Miner",
                new BlockPos("world", 10, 64, 10),
                MinionFacing.NORTH,
                1,
                0L,
                0,
                100,
                null,
                null,
                MinionSettings.DEFAULTS,
                Set.of(),
                List.of()
        );
        return new MinionActor(stored, new MinerJob(), shard, services, null, null);
    }

    private static JobServices stubServices(Path tempDir) {
        ResourceProvider cp = path -> MinionV2OptimizationTest.class.getClassLoader()
                .getResourceAsStream(path.startsWith("/") ? path.substring(1) : path);
        ConfigDiagnostics diag = new ConfigDiagnostics();
        PluginConfig cfg = new PluginConfig(PluginConfig.createConfigManager(), tempDir, cp, diag::addAll);
        JobServices services = mock(JobServices.class);
        when(services.config()).thenReturn(cfg);
        return services;
    }

    private static ItemStack mockStack(Material material, int initialAmount) {
        ItemStack stack = mock(ItemStack.class);
        final int[] amt = {initialAmount};
        when(stack.getType()).thenReturn(material);
        when(stack.getAmount()).thenAnswer(i -> amt[0]);
        doAnswer(i -> { amt[0] = i.getArgument(0); return null; }).when(stack).setAmount(anyInt());
        when(stack.getMaxStackSize()).thenReturn(64);
        when(stack.isSimilar(any())).thenAnswer(i -> {
            ItemStack other = i.getArgument(0);
            return other != null && other.getType() == material;
        });
        when(stack.clone()).thenAnswer(i -> mockStack(material, amt[0]));
        return stack;
    }

    @Test
    void recoveryEscrowPreservesMaxStorageCapInvarianceAndUnlocksWhenDrained(@TempDir Path tempDir) {
        JobServices services = stubServices(tempDir);
        ShardedEventLoop shard = new ShardedEventLoop(0, 1, "test-shard", null, Throwable::printStackTrace);
        MinionActor actor = createActor(tempDir, services, shard);

        int cap = actor.snapshot().maxStorageItems();
        assertTrue(cap > 0);

        ItemStack overflow = mockStack(Material.DIAMOND, cap + 50);

        ItemStack plainDiamond = mockStack(Material.DIAMOND, 1);
        try (var itemFactory = mockStatic(ItemStack.class)) {
            itemFactory.when(() -> ItemStack.of(Material.DIAMOND)).thenReturn(plainDiamond);
            actor.refundUnplacedItems(List.of(overflow));
        }
        // Strictly enforce maxStorage cap invariance: storage never exceeds cap; excess goes to recoveryEscrow!
        assertEquals(cap, actor.totalStoredItems());
        assertEquals(cap, actor.snapshot().maxStorageItems());
        assertEquals(50, actor.recoveryEscrowCount());
        assertTrue(actor.isPausedForStats(), "Non-empty recovery escrow must pause minion work until emptied");

        // Draining via takeAllStorage empties both storage and recoveryEscrow cleanly
        List<ItemStack> drained = actor.takeAllStorage();
        int totalDrained = drained.stream().mapToInt(ItemStack::getAmount).sum();
        assertEquals(cap + 50, totalDrained);
        assertEquals(0, actor.totalStoredItems());
        assertEquals(0, actor.recoveryEscrowCount());
    }

    @Test
    void mutationBatchCoalescesWorkCycleSnapshotsIntoSinglePublish(@TempDir Path tempDir) {
        JobServices services = stubServices(tempDir);
        ShardedEventLoop shard = new ShardedEventLoop(0, 1, "test-shard", null, Throwable::printStackTrace);
        MinionActor actor = createActor(tempDir, services, shard);

        AtomicInteger listenerCalls = new AtomicInteger();
        actor.addSnapshotListener(snap -> listenerCalls.incrementAndGet());
        long revBefore = actor.snapshot().revision();

        actor.beginMutationBatch();
        actor.toggleWorking(actor.ownerId(), "Alice");
        actor.toggleParticle();
        actor.toggleStorage();
        assertEquals(0, listenerCalls.get(), "No snapshot should be built before batch ends");
        actor.endMutationBatch();

        assertEquals(1, listenerCalls.get(), "Multiple mutations in one batch must coalesce to 1 publish");
        assertEquals(revBefore + 1, actor.snapshot().revision());
    }

    @Test
    void linkedChestRevisionCacheAndBackoffWakeOperateCleanly(@TempDir Path tempDir) {
        JobServices services = stubServices(tempDir);
        ShardedEventLoop shard = new ShardedEventLoop(0, 1, "test-shard", null, Throwable::printStackTrace);
        MinionActor actor = createActor(tempDir, services, shard);

        assertFalse(actor.isLinkedChestUnchangedUnsellable(10L, 1L));
        actor.markLinkedChestUnsellable(10L, 1L);
        assertTrue(actor.isLinkedChestUnchangedUnsellable(10L, 1L));
        assertFalse(actor.isLinkedChestUnchangedUnsellable(11L, 1L));
        assertFalse(actor.isLinkedChestUnchangedUnsellable(10L, 2L));

        UUID islandId = UUID.randomUUID();
        actor.recordSaleRoute("bank-cap-reached", islandId);
        assertTrue(actor.isSalePaused());
        assertEquals("ui-labels.status-bank-full", actor.saleStatusKey());

        // Clearing route unpauses immediately
        actor.recordSaleRoute(null, null);
        assertFalse(actor.isSalePaused());
        assertNull(actor.saleStatusKey());

        // Dynamic RegionQuotaService minion_slots verification
        RegionQuotaService rqs = new RegionQuotaService();
        RegionIdentity region = new RegionIdentity("aethersky", "island-9");
        rqs.addProvider(new RegionQuotaProvider() {
            @Override public RegionIdentity resolveRegion(Location location) { return region; }
            @Override public OptionalInt resolveQuota(RegionIdentity r, String key) {
                return region.equals(r) && "minion_slots".equals(key) ? OptionalInt.of(12) : OptionalInt.empty();
            }
        });
        assertEquals(OptionalInt.of(12), rqs.resolveQuota(region, "minion_slots"));
    }
}
