package com.aether.minions;

import com.aether.config.core.ResourceProvider;
import com.aether.economy.ledger.CurrencyId;
import com.aether.economy.ledger.CurrencyRegistry;
import com.aether.economy.ledger.CurrencySpec;
import com.aether.economy.ledger.EconomyLedgerService;
import com.aether.economy.ledger.MultiLegTransfer;
import com.aether.economy.ledger.TransferReceipt;
import com.aether.hook.skin.SkinService;
import com.aether.loop.ShardedEventLoop;
import com.aether.loop.ShardedEventLoopGroup;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.event.MinionUpgradeEvent;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.hook.WorthService;
import com.aether.minions.job.JobServices;
import com.aether.minions.job.MinerJob;
import com.aether.minions.packet.MinionSceneNode;
import com.aether.minions.packet.StaticMinionSpatialIndex;
import com.aether.minions.storage.MinionStorage;
import com.aether.packet.PacketDispatcher;
import com.aether.packet.PacketInteractionRouter;
import com.aether.packet.PacketItemFactory;
import com.aether.protection.ProtectionService;
import com.aether.runtime.OnlineOwnerRegistry;
import com.aether.runtime.spatial.BlockPos;
import com.aether.runtime.spatial.LoadedChunkRegistry;
import com.aether.runtime.spatial.RegionWorkDispatcher;
import com.aether.runtime.tx.TransactionGate;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * P0-18 regression test: verifies {@code onShard()} ALWAYS dispatches continuations onto the
 * actor's owning {@link ShardedEventLoop} even when the upstream {@link CompletableFuture} stage
 * is already completed, and verifies {@link TransactionGate} is runtime-scoped (no global static
 * {@code MinionActor.TRANSACTIONS}).
 */
class MinionOnShardIsolationTest {

    @Test
    void onShardDispatchesToActorShardEvenWhenStageIsAlreadyCompleted(@TempDir Path tempDir) throws Exception {
        PluginConfig cfg = loadConfig(tempDir);
        ShardedEventLoopGroup shards = new ShardedEventLoopGroup("OnShardIsolation", 2, null, err -> fail(err));
        shards.startAll();
        TransactionGate gate = new TransactionGate();

        try {
            ShardedEventLoop actorShard = shards.shardAt(0);
            ShardedEventLoop foreignShard = shards.shardAt(1);
            IsolationServices services = new IsolationServices(cfg, gate);
            MinionActor actor = createActor(actorShard, services);

            // 1. Calling onShard from a non-shard test thread with an ALREADY completed stage
            CompletableFuture<String> alreadyDone = CompletableFuture.completedFuture("ok");
            AtomicReference<String> executedThread = new AtomicReference<>();
            AtomicBoolean ranOnActorShard = new AtomicBoolean(false);
            String result = actor.onShard(alreadyDone, value -> {
                executedThread.set(Thread.currentThread().getName());
                ranOnActorShard.set(actorShard.inEventLoop());
                return value + "-shard";
            }).get(3, TimeUnit.SECONDS);

            assertEquals("ok-shard", result);
            assertTrue(ranOnActorShard.get(), "Already-completed stage must still dispatch onto actor's shard");
            assertNotEquals(Thread.currentThread().getName(), executedThread.get());

            // 2. Calling onShard from a DIFFERENT shard thread with an ALREADY completed stage
            AtomicBoolean foreignDispatchRanOnOwnerShard = new AtomicBoolean(false);
            AtomicBoolean foreignDispatchNotOnForeignShard = new AtomicBoolean(false);
            CompletableFuture<Integer> crossResult = CompletableFuture.supplyAsync(
                () -> actor.onShard(CompletableFuture.completedFuture(41), n -> {
                    foreignDispatchRanOnOwnerShard.set(actorShard.inEventLoop());
                    foreignDispatchNotOnForeignShard.set(!foreignShard.inEventLoop());
                    return n + 1;
                }),
                foreignShard::execute
            ).thenCompose(f -> f);

            assertEquals(42, crossResult.get(3, TimeUnit.SECONDS));
            assertTrue(foreignDispatchRanOnOwnerShard.get(), "Foreign shard caller must never run continuation inline");
            assertTrue(foreignDispatchNotOnForeignShard.get());
        } finally {
            gate.close();
            shards.shutdownAll(2000L);
        }
    }

    @Test
    void upgradeCommitWithPreCompletedLedgerStageRunsStrictlyOnActorShard(@TempDir Path tempDir) throws Exception {
        PluginConfig cfg = loadConfig(tempDir);
        ShardedEventLoopGroup shards = new ShardedEventLoopGroup("UpgradeIsolation", 2, null, err -> fail(err));
        shards.startAll();
        TransactionGate gate = new TransactionGate();

        try {
            ShardedEventLoop actorShard = shards.shardAt(0);
            IsolationServices services = new IsolationServices(cfg, gate);

            EconomyLedgerService ledger = Mockito.mock(EconomyLedgerService.class);
            CurrencyId coins = new CurrencyId(0, "coins");
            Mockito.when(ledger.currencies()).thenReturn(new CurrencyRegistry(List.of(
                new CurrencySpec(coins, "Coins", "$", 2, 0, Long.MAX_VALUE, true, true, 0, true, null)
            )));
            // Return an ALREADY COMPLETED future from ledger.submit to test the completed-stage bypass bug
            Mockito.when(ledger.submit(ArgumentMatchers.any())).thenAnswer(call -> {
                MultiLegTransfer tx = call.getArgument(0);
                return CompletableFuture.completedStage(new TransferReceipt(tx.txId(), true, null, new long[0]));
            });
            services.ledger = ledger;

            AtomicBoolean upgradeEventOnActorShard = new AtomicBoolean(false);
            services.onEvent = event -> {
                if (event instanceof MinionUpgradeEvent) {
                    upgradeEventOnActorShard.set(actorShard.inEventLoop());
                }
            };

            MinionActor actor = createActor(actorShard, services);
            Player ownerProxy = (Player) Proxy.newProxyInstance(
                Player.class.getClassLoader(),
                new Class<?>[]{Player.class},
                (_, method, _) -> switch (method.getName()) {
                    case "getUniqueId" -> actor.ownerId();
                    case "getName" -> "Alice";
                    default -> null;
                }
            );

            // Invoke upgrade from test thread (NOT actorShard), with inline executor + already-completed debit
            MinionActor.UpgradeResult res = actor.upgrade(ownerProxy, Runnable::run, () -> true)
                .get(3, TimeUnit.SECONDS);

            assertTrue(res.success(), "Upgrade should succeed");
            assertEquals(2, res.newLevel());
            assertTrue(upgradeEventOnActorShard.get(),
                "Upgrade commit & event dispatch must run on actor's shard even when debit future is already completed");
        } finally {
            gate.close();
            shards.shutdownAll(2000L);
        }
    }

    @Test
    void transactionGateIsInstanceScopedWithNoStaticSingleton(@TempDir Path tempDir) throws Exception {
        // Verify MinionActor no longer exposes static global TRANSACTIONS
        assertThrows(NoSuchFieldException.class, () -> MinionActor.class.getDeclaredField("TRANSACTIONS"));

        PluginConfig cfg = loadConfig(tempDir);
        ShardedEventLoopGroup shards = new ShardedEventLoopGroup("TxScope", 1, null, err -> fail(err));
        shards.startAll();
        TransactionGate gateA = new TransactionGate();
        TransactionGate gateB = new TransactionGate();
        try {
            MinionActor actorA = createActor(shards.primaryShard(), new IsolationServices(cfg, gateA));
            MinionActor actorB = createActor(shards.primaryShard(), new IsolationServices(cfg, gateB));

            assertSame(gateA, actorA.transactions());
            assertSame(gateB, actorB.transactions());
            assertNotSame(actorA.transactions(), actorB.transactions());

            String sharedKey = UUID.randomUUID().toString();
            try (var permitA = actorA.transactions().tryAcquire("minions:upgrade", sharedKey, Duration.ofSeconds(5)).orElseThrow()) {
                assertTrue(permitA.active());
                var permitB = actorB.transactions().tryAcquire("minions:upgrade", sharedKey, Duration.ofSeconds(5));
                assertTrue(permitB.isPresent(), "Separate runtime TransactionGates must never block each other");
                permitB.get().close();
            }
        } finally {
            gateA.close();
            gateB.close();
            shards.shutdownAll(2000L);
        }
    }

    private static MinionActor createActor(ShardedEventLoop shard, IsolationServices services) {
        UUID ownerId = UUID.randomUUID();
        return new MinionActor(
            new MinionStorage.StoredMinion(
                UUID.randomUUID(), ownerId, "Alice", "miner", "Alice Miner",
                new BlockPos("world", 0, 64, 0), MinionFacing.NORTH,
                1, 0L, 0, 100, null, null, MinionSettings.DEFAULTS, Set.of(), List.of()
            ),
            new MinerJob(), shard, services, null, null
        );
    }

    private static PluginConfig loadConfig(Path tempDir) {
        ResourceProvider classpathProvider = path -> {
            String normalized = path.startsWith("/") ? path.substring(1) : path;
            return MinionOnShardIsolationTest.class.getClassLoader().getResourceAsStream(normalized);
        };
        return new PluginConfig(PluginConfig.createConfigManager(), tempDir, classpathProvider, _ -> {});
    }

    private static final class IsolationServices implements JobServices {
        private final PluginConfig cfg;
        private final TransactionGate gate;
        private final OnlineOwnerRegistry owners = new OnlineOwnerRegistry();
        private final LoadedChunkRegistry chunks = new LoadedChunkRegistry();
        private final WorthService worth;
        EconomyLedgerService ledger;
        java.util.function.Consumer<Event> onEvent = _ -> {};

        IsolationServices(PluginConfig cfg, TransactionGate gate) {
            this.cfg = cfg;
            this.gate = gate;
            this.worth = new WorthService(cfg);
        }

        @Override public @Nullable Plugin plugin() { return null; }
        @Override public PluginConfig config() { return cfg; }
        @Override public @Nullable RegionWorkDispatcher regionDispatcher() { return null; }
        @Override public @Nullable ProtectionService protection() { return null; }
        @Override public WorthService worth() { return worth; }
        @Override public EconomyLedgerService ledger() { return ledger; }
        @Override public @Nullable StaticMinionSpatialIndex spatialIndex() { return null; }
        @Override public @Nullable PacketDispatcher packetDispatcher() { return null; }
        @Override public @Nullable PacketInteractionRouter<UUID> interactionRouter() { return null; }
        @Override public @Nullable SkinService skinService() { return null; }
        @Override public @Nullable PacketItemFactory itemFactory() { return null; }
        @Override public OnlineOwnerRegistry onlineOwners() { return owners; }
        @Override public LoadedChunkRegistry loadedChunks() { return chunks; }
        @Override public TransactionGate transactions() { return gate; }
        @Override public void emitParticles(UUID minionId, @Nullable String particleName, List<BlockPos> points, int count) {}
        @Override public void refreshHologramViewers(MinionSceneNode node) {}
        @Override public void syncModelReplacement(MinionSceneNode node, int oldPrimaryId, @Nullable ShardedEventLoop shard) {}
        @Override public void syncHologramToggle(MinionSceneNode node) {}
        @Override public void sendNodeUpdatePackets(UUID minionId, List<PacketWrapper<?>> packets) {}
        @Override public void dispatchEvent(Event event) { onEvent.accept(event); }
        @Override public void appendLog(MinionLogEntry entry) {}
        @Override public void markDirty(UUID minionId) {}
        @Override public void notifyOwner(UUID ownerId, String messageKey, TagResolver... resolvers) {}
        @Override public Collection<MinionActor> worldMinions(String worldName) { return List.of(); }
        @Override public void deliverFeedPulse(MinionActor target, UUID sourceMinionId, int hungerAmount) {}
    }
}
