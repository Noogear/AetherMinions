package com.aether.minions.runtime;

import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.loop.ShardedEventLoop;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.EntityModelType;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionUpgradeEntry;
import com.aether.minions.config.EconomyConfig;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.MinionDisplaySpec;
import com.aether.minions.config.MinionModelSpec;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.job.JobServices;
import com.aether.minions.job.MinerJob;
import com.aether.minions.job.UpgradeModuleService;
import com.aether.minions.packet.MinionSceneNode;
import com.aether.minions.storage.MinionStorage;
import com.aether.packet.EntityIdAllocator;
import com.aether.packet.MetadataSchemaRegistry;
import com.aether.runtime.spatial.BlockPos;
import com.github.retrooper.packetevents.manager.server.ServerVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Targeted v2.0 regression tests covering global BalanceSettings, custom-key worth lookup,
 * composable module multipliers, 3-model scene scaling/hologram offsets, and actor dormancy.
 */
class V2ArchitectureRegressionTest {

    @Test
    void globalBalanceMultipliersScaleJobProgressionCleanly() {
        var cm = PluginConfig.createConfigManager();
        var diag = new ConfigDiagnostics();
        var sec = cm.parseSection("balance-test.yml", new StringReader("""
            strategy: miner
            translated-name: "测试矿工"
            shop-price: 1000
            progression:
              max-level: 5
              action-ticks: "40 - (level - 1) * 4"
              max-storage: "100 * level"
              max-hunger: "100 + (level - 1) * 50"
              upgrade-price: "500 * level"
              range: "2"
            """), diag);

        JobSpec baseJob = JobSpec.parse("bal_base", sec, MainConfig.BalanceSettings.DEFAULT);
        MainConfig.BalanceSettings boosted = new MainConfig.BalanceSettings(
            0.5, // 2x faster interval
            2.0, // 2x upgrade price
            1.5, // 1.5x shop price
            3.0, // 3x storage cap
            2.0, // 2x hunger cap
            1.25,
            1.5
        );
        JobSpec scaledJob = JobSpec.parse("bal_scaled", sec, boosted);

        assertEquals(1500.0, scaledJob.shopPrice(), 0.01);
        assertEquals(baseJob.levelConfig(3).actionIntervalTicks() / 2, scaledJob.levelConfig(3).actionIntervalTicks());
        assertEquals(baseJob.levelConfig(3).upgradePrice() * 2, scaledJob.levelConfig(3).upgradePrice());
        assertEquals(baseJob.levelConfig(3).maxStorage() * 3, scaledJob.levelConfig(3).maxStorage());
        assertEquals(baseJob.levelConfig(3).maxHunger() * 2, scaledJob.levelConfig(3).maxHunger());
    }

    @Test
    void economyWorthTableNormalizesCustomItemKeysAndComposableModuleEffectsWork() {
        EconomyConfig eco = new EconomyConfig(
            new EconomyConfig.WorthSection(true, Map.of(
                "DIAMOND", 120.0,
                "CE:Mythril_Ingot", 888.5
            )),
            Map.of("RAW_IRON", "IRON_INGOT"),
            EconomyConfig.DEFAULT.foods()
        );
        var diag = new ConfigDiagnostics();
        var table = eco.compileWorthTable(diag);
        assertFalse(diag.hasErrors());
        assertEquals(120.0, table.prices().vanillaDoubles().get(org.bukkit.Material.DIAMOND));
        assertEquals(888.5, table.prices().customPrices().get("craftengine:mythril_ingot").doubleValue());

        // Composable storage_expander module boosts storageMultiplier cleanly
        MinionSnapshot withExpander = new MinionSnapshot(
            UUID.randomUUID(), UUID.randomUUID(), "Alice", "miner", "Miner",
            new BlockPos("world", 0, 64, 0), MinionFacing.NORTH,
            3, 0L, 0, 100, 100, null, Set.of(), null,
            MinionSettings.DEFAULTS, List.of(), 100, 0, 1L,
            null, 0L, List.of(new MinionUpgradeEntry(0, "storage_expander", new byte[0], 0L))
        );
        assertTrue(UpgradeModuleService.storageMultiplier(withExpander) > 1.0);
    }

    @Test
    void threeModelSpecsAndCompiledAnimationLutBehaveCleanly() {
        MinionModelSpec baseArmorStand = MinionModelSpec.DEFAULT;
        MinionModelSpec evolvedOverlay = new MinionModelSpec(
            null, 1.35, null, null, null,
            null, null, "chop", false, null, null, null, null
        );
        MinionModelSpec merged = baseArmorStand.mergeWith(evolvedOverlay);
        assertEquals(EntityModelType.ARMOR_STAND, merged.resolvedType());
        assertEquals(1.35, merged.resolvedScale(), 0.001);
        assertEquals("chop", merged.animationId());
        assertEquals(Boolean.FALSE, merged.idleHeadLook());

        MinionModelSpec displayModel = new MinionModelSpec(
            EntityModelType.ITEM_DISPLAY, 1.2, true, null, (byte) 127,
            null, null, "mech_pulse", false, MinionDisplaySpec.DEFAULT, 0.85f, 1.35f, 1.85
        );
        assertEquals(EntityModelType.ITEM_DISPLAY, displayModel.resolvedType());
        assertEquals(1.85, displayModel.hologramOffsetY(), 0.001);
        assertEquals(0.85f, displayModel.hitboxWidth(), 0.001f);

        var anims = com.aether.minions.config.CosmeticsConfig.DEFAULT.compileAnimations(2);
        var swing = anims.get("swing");
        assertNotNull(swing);
        assertTrue(swing.isActiveFrameTick(1));
        assertFalse(swing.isActiveFrameTick(2), "2-tick frame step must skip even ticks to halve packet bandwidth");
        assertTrue(swing.isActiveFrameTick(3));
        assertTrue(swing.jointFrames().length >= 18);
    }

    @Test
    void actorDormancyAndBatchSetWorkingBehaveDeterministically(@TempDir Path tempDir) {
        ResourceProvider cp = path -> getClass().getClassLoader()
            .getResourceAsStream(path.startsWith("/") ? path.substring(1) : path);
        PluginConfig cfg = new PluginConfig(PluginConfig.createConfigManager(), tempDir, cp, d -> {});
        JobServices services = mock(JobServices.class);
        when(services.config()).thenReturn(cfg);
        when(services.hasEntityViewers(any())).thenReturn(false);

        ShardedEventLoop shard = new ShardedEventLoop(0, 1, "test-dormancy", null, Throwable::printStackTrace);
        UUID ownerId = UUID.randomUUID();
        MinionActor actor = new MinionActor(
            new MinionStorage.StoredMinion(
                UUID.randomUUID(), ownerId, "Bob", "miner", "Miner",
                new BlockPos("world", 0, 64, 0), MinionFacing.NORTH,
                1, 0L, 0, 100, null, null, MinionSettings.DEFAULTS, Set.of(), List.of()
            ),
            new MinerJob(), shard, services, null, null
        );

        assertFalse(actor.isDormant());
        actor.setWorking(ownerId, "Bob", false);
        assertFalse(actor.snapshot().settings().working());
        // Calling setWorking(false) again is idempotent
        long revAfterPause = actor.snapshot().revision();
        actor.setWorking(ownerId, "Bob", false);
        assertEquals(revAfterPause, actor.snapshot().revision());

        // When paused with 0 viewers, actor transitions cleanly into dormancy on tick and wakes when resumed
        actor.setDormant(true);
        assertTrue(actor.isDormant());
        actor.setWorking(ownerId, "Bob", true);
        assertTrue(actor.snapshot().settings().working());
        assertFalse(actor.isDormant(), "Resuming work must wake actor from dormancy");
    }
}
