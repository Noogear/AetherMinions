package com.aether.minions.runtime;

import com.aether.common.metrics.SlidingWindowCounter;

import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.job.JobRegistry;
import com.aether.minions.job.ToolSupport;
import com.aether.minions.job.UpgradeModuleService;
import com.aether.common.format.NumberFormatUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class FeatureUpgradeAndCatchupTest {

    @Test
    void numberFormatUtilFormatsCompactValues() {
        assertEquals("0", NumberFormatUtil.formatCompact(0.0));
        assertEquals("950", NumberFormatUtil.formatCompact(950.0));
        assertEquals("1.25K", NumberFormatUtil.formatCompact(1_250.0));
        assertEquals("3.5M", NumberFormatUtil.formatCompact(3_500_000.0));
        assertEquals("2.1B", NumberFormatUtil.formatCompact(2_100_000_000.0));
    }

    @Test
    void slidingSalesTrackerRecordsAndExpiresOutsideWindow() {
        SlidingWindowCounter tracker = new SlidingWindowCounter();
        long windowMs = 600_000L; // 10 min
        long t0 = 1_000_000L;

        tracker.record(t0, windowMs, 10, 250.5);
        tracker.record(t0 + 5_000L, windowMs, 5, 149.5);

        assertEquals(400.0, tracker.snapshot(t0 + 10_000L, windowMs).valueDouble(), 0.01);
        assertEquals(15L, tracker.snapshot(t0 + 10_000L, windowMs).count());

        assertEquals(0.0, tracker.snapshot(t0 + windowMs + 60_000L, windowMs).valueDouble(), 0.01);
        assertEquals(0L, tracker.snapshot(t0 + windowMs + 60_000L, windowMs).count());
    }

    @Test
    void toolSupportValidatesJobTools(@TempDir Path tempDir) {
        ResourceProvider cp = path -> {
            String normalized = path.startsWith("/") ? path.substring(1) : path;
            return FeatureUpgradeAndCatchupTest.class.getClassLoader().getResourceAsStream(normalized);
        };
        PluginConfig cfg = new PluginConfig(PluginConfig.createConfigManager(), tempDir, cp, d -> {});
        assertTrue(ToolSupport.supportsTool(cfg.job("miner")));
        assertTrue(ToolSupport.supportsTool(cfg.job("generator")));
        assertTrue(ToolSupport.supportsTool(cfg.job("slayer")));
        assertTrue(ToolSupport.supportsTool(cfg.job("fisher")));
        assertFalse(ToolSupport.supportsTool(cfg.job("seller")));
        assertFalse(ToolSupport.supportsTool(cfg.job("feeder")));
        assertFalse(ToolSupport.supportsTool(null));
    }

    @Test
    void upgradeModuleServiceUnlocksSlotsAndDefinesModules() {
        assertEquals(1, UpgradeModuleService.unlockedSlotCount(1));
        assertEquals(2, UpgradeModuleService.unlockedSlotCount(2));
        assertEquals(3, UpgradeModuleService.unlockedSlotCount(3));
        assertEquals(4, UpgradeModuleService.unlockedSlotCount(4));
        assertEquals(4, UpgradeModuleService.unlockedSlotCount(10));

        assertNotNull(UpgradeModuleService.find("compactor"));
        assertNotNull(UpgradeModuleService.find("auto_smelter"));
        assertNotNull(UpgradeModuleService.find("auto_seller"));
        assertNotNull(UpgradeModuleService.find("range_expander"));
        assertNotNull(UpgradeModuleService.find("storage_expander"));
        assertNotNull(UpgradeModuleService.find("fuel_coal"));
        assertNotNull(UpgradeModuleService.find("fuel_lava"));
        assertNotNull(UpgradeModuleService.find("fuel_plasma"));
    }

    @Test
    void jobRegistryRegistersAllElevenJobsIncludingExtensions() {
        JobRegistry registry = new JobRegistry();
        assertNotNull(registry.find("miner"));
        assertNotNull(registry.find("lumberjack"));
        assertNotNull(registry.find("farmer"));
        assertNotNull(registry.find("fisher"));
        assertNotNull(registry.find("slayer"));
        assertNotNull(registry.find("feeder"));
        assertNotNull(registry.find("collector"));
        assertNotNull(registry.find("seller"));
        assertNotNull(registry.find("generator"));
        assertNotNull(registry.find("spawner"));
        assertNotNull(registry.find("healer"));
        assertEquals(11, registry.all().size());
    }

    @Test
    void offlineCatchupRespectsHungerAndStorageCaps(@TempDir Path tempDir) {
        ResourceProvider classpathProvider = path -> {
            String normalized = path.startsWith("/") ? path.substring(1) : path;
            return FeatureUpgradeAndCatchupTest.class.getClassLoader().getResourceAsStream(normalized);
        };
        ConfigDiagnostics diag = new ConfigDiagnostics();
        PluginConfig cfg = new PluginConfig(PluginConfig.createConfigManager(), tempDir, classpathProvider, diag::addAll);
        assertFalse(diag.hasErrors(), () -> diag.formatAll());

        JobSpec minerJob = cfg.job("miner");
        assertNotNull(minerJob);
        MainConfig base = cfg.main();
        MainConfig.GameplaySettings gpEnabled = new MainConfig.GameplaySettings(
            base.gameplay().requireOwnerOnlineToWork(),
            base.gameplay().enableAuditLogs(),
            false,
            base.gameplay().disableTalk(),
            base.gameplay().disableArmAnimation(),
            base.gameplay().smartHandInteract(),
            base.gameplay().talkDurationSeconds(),
            base.gameplay().teleportPrice(),
            base.gameplay().maxChestLinkDistance(),
            base.gameplay().maxNameLength(),
            base.gameplay().keepStatsOnPickup(),
            base.gameplay().keepHungerOnPickup(),
            base.gameplay().numberFormat(),
            base.gameplay().syncProtectionCheckOnWork(),
            base.gameplay().advanced(),
            base.gameplay().clickActions(),
            base.gameplay().visuals(),
            base.gameplay().tools(),
            new MainConfig.OfflineCatchupSettings(true, 24, 0.5, true, true),
            base.gameplay().compactNumberFormat(),
            base.gameplay().sellNotifyIntervalTicks(),
            base.gameplay().salesWindowSeconds(),
            base.gameplay().maxPickupDelay(),
            base.gameplay().strictFeedFoods(),
            base.gameplay().fallbackEdibleRestore(),
            base.gameplay().allowVanillaFuels(),
            base.gameplay().minPlacementDistance(),
            base.gameplay().auditLogRetentionDays(),
            base.gameplay().auditLogMaxRows(),
            base.gameplay().allowOfflineTrust(),
            base.gameplay().minActionIntervalTicks(),
            base.gameplay().hungerCostPerCycle(),
            base.gameplay().maxOfflineCycles(),
            base.gameplay().confirm()
        );
        MainConfig mainWithCatchup = new MainConfig(
            "zh_CN",
            base.commands(),
            base.database(),
            base.performance(),
            base.balance(),
            gpEnabled,
            base.featurePermissions(),
            base.hologram(),
            base.defaults(),
            base.worldFilter(),
            base.placeLimits(),
            base.hooks(),
            base.defaultPlaceItem(),
            base.protection(),
            base.numberFormatting()
        );

        long now = 10_000_000L;
        long twoHoursAgo = now - 7_200_000L;

        // Hunger = 12, free storage = 50 -> must cap at 12!
        MinionSnapshot snap = new MinionSnapshot(
            UUID.randomUUID(), UUID.randomUUID(), "Steve", "miner", "矿工",
            new BlockPos("world", 0, 64, 0), MinionFacing.NORTH,
            1, 0L, 0, 12, 100, null, Set.of(), null,
            MinionSettings.DEFAULTS, List.of(), 50, 0, 1L,
            null, twoHoursAgo, List.of()
        );

        OfflineCatchupService.CatchupCalculation calc = OfflineCatchupService.calculate(snap, minerJob, mainWithCatchup, null, now);
        assertEquals(12, calc.cycles());
        assertEquals(12, calc.hungerConsumed());

        // Storage = 5 free, hunger = 100 -> must cap at 5!
        MinionSnapshot snapStorageCap = new MinionSnapshot(
            UUID.randomUUID(), UUID.randomUUID(), "Steve", "miner", "矿工",
            new BlockPos("world", 0, 64, 0), MinionFacing.NORTH,
            1, 0L, 0, 100, 100, null, Set.of(), null,
            MinionSettings.DEFAULTS, List.of(), 50, 45, 1L,
            null, twoHoursAgo, List.of()
        );
        OfflineCatchupService.CatchupCalculation calcStorage = OfflineCatchupService.calculate(snapStorageCap, minerJob, mainWithCatchup, null, now);
        assertEquals(5, calcStorage.cycles());
        assertEquals(5, calcStorage.hungerConsumed());

        // Custom formula slot unlocking + maxExtraRange cap
        try {
            com.aether.minions.config.UpgradesConfig customUp = new com.aether.minions.config.UpgradesConfig(
                6,
                com.aether.math.FormulaSpec.of("min(max_slots, level * 2)"),
                0.15,
                2.5,
                5,
                4.0,
                com.aether.minions.config.UpgradesConfig.defaults().modules(),
                com.aether.minions.config.UpgradesConfig.defaults().compactorRecipes()
            );
            UpgradeModuleService.applyConfig(customUp);
            assertEquals(2, UpgradeModuleService.unlockedSlotCount(1));
            assertEquals(4, UpgradeModuleService.unlockedSlotCount(2));
            assertEquals(6, UpgradeModuleService.unlockedSlotCount(3));
            assertEquals(6, UpgradeModuleService.maxSlots());
        } finally {
            UpgradeModuleService.applyConfig(com.aether.minions.config.UpgradesConfig.defaults());
        }
    }
}
