package com.aether.minions.runtime;

import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobBehaviorSpec;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.job.ToolSupport;
import com.aether.runtime.spatial.BlockPos;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class P3JobAndCatchupConfigTest {

    @Test
    void parsesAllTypedJobBehaviorsAndToolPatterns(@TempDir Path tempDir) {
        var cm = PluginConfig.createConfigManager();
        var diag = new ConfigDiagnostics();
        var genSec = cm.parseSection("p3-gen.yml", new StringReader("""
            strategy: generator
            translated-name: "Custom Generator"
            allowed-tools:
              - "SHEARS"
              - "*_PICKAXE"
              - "DIAMOND_*"
            filter:
              mode: WHITE_LIST
              targets:
                - "COBBLESTONE"
                - "DIAMOND_ORE"
            exp:
              DEFAULT: 1
              DIAMOND_ORE: 5
            behavior:
              y-offset: -2
              max-range: 6
              loot:
                - material: "COBBLESTONE"
                  weight: 70.0
                - material: "DIAMOND_ORE"
                  weight: 30.0
            levels:
              "1":
                action-ticks: 40
                drop-exp-chance: 100.0
            """), diag);

        assertFalse(diag.hasErrors(), () -> diag.formatAll());
        JobSpec job = JobSpec.parse("p3_gen", genSec, MainConfig.BalanceSettings.DEFAULT);
        assertNotNull(job);

        assertEquals(Set.of("SHEARS", "*_PICKAXE", "DIAMOND_*"), job.allowedTools());
        assertTrue(ToolSupport.supportsTool(job));
        assertTrue(ToolSupport.isValidToolMaterial(job, Material.SHEARS));
        assertTrue(ToolSupport.isValidToolMaterial(job, Material.IRON_PICKAXE));
        assertTrue(ToolSupport.isValidToolMaterial(job, Material.DIAMOND_AXE));
        assertFalse(ToolSupport.isValidToolMaterial(job, Material.IRON_HOE));
        assertFalse(ToolSupport.isValidToolMaterial(null, Material.NETHERITE_PICKAXE));

        assertInstanceOf(JobBehaviorSpec.GeneratorBehavior.class, job.behavior());
        var gb = (JobBehaviorSpec.GeneratorBehavior) job.behavior();
        assertEquals(-2, gb.yOffset());
        assertEquals(6, gb.maxRange());
        assertEquals(2, gb.loot().size());

        // Weighted catchup sampling distributes across generator loot while honoring filter & exact cycle count
        Map<Material, Integer> rolled = OfflineCatchupService.rollCatchupMaterials("generator", job, 200);
        int sum = rolled.values().stream().mapToInt(Integer::intValue).sum();
        assertEquals(200, sum);
        assertTrue(rolled.getOrDefault(Material.COBBLESTONE, 0) > 0);
        assertTrue(rolled.getOrDefault(Material.DIAMOND_ORE, 0) > 0);

        // Verify per-strategy typed behavior parsing for spawner, fisher, farmer, miner, lumberjack, slayer
        JobSpec spawner = JobSpec.parse("custom_spawner", cm.parseSection("spawner.yml", new StringReader("""
            strategy: spawner
            behavior:
              spawn-count: 3
              baby: true
              no-ai: true
              require-darkness: true
              max-light-level: 4
              mobs:
                - type: ZOMBIE
                  weight: 80.0
                  count: 2
                - type: SKELETON
                  weight: 20.0
                  count: 1
            levels:
              "1":
                action-ticks: 40
            """), diag), MainConfig.BalanceSettings.DEFAULT);
        var sb = (JobBehaviorSpec.SpawnerBehavior) spawner.behavior();
        assertEquals(3, sb.spawnCount());
        assertTrue(sb.baby());
        assertTrue(sb.noAi());
        assertTrue(sb.requireDarkness());
        assertEquals(4, sb.maxLightLevel());
        assertEquals(2, sb.mobs().size());

        JobSpec fisherCustom = JobSpec.parse("custom_fisher", cm.parseSection("fisher.yml", new StringReader("""
            strategy: fisher
            behavior:
              liquids: ["LAVA", "WATER"]
              treasure-luck-factor: 0.08
            levels:
              "1":
                action-ticks: 40
            """), diag), MainConfig.BalanceSettings.DEFAULT);
        var fib = (JobBehaviorSpec.FisherBehavior) fisherCustom.behavior();
        assertEquals(Set.of(Material.LAVA, Material.WATER), fib.liquids());
        assertEquals(0.08, fib.treasureLuckFactor());

        JobSpec farmerCustom = JobSpec.parse("custom_farmer", cm.parseSection("farmer.yml", new StringReader("""
            strategy: farmer
            behavior:
              hydrate-farmland: false
              sweet-berry-min: 3
              sweet-berry-max: 5
              tall-crop-max-height: 5
            levels:
              "1":
                action-ticks: 40
            """), diag), MainConfig.BalanceSettings.DEFAULT);
        var fab = (JobBehaviorSpec.FarmerBehavior) farmerCustom.behavior();
        assertFalse(fab.hydrateFarmland());
        assertEquals(3, fab.sweetBerryMin());
        assertEquals(5, fab.sweetBerryMax());
        assertEquals(5, fab.tallCropMaxHeight());

        JobSpec lumberCustom = JobSpec.parse("custom_lumber", cm.parseSection("lumber.yml", new StringReader("""
            strategy: lumberjack
            behavior:
              extra-saplings:
                BAMBOO_BLOCK: BAMBOO
            levels:
              "1":
                action-ticks: 40
            """), diag), MainConfig.BalanceSettings.DEFAULT);
        var lb = (JobBehaviorSpec.LumberjackBehavior) lumberCustom.behavior();
        assertEquals(Material.BAMBOO, lb.extraSaplings().get(Material.BAMBOO_BLOCK));

        ResourceProvider cp = path -> getClass().getClassLoader().getResourceAsStream(path.startsWith("/") ? path.substring(1) : path);
        PluginConfig cfg = new PluginConfig(PluginConfig.createConfigManager(), tempDir, cp, diag::addAll);
        JobSpec minerJob = cfg.job("miner");
        assertNotNull(minerJob);
        assertTrue(ToolSupport.isValidToolMaterial(minerJob, Material.NETHERITE_PICKAXE));
        assertFalse(ToolSupport.isValidToolMaterial(minerJob, Material.SHEARS));
        MainConfig base = cfg.main();
        MainConfig.GameplaySettings gp = new MainConfig.GameplaySettings(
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
            new MainConfig.OfflineCatchupSettings(true, 24, 1.0, true, true),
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
        MainConfig mainCatchup = new MainConfig(
            "zh_CN", base.commands(), base.database(), base.performance(), base.balance(), gp,
            base.featurePermissions(), base.hologram(), base.defaults(), base.worldFilter(),
            base.placeLimits(), base.hooks(), base.defaultPlaceItem(),
            base.protection(), base.numberFormatting()
        );
        long now = 10_000_000L;
        MinionSnapshot snap = new MinionSnapshot(
            UUID.randomUUID(), UUID.randomUUID(), "Steve", "p3_gen", "Gen",
            new BlockPos("world", 0, 64, 0), MinionFacing.NORTH,
            1, 0L, 0, 50, 100, null, Set.of(), null,
            MinionSettings.DEFAULTS, List.of(), 50, 0, 1L,
            null, now - 3_600_000L, List.of()
        );
        OfflineCatchupService.CatchupCalculation calc = OfflineCatchupService.calculate(snap, job, mainCatchup, null, now);
        assertEquals(50, calc.cycles());
        assertTrue(calc.expGained() >= 50);

        // Weighted fish loot catchup honors filter
        JobSpec fisher = cfg.job("fisher");
        assertNotNull(fisher);
        Map<Material, Integer> fishRolled = OfflineCatchupService.rollCatchupMaterials("fisher", fisher, 100);
        assertEquals(100, fishRolled.values().stream().mapToInt(Integer::intValue).sum());
        assertTrue(fishRolled.size() > 1);
    }
}
