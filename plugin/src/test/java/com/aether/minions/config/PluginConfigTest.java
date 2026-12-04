package com.aether.minions.config;

import com.aether.config.paper.MessageBundle;

import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.minions.api.model.EntityModelType;
import org.bukkit.Material;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PluginConfigTest {

    @Test
    void allChineseDefaultConfigsLoadCleanlyWithoutErrorsOrWarnings(@TempDir Path tempDir) {
        ResourceProvider classpathProvider = path -> {
            String normalized = path.startsWith("/") ? path.substring(1) : path;
            return PluginConfigTest.class.getClassLoader().getResourceAsStream(normalized);
        };

        ConfigDiagnostics diagnostics = new ConfigDiagnostics();
        PluginConfig config = new PluginConfig(
            PluginConfig.createConfigManager(),
            tempDir,
            classpathProvider,
            diagnostics::addAll
        );

        assertFalse(diagnostics.hasErrors(), () -> "Config load errors:\n" + diagnostics.formatAll());
        assertFalse(diagnostics.hasWarnings(), () -> "Unexpected config warnings:\n" + diagnostics.formatAll());

        assertEquals(11, config.jobs().size(), "Should load all 11 built-in jobs");
        assertEquals(14, config.menus().size(), "Should load all 14 menu layouts");

        JobSpec miner = config.job("miner");
        assertNotNull(miner);
        assertEquals(EntityModelType.ARMOR_STAND, miner.modelType());
        assertTrue(miner.levelConfig(4).autoSmelt());
        assertFalse(miner.isTargetAllowed("BEDROCK"));
        assertTrue(miner.isTargetAllowed("DIAMOND_ORE"));

        JobSpec slayer = config.job("slayer");
        assertNotNull(slayer);
        assertEquals(EntityModelType.PLAYER, slayer.modelType());
        assertEquals(24.0, slayer.extras().slayerDamage());

        JobSpec seller = config.job("seller");
        assertNotNull(seller);
        assertEquals(EntityModelType.PLAYER, seller.modelType());
        assertTrue(seller.levelConfig(1).autoSell());

        JobSpec fisher = config.job("fisher");
        assertNotNull(fisher);
        assertFalse(fisher.extras().fishLoot().isEmpty());

        assertEquals(Material.IRON_INGOT, config.smeltMap().get(Material.RAW_IRON));
        assertTrue(config.worthMap().getOrDefault(Material.DIAMOND, 0.0) > 0.0);
        assertTrue(config.skins().containsKey("owner-mirror"));
        assertEquals(EntityModelType.PLAYER, config.skins().get("owner-mirror").modelType());

        // Verify newly added gameplay, visual, hologram style, and job extra configuration fields
        MainConfig main = config.main();
        assertEquals(MainConfig.OverflowPolicy.PAUSE, main.gameplay().overflowPolicy());
        assertTrue(main.gameplay().refillHungerOnUpgrade());
        assertTrue(main.gameplay().autoUnlinkInvalidChest());
        assertEquals(MainConfig.ClickAction.QUICK_COLLECT_ALL, main.gameplay().clickActions().sneakRightClick());
        assertTrue(main.gameplay().visuals().targetLookTracking());
        assertTrue(main.hologram().style().fullBright());
        assertTrue(main.hologram().style().alertIconEnabled());
        assertEquals("LINE", miner.extras().minerScanMode());
        assertEquals(2, config.job("lumberjack").extras().leafExtraRange());
        assertFalse(config.job("feeder").extras().feederFeedOtherFeeders());

        for (Map.Entry<String, com.aether.gui.menu.MenuSpec> e : config.menus().entrySet()) {
            String[] rows = e.getValue().layout().toArray(String[]::new);
            assertTrue(rows.length >= 3, "Menu " + e.getKey() + " too small");
            for (String row : rows) {
                assertEquals(9, row.length(), "Menu " + e.getKey() + " row length must be 9: " + row);
            }
        }

        // Verify hot reload also produces zero errors and bumps revision
        long revBefore = config.revision();
        ConfigDiagnostics reloadDiag = config.reload();
        assertFalse(reloadDiag.hasErrors(), () -> "Reload errors:\n" + reloadDiag.formatAll());
        assertFalse(reloadDiag.hasWarnings(), () -> "Unexpected reload warnings:\n" + reloadDiag.formatAll());
        assertEquals(revBefore + 1, config.revision());

        // Check normalized {key} and <key> rendering
        String rendered = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
            .serialize(config.messages().message(
                "upgrade.upgraded",
                MessageBundle.unparsed("level", "3")
            ));
        assertTrue(rendered.contains("Lv.3"), () -> "Rendered message unexpected: " + rendered);
    }

    @Test
    void compiledDefaultsRemainValid() {
        ConfigDiagnostics diag = new ConfigDiagnostics();
        new MainConfig(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null).validate(diag);
        assertFalse(diag.hasErrors());
        assertFalse(diag.hasWarnings());

        assertNotNull(MainConfig.GameplaySettings.DEFAULT.advanced());
        assertNotNull(MainConfig.GameplaySettings.DEFAULT.clickActions());
        assertNotNull(MainConfig.GameplaySettings.DEFAULT.visuals());
        assertTrue(MainConfig.HologramSettings.DEFAULT.style().fullBright());
    }

    @Test
    void particlesSoundsUpgradesAndExtendedJobFieldsParseCleanly(@TempDir Path tempDir) {
        ResourceProvider cp = path -> getClass().getClassLoader().getResourceAsStream(path.startsWith("/") ? path.substring(1) : path);
        ConfigDiagnostics diag = new ConfigDiagnostics();
        PluginConfig config = new PluginConfig(PluginConfig.createConfigManager(), tempDir, cp, diag::addAll);
        assertFalse(diag.hasErrors(), () -> diag.formatAll());
        assertFalse(diag.hasWarnings(), () -> diag.formatAll());

        assertEquals(12, config.particles().orderedEntries().size());
        assertNotNull(config.sounds().sounds().get("particle-changed"));
        assertNotNull(config.sounds().sounds().get("tool-equipped"));
        assertEquals("FIXED", config.main().hologram().style().alertIconTransform());
        assertFalse(config.job("miner").allowsIdleHeadLook());
        assertTrue(config.job("farmer").allowsIdleHeadLook());
        assertEquals(3, config.job("farmer").extras().farmerTallCropMaxHeight());
        assertEquals(12, config.job("spawner").extras().spawnerMaxNearbyMobs());
        assertEquals(1, config.job("healer").extras().healerEffects().size());
        assertEquals("REGENERATION", config.job("healer").extras().healerEffects().getFirst().potionEffect());

        var cm = PluginConfig.createConfigManager();
        var jobDiag = new ConfigDiagnostics();
        var sec = cm.parseSection("custom-job.yml", new java.io.StringReader("""
            strategy: healer
            translated-name: "治疗者"
            allows-idle-head-look: false
            hunger-cost: 2
            extras:
              offline-sample-material: DIAMOND
              generator-loot:
                - material: "EMERALD_ORE"
                  weight: 50.0
                - material: "DIAMOND_ORE"
                  weight: 50.0
              generator-max-range: 6
              healer-min-range: 4.0
              healer-base-amount: 4.0
              healer-level-step: 2.0
              healer-food-restore: 4
              healer-effects:
                - effect: "REGENERATION"
                  min-level: 2
                  duration-ticks: 160
                  amplifier: 1
              spawner-max-nearby-mobs: 20
              spawner-max-range: 8
              spawner-mobs:
                - type: "SKELETON"
                  weight: 100.0
                  count: 2
              farmer-tall-crop-max-height: 5
              fisher-treasure-luck-factor: 0.08
            levels:
              "1":
                action-ticks: 40
            """), jobDiag);
        JobSpec parsed = JobSpec.parse("custom_healer", sec);
        assertNotNull(parsed);
        assertFalse(jobDiag.hasWarnings(), () -> jobDiag.formatAll());
        assertFalse(parsed.allowsIdleHeadLook());
        assertEquals(2, parsed.resolveHungerCost(1));
        assertEquals("DIAMOND", parsed.extras().offlineSampleMaterial());
        assertEquals(List.of(Material.EMERALD_ORE, Material.DIAMOND_ORE),
            parsed.extras().generatorLoot().stream().map(JobSpec.GeneratorLoot::material).toList());
        assertEquals(6, parsed.extras().generatorMaxRange());
        assertEquals(4.0, parsed.extras().healerMinRange());
        assertEquals(4, parsed.extras().healerFoodRestore());
        assertEquals(1, parsed.extras().healerEffects().size());
        assertEquals(20, parsed.extras().spawnerMaxNearbyMobs());
        assertEquals(List.of("SKELETON"),
            parsed.extras().spawnerMobs().stream().map(JobSpec.SpawnerMobSpec::entityType).toList());
        assertEquals(5, parsed.extras().farmerTallCropMaxHeight());
        assertEquals(0.08, parsed.extras().fisherTreasureLuckFactor());
    }
}
