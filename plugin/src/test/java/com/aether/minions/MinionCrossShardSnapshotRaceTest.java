package com.aether.minions;

import com.aether.config.core.ResourceProvider;
import com.aether.kernel.ReloadCoordinator;
import com.aether.kernel.ReloadPrepared;
import com.aether.kernel.ReloadReport;
import com.aether.loop.ShardedEventLoop;
import com.aether.loop.ShardedEventLoopGroup;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionUpgradeEntry;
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
import com.aether.hook.skin.SkinService;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.event.Event;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * P0-18 regression test: verifies immutable {@link MinionSnapshot} visibility across shards
 * under heavy concurrent mutations, shard-owned persistence capture, and atomic two-phase
 * {@link ReloadCoordinator} rollback semantics.
 */
class MinionCrossShardSnapshotRaceTest {

    @Test
    void immutableSnapshotsRemainConsistentAcrossShardsUnderConcurrentMutations(@TempDir Path tempDir) throws Exception {
        PluginConfig cfg = loadConfig(tempDir);
        ShardedEventLoopGroup shards = new ShardedEventLoopGroup("SnapshotRace", 4, null, err -> fail(err));
        shards.startAll();
        TransactionGate gate = new TransactionGate();

        try {
            StubJobServices services = new StubJobServices(cfg, gate);
            UUID ownerId = UUID.randomUUID();
            List<MinionActor> actors = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                ShardedEventLoop shard = shards.shardAt(i);
                MinionActor actor = new MinionActor(
                    new MinionStorage.StoredMinion(
                        UUID.randomUUID(), ownerId, "Owner" + i, "miner", "Miner-" + i,
                        new BlockPos("world", i * 16, 64, 0), MinionFacing.NORTH,
                        1, 0L, 0, 50, null, null, MinionSettings.DEFAULTS, Set.of(), List.of()
                    ),
                    new MinerJob(), shard, services, null, null
                );
                actors.add(actor);
            }

            int writerIterations = 300;
            CountDownLatch writersDone = new CountDownLatch(actors.size());
            AtomicReference<Throwable> failure = new AtomicReference<>();

            // Launch mutations on each actor's owning shard
            for (int i = 0; i < actors.size(); i++) {
                MinionActor actor = actors.get(i);
                int idx = i;
                actor.shard().execute(() -> {
                    try {
                        for (int step = 0; step < writerIterations; step++) {
                            UUID friend = UUID.randomUUID();
                            actor.addTrusted(ownerId, "Owner" + idx, friend, "Friend" + step);
                            actor.updateHunger((step % 90) + 1, false, ownerId);
                            actor.rename(ownerId, "Owner" + idx, "Miner-" + idx + "-" + step);
                            actor.installUpgrade(ownerId, "Owner" + idx,
                                new MinionUpgradeEntry(0, "compactor", new byte[0], 0L));
                            if (step % 3 == 0) {
                                actor.removeTrusted(ownerId, "Owner" + idx, friend, "Friend" + step);
                                actor.removeUpgrade(ownerId, "Owner" + idx, 0);
                            }
                            if (step % 5 == 0) {
                                actor.toggleWorking(ownerId, "Owner" + idx);
                            }
                        }
                    } catch (Throwable ex) {
                        failure.compareAndSet(null, ex);
                    } finally {
                        writersDone.countDown();
                    }
                });
            }

            // Concurrently read snapshots from external threads AND opposite shards
            AtomicInteger snapshotsVerified = new AtomicInteger();
            try (ExecutorService readers = Executors.newFixedThreadPool(4)) {
                List<Future<?>> readerTasks = new ArrayList<>();
                for (int r = 0; r < 4; r++) {
                    readerTasks.add(readers.submit(() -> {
                        long[] lastRevisions = new long[actors.size()];
                        while (writersDone.getCount() > 0) {
                            for (int a = 0; a < actors.size(); a++) {
                                MinionSnapshot snap = actors.get(a).snapshot();
                                assertNotNull(snap);
                                assertTrue(snap.revision() >= lastRevisions[a],
                                    "Snapshot revision must never regress across threads");
                                lastRevisions[a] = snap.revision();
                                // Verify strict immutability of exposed collections
                                assertThrows(UnsupportedOperationException.class,
                                    () -> snap.trustedPlayers().add(UUID.randomUUID()));
                                assertThrows(UnsupportedOperationException.class,
                                    () -> snap.storage().clear());
                                assertThrows(UnsupportedOperationException.class,
                                    () -> snap.upgrades().clear());
                                // Verify cross-field invariant consistency
                                int summed = snap.storage().stream().mapToInt(e -> e.amount()).sum();
                                assertEquals(summed, snap.totalStoredItems());
                                assertTrue(snap.maxStorageItems() > 0);
                                snapshotsVerified.incrementAndGet();
                            }
                        }
                    }));
                }

                // Cross-shard reads from another shard thread
                List<CompletableFuture<Void>> crossShardChecks = new ArrayList<>();
                for (int i = 0; i < actors.size(); i++) {
                    MinionActor target = actors.get(i);
                    ShardedEventLoop otherShard = shards.shardAt((i + 1) % actors.size());
                    CompletableFuture<Void> check = new CompletableFuture<>();
                    crossShardChecks.add(check);
                    otherShard.execute(() -> {
                        try {
                            for (int k = 0; k < 200; k++) {
                                MinionSnapshot snap = target.snapshot();
                                assertNotNull(snap.displayName());
                                assertTrue(snap.trustedPlayers().size() >= 0);
                                assertTrue(snap.upgrades().size() >= 0);
                            }
                            check.complete(null);
                        } catch (Throwable ex) {
                            check.completeExceptionally(ex);
                        }
                    });
                }

                assertTrue(writersDone.await(10, TimeUnit.SECONDS), "Shard writers should finish promptly");
                for (Future<?> task : readerTasks) {
                    task.get(5, TimeUnit.SECONDS);
                }
                CompletableFuture.allOf(crossShardChecks.toArray(CompletableFuture[]::new)).get(5, TimeUnit.SECONDS);
            }

            assertNull(failure.get(), () -> "Unexpected failure during concurrent snapshot race: " + failure.get());
            assertTrue(snapshotsVerified.get() > 0, "Reader threads should verify live snapshots");

            // Verify each actor's persistence capture executes on its own shard
            for (MinionActor actor : actors) {
                MinionStorage.StoredMinion stored = CompletableFuture.supplyAsync(() -> {
                    assertTrue(actor.shard().inEventLoop(), "StoredMinion capture must execute on actor's shard");
                    return actor.toStoredMinion();
                }, actor.shard()::execute).get(3, TimeUnit.SECONDS);
                assertEquals(actor.id(), stored.id());
                assertEquals(actor.snapshot().displayName(), stored.customName());
            }
        } finally {
            gate.close();
            shards.shutdownAll(2000L);
        }
    }

    @Test
    void reloadCoordinatorAtomicallyRollsBackOnPrepareFailureAndGuardsReentrancy() throws Exception {
        ReloadCoordinator coordinator = new ReloadCoordinator();
        AtomicReference<String> liveState = new AtomicReference<>("v1");
        AtomicBoolean committed = new AtomicBoolean(false);
        AtomicBoolean failSecond = new AtomicBoolean(true);

        coordinator.register("config", () -> ReloadPrepared.of(
            () -> {
                committed.set(true);
                liveState.set("v2");
            },
            () -> {}
        ));
        coordinator.register("menus", () -> {
            if (failSecond.get()) {
                throw new IllegalStateException("Corrupted menu yaml");
            }
            return ReloadPrepared.NOOP;
        });

        ReloadReport failed = coordinator.reloadSync();
        assertInstanceOf(ReloadReport.Failure.class, failed);
        assertFalse(committed.get(), "No module should commit when any prepare stage fails");
        assertEquals("v1", liveState.get(), "Live state must stay untouched on reload failure");

        // Re-entrancy guard test
        failSecond.set(false);
        CountDownLatch inPrepare = new CountDownLatch(1);
        CountDownLatch releasePrepare = new CountDownLatch(1);
        var blocker = coordinator.register("slow", () -> {
            inPrepare.countDown();
            try {
                assertTrue(releasePrepare.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return ReloadPrepared.NOOP;
        });
        try (ExecutorService exec = Executors.newSingleThreadExecutor()) {
            Future<ReloadReport> first = exec.submit(coordinator::reloadSync);
            assertTrue(inPrepare.await(3, TimeUnit.SECONDS));
            ReloadReport concurrent = coordinator.reloadSync();
            assertInstanceOf(ReloadReport.AlreadyRunning.class, concurrent);
            releasePrepare.countDown();
            ReloadReport finished = first.get(5, TimeUnit.SECONDS);
            assertTrue(finished.isSuccess());
            assertEquals("v2", liveState.get());
        } finally {
            blocker.close();
        }
    }

    private static PluginConfig loadConfig(Path tempDir) {
        ResourceProvider classpathProvider = path -> {
            String normalized = path.startsWith("/") ? path.substring(1) : path;
            return MinionCrossShardSnapshotRaceTest.class.getClassLoader().getResourceAsStream(normalized);
        };
        return new PluginConfig(PluginConfig.createConfigManager(), tempDir, classpathProvider, _ -> {});
    }

    private static final class StubJobServices implements JobServices {
        private final PluginConfig cfg;
        private final TransactionGate gate;
        private final OnlineOwnerRegistry owners = new OnlineOwnerRegistry();
        private final LoadedChunkRegistry chunks = new LoadedChunkRegistry();
        private final WorthService worth;

        StubJobServices(PluginConfig cfg, TransactionGate gate) {
            this.cfg = cfg;
            this.gate = gate;
            this.worth = new WorthService(cfg);
        }

        @Override public @Nullable Plugin plugin() { return null; }
        @Override public PluginConfig config() { return cfg; }
        @Override public @Nullable RegionWorkDispatcher regionDispatcher() { return null; }
        @Override public @Nullable ProtectionService protection() { return null; }
        @Override public WorthService worth() { return worth; }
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
        @Override public void dispatchEvent(Event event) {}
        @Override public void appendLog(MinionLogEntry entry) {}
        @Override public void markDirty(UUID minionId) {}
        @Override public void notifyOwner(UUID ownerId, String messageKey, TagResolver... resolvers) {}
        @Override public Collection<MinionActor> worldMinions(String worldName) { return List.of(); }
        @Override public void deliverFeedPulse(MinionActor target, UUID sourceMinionId, int hungerAmount) {}
    }
}
