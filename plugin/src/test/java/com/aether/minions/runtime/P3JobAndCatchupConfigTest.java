package com.aether.minions.runtime;

import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionSettings;
import com.aether.minions.api.model.MinionSnapshot;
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
    void parsesAllP3JobExtrasAndToolPatterns(@TempDir Path tempDir) {
        var cm = PluginConfig.createConfigManager();
        var diag = new ConfigDiagnostics();
        var sec = cm.parseSection("p3-custom.yml", new StringReader("""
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
            extras:
              generator-y-offset: -2
              generator-loot:
                - material: "COBBLESTONE"
                  weight: 70.0
                - material: "DIAMOND_ORE"
                  weight: 30.0
              healer-target-mode: ALL_PLAYERS
              healer-effects:
                - effect: HASTE
                  min-level: 1
                  duration-ticks: 80
                  amplifier: 1
                - effect: REGENERATION
                  min-level: 2
                  duration-ticks: 120
                  amplifier: 0
              spawner-spawn-count: 3
              spawner-baby: true
              spawner-no-ai: true
              spawner-require-darkness: true
              spawner-max-light-level: 4
              spawner-mobs:
                - type: ZOMBIE
                  weight: 80.0
                  count: 2
                - type: SKELETON
                  weight: 20.0
                  count: 1
              fisher-liquids:
                - "LAVA"
                - "WATER"
              hydrate-farmland: false
              sweet-berry-min: 3
              sweet-berry-max: 5
              miner-plane-width: 5
              miner-max-blocks-per-cycle: 12
              extra-saplings:
                BAMBOO_BLOCK: BAMBOO
              slayer-protect-named: true
              slayer-protect-tamed: true
              slayer-protect-villagers: true
            levels:
              "1":
                action-ticks: 40
                drop-exp-chance: 100.0
            """), diag);

        assertFalse(diag.hasErrors(), () -> diag.formatAll());
        JobSpec job = JobSpec.parse("p3_gen", sec);
        assertNotNull(job);

        assertEquals(Set.of("SHEARS", "*_PICKAXE", "DIAMOND_*"), job.allowedTools());
        assertTrue(ToolSupport.supportsTool(job));
        assertTrue(ToolSupport.isValidToolMaterial(job, Material.SHEARS));
        assertTrue(ToolSupport.isValidToolMaterial(job, Material.IRON_PICKAXE));
        assertTrue(ToolSupport.isValidToolMaterial(job, Material.DIAMOND_AXE));
        assertFalse(ToolSupport.isValidToolMaterial(job, Material.IRON_HOE));
        assertFalse(ToolSupport.isValidToolMaterial(null, Material.NETHERITE_PICKAXE));

        JobSpec.JobExtras ex = job.extras();
        assertEquals(-2, ex.generatorYOffset());
        assertEquals(2, ex.generatorLoot().size());
        assertEquals("ALL_PLAYERS", ex.healerTargetMode());
        assertEquals(2, ex.healerEffects().size());
        assertEquals("HASTE", ex.healerEffects().getFirst().potionEffect());
        assertEquals(3, ex.spawnerSpawnCount());
        assertTrue(ex.spawnerBaby());
        assertTrue(ex.spawnerNoAi());
        assertTrue(ex.spawnerRequireDarkness());
        assertEquals(4, ex.spawnerMaxLightLevel());
        assertEquals(2, ex.spawnerMobs().size());
        assertEquals("ZOMBIE", ex.spawnerMobs().getFirst().entityType());
        assertEquals(2, ex.spawnerMobs().getFirst().count());
        assertEquals(Set.of(Material.LAVA, Material.WATER), ex.fisherLiquids());
        assertFalse(ex.hydrateFarmland());
        assertEquals(3, ex.sweetBerryMin());
        assertEquals(5, ex.sweetBerryMax());
        assertEquals(5, ex.minerPlaneWidth());
        assertEquals(12, ex.minerMaxBlocksPerCycle());
        assertEquals(Material.BAMBOO, ex.extraSaplings().get(Material.BAMBOO_BLOCK));
        assertTrue(ex.slayerProtectNamed());
        assertTrue(ex.slayerProtectTamed());
        assertTrue(ex.slayerProtectVillagers());

        // Weighted catchup sampling distributes across generator-loot while honoring filter & exact cycle count
        Map<Material, Integer> rolled = OfflineCatchupService.rollCatchupMaterials("generator", job, 200);
        int sum = rolled.values().stream().mapToInt(Integer::intValue).sum();
        assertEquals(200, sum);
        assertTrue(rolled.getOrDefault(Material.COBBLESTONE, 0) > 0);
        assertTrue(rolled.getOrDefault(Material.DIAMOND_ORE, 0) > 0);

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
            base.gameplay().preferDialog(),
            base.gameplay().allowOfflineTrust(),
            base.gameplay().minActionIntervalTicks(),
            base.gameplay().hungerCostPerCycle(),
            base.gameplay().maxOfflineCycles(),
            base.gameplay().confirm()
        );
        MainConfig mainCatchup = new MainConfig(
            "zh_CN", base.commands(), base.database(), base.performance(), gp,
            base.hologram(), base.defaults(), base.worldFilter(),
            base.placeLimits(), base.hooks(), base.defaultPlaceItem(), base.smeltConversions(),
            base.feedFoods(), base.protection(), base.numberFormatting()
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
