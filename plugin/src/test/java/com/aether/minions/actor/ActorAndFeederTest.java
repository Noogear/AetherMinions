package com.aether.minions.actor;

import com.aether.config.core.ResourceProvider;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.packet.PacketItemFactory;
import com.aether.hook.skin.SkinService;
import com.aether.minions.config.PluginConfig;
import com.aether.protection.ProtectionService;
import com.aether.hook.economy.VaultEconomyBridge;
import com.aether.economy.ledger.CurrencyId;
import com.aether.economy.ledger.CurrencyRegistry;
import com.aether.economy.ledger.CurrencySpec;
import com.aether.economy.ledger.EconomyLedgerService;
import com.aether.economy.ledger.TransferReceipt;
import com.aether.economy.ledger.MultiLegTransfer;
import com.aether.economy.ledger.TxChannel;
import com.aether.minions.hook.WorthService;
import com.aether.minions.job.FeederJob;
import com.aether.minions.job.JobServices;
import com.aether.minions.job.MinerJob;
import com.aether.minions.packet.MinionSceneNode;
import com.aether.packet.PacketDispatcher;
import com.aether.packet.PacketInteractionRouter;
import com.aether.minions.packet.StaticMinionSpatialIndex;
import com.aether.runtime.OnlineOwnerRegistry;
import com.aether.loop.ShardedEventLoop;
import com.aether.loop.ShardedEventLoopGroup;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import com.aether.runtime.spatial.RegionWorkDispatcher;
import com.aether.minions.storage.MinionStorage;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.event.Event;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ActorAndFeederTest {

    @Test
    void actorMutationsAndAsyncFeederJobExecuteCleanlyOnShard(@TempDir Path tempDir) throws Exception {
        ResourceProvider classpathProvider = path -> {
            String normalized = path.startsWith("/") ? path.substring(1) : path;
            return ActorAndFeederTest.class.getClassLoader().getResourceAsStream(normalized);
        };
        PluginConfig cfg = new PluginConfig(PluginConfig.createConfigManager(), tempDir, classpathProvider, d -> {});
        ShardedEventLoopGroup shards = new ShardedEventLoopGroup("TestMinions", 1, null, err -> fail(err));
        shards.startAll();
        ShardedEventLoop shard = shards.primaryShard();

        try {
            FakeServices services = new FakeServices(cfg);
            UUID ownerId = UUID.randomUUID();
            UUID minerId = UUID.randomUUID();
            UUID feederId = UUID.randomUUID();

            MinionActor hungryMiner = new MinionActor(
                new MinionStorage.StoredMinion(
                    minerId, ownerId, "Bob", "miner", "矿工一号",
                    new BlockPos("world", 10, 64, 10), MinionFacing.NORTH,
                    1, 0L, 0, 20, null, null, MinionSettings.DEFAULTS, Set.of(), List.of()
                ),
                new MinerJob(), shard, services, null, null
            );

            MinionActor feeder = new MinionActor(
                new MinionStorage.StoredMinion(
                    feederId, ownerId, "Bob", "feeder", "供餐员",
                    new BlockPos("world", 13, 64, 10), MinionFacing.SOUTH,
                    1, 0L, 0, 100, null, null, MinionSettings.DEFAULTS, Set.of(), List.of()
                ),
                new FeederJob(), shard, services, null, null
            );
            MinionActor secondHungryFeeder = new MinionActor(
                new MinionStorage.StoredMinion(
                    UUID.randomUUID(), ownerId, "Bob", "feeder", "供餐员二号",
                    new BlockPos("world", 12, 64, 10), MinionFacing.NORTH,
                    1, 0L, 0, 15, null, null, MinionSettings.DEFAULTS, Set.of(), List.of()
                ),
                new FeederJob(), shard, services, null, null
            );
            services.actors.add(hungryMiner);
            services.actors.add(feeder);
            services.actors.add(secondHungryFeeder);

            AtomicInteger snapshotUpdates = new AtomicInteger();
            CountDownLatch bothUpdatedLatch = new CountDownLatch(2);
            hungryMiner.addSnapshotListener(snap -> {
                snapshotUpdates.incrementAndGet();
                if (snap.hunger() > 20) {
                    bothUpdatedLatch.countDown();
                }
            });
            feeder.addSnapshotListener(snap -> {
                if (snap.stats() >= 1 && snap.hunger() == 99) {
                    bothUpdatedLatch.countDown();
                }
            });

            // Trigger FeederJob purely asynchronously on the shard thread
            shard.execute(() -> new FeederJob().executeAsyncTick(
                feeder,
                cfg.job("feeder"),
                cfg.job("feeder").levelConfig(1),
                feeder.snapshot(),
                services
            ));

            assertTrue(bothUpdatedLatch.await(3, TimeUnit.SECONDS), "FeederJob should update both feeder and hungry minion asynchronously");
            assertEquals(30, hungryMiner.snapshot().hunger());
            assertEquals(15, secondHungryFeeder.snapshot().hunger(), "Feeder should skip other feeders by default");
            assertTrue(feeder.snapshot().stats() >= 1);
            assertEquals(99, feeder.snapshot().hunger());
            assertFalse(services.logs.isEmpty(), "Feed action should record audit log");

            CountDownLatch stateLatch = new CountDownLatch(1);
            shard.execute(() -> {
                hungryMiner.rotateClockwise(ownerId, "Bob");
                hungryMiner.rename(ownerId, "Bob", "一个非常长非常长超过三十二个字符限制的名字测试文本ABCDEFGHIJK");
                hungryMiner.addTrusted(ownerId, "Bob", UUID.randomUUID(), "Friend");
                // Test auto-unlink on invalidated chest outcome
                hungryMiner.linkChest(ownerId, "Bob", new BlockPos("world", 10, 64, 11));
                hungryMiner.completeWorkCycle(new com.aether.minions.job.JobStrategy.WorkOutcome(
                    1, List.of(), 2, List.of(), false, null, true, 0, 0.0, true
                ));
                stateLatch.countDown();
            });
            assertTrue(stateLatch.await(3, TimeUnit.SECONDS));

            MinionSnapshot after = hungryMiner.snapshot();
            assertEquals(MinionFacing.EAST, after.facing());
            assertTrue(after.displayName().length() <= cfg.main().gameplay().maxNameLength());
            assertEquals(1, after.trustedPlayers().size());
            assertNull(after.linkedChest(), "Broken/invalidated chest should auto-unlink");
            assertTrue(snapshotUpdates.get() >= 4);

            // Verify resetName restores job template name and free upgrade succeeds without Vault & refills hunger
            CountDownLatch resetLatch = new CountDownLatch(1);
            shard.execute(() -> {
                hungryMiner.resetName(ownerId, "Bob");
                resetLatch.countDown();
            });
            assertTrue(resetLatch.await(3, TimeUnit.SECONDS));
            assertEquals("Bob 的矿工", hungryMiner.snapshot().displayName());

            org.bukkit.entity.Player ownerProxy = (org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(
                org.bukkit.entity.Player.class.getClassLoader(),
                new Class<?>[]{org.bukkit.entity.Player.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getUniqueId" -> ownerId;
                    case "getName" -> "Bob";
                    default -> null;
                }
            );
            // Paid upgrade fails gracefully when Vault is absent
            CountDownLatch paidFailLatch = new CountDownLatch(1);
            final MinionActor.UpgradeResult[] paidRes = new MinionActor.UpgradeResult[1];
            shard.execute(() -> {
                hungryMiner.upgrade(ownerProxy, Runnable::run, () -> true).thenAccept(result -> {
                    paidRes[0] = result;
                    paidFailLatch.countDown();
                });
            });
            assertTrue(paidFailLatch.await(3, TimeUnit.SECONDS));
            assertFalse(paidRes[0].success());
            assertEquals("upgrade.no-money", paidRes[0].messageKey());

            var ledger = org.mockito.Mockito.mock(EconomyLedgerService.class);
            services.ledger = ledger;
            var coins = new CurrencyId(0, "coins");
            org.mockito.Mockito.when(ledger.currencies()).thenReturn(new CurrencyRegistry(List.of(
                    new CurrencySpec(coins, "Coins", "$", 2, 0, Long.MAX_VALUE, true, true, 0, true, null))));
            var active = new java.util.concurrent.atomic.AtomicBoolean(true);
            var refunds = new AtomicInteger();
            var pendingDebit = new java.util.concurrent.LinkedBlockingQueue<MultiLegTransfer>();
            var debited = new java.util.concurrent.CompletableFuture<TransferReceipt>();
            org.mockito.Mockito.when(ledger.submit(org.mockito.ArgumentMatchers.any())).thenAnswer(call -> {
                MultiLegTransfer transfer = call.getArgument(0);
                if (transfer.channel() == TxChannel.REFUND) {
                    refunds.incrementAndGet();
                    return java.util.concurrent.CompletableFuture.completedStage(
                            new TransferReceipt(transfer.txId(), true, null, new long[0]));
                }
                pendingDebit.add(transfer);
                return debited;
            });
            var upgrade = new java.util.concurrent.CompletableFuture<MinionActor.UpgradeResult>();
            int previous = hungryMiner.snapshot().level();
            shard.execute(() -> hungryMiner.upgrade(ownerProxy, Runnable::run, active::get).thenAccept(upgrade::complete));
            MultiLegTransfer debit = pendingDebit.poll(3, TimeUnit.SECONDS);
            assertNotNull(debit);
            active.set(false);
            assertEquals(0, refunds.get());
            debited.complete(new TransferReceipt(debit.txId(), true, null, new long[0]));
            assertEquals("upgrade.changed", upgrade.get(3, TimeUnit.SECONDS).messageKey());
            assertEquals(previous, hungryMiner.snapshot().level());
            assertEquals(1, refunds.get());
        } finally {
            shards.shutdownAll(1500L);
        }
    }

    private static final class FakeServices implements JobServices {
        final PluginConfig cfg;
        final OnlineOwnerRegistry owners = new OnlineOwnerRegistry();
        final LoadedChunkRegistry chunks = new LoadedChunkRegistry();
        final WorthService worth;
        VaultEconomyBridge economy = new VaultEconomyBridge();
        EconomyLedgerService ledger;
        final List<MinionActor> actors = new CopyOnWriteArrayList<>();
        final List<MinionLogEntry> logs = new CopyOnWriteArrayList<>();

        FakeServices(PluginConfig cfg) {
            this.cfg = cfg;
            this.worth = new WorthService(cfg);
        }

        @Override public @Nullable Plugin plugin() { return null; }
        @Override public PluginConfig config() { return cfg; }
        @Override public @Nullable RegionWorkDispatcher regionDispatcher() { return null; }
        @Override public @Nullable ProtectionService protection() { return null; }
        @Override public WorthService worth() { return worth; }
        @Override public VaultEconomyBridge economy() { return economy; }
        @Override public EconomyLedgerService ledger() { return ledger; }
        @Override public @Nullable StaticMinionSpatialIndex spatialIndex() { return null; }
        @Override public @Nullable PacketDispatcher packetDispatcher() { return null; }
        @Override public @Nullable PacketInteractionRouter<UUID> interactionRouter() { return null; }
        @Override public @Nullable SkinService skinService() { return null; }
        @Override public @Nullable PacketItemFactory itemFactory() { return null; }
        @Override public OnlineOwnerRegistry onlineOwners() { return owners; }
        @Override public LoadedChunkRegistry loadedChunks() { return chunks; }
        @Override public void emitParticles(UUID minionId, @Nullable String particleName, List<BlockPos> points, int count) {}
        @Override public void refreshHologramViewers(MinionSceneNode node) {}
        @Override public void syncModelReplacement(MinionSceneNode node, int oldPrimaryId, @Nullable ShardedEventLoop shard) {}
        @Override public void syncHologramToggle(MinionSceneNode node) {}
        @Override public void sendNodeUpdatePackets(UUID minionId, List<PacketWrapper<?>> packets) {}
        @Override public void dispatchEvent(Event event) {}
        @Override public void appendLog(MinionLogEntry entry) { logs.add(entry); }
        @Override public void markDirty(UUID minionId) {}
        @Override public void notifyOwner(UUID ownerId, String messageKey, TagResolver... resolvers) {}
        @Override public Collection<MinionActor> worldMinions(String worldName) { return actors; }
        @Override public void deliverFeedPulse(MinionActor target, UUID sourceMinionId, int hungerAmount) {
            target.shard().execute(() -> target.applyFeedPulse(hungerAmount, sourceMinionId));
        }
    }
}
