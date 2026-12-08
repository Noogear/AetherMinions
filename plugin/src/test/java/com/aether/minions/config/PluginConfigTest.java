package com.aether.minions.config;

import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.paper.MessageBundle;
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

        assertEquals(11, config.jobs().size(), "Should load all 11 built-in concrete jobs (excluding _base)");
        assertNull(config.job("_base"), "Abstract _base template must not be registered as a concrete job");
        assertEquals(6, config.menus().size(), "Should load all 6 v2 menu layouts (confirm moved to dialogs/confirm.yml)");

        JobSpec miner = config.job("miner");
        assertNotNull(miner);
        assertEquals(EntityModelType.ARMOR_STAND, miner.modelType());
        assertTrue(miner.levelConfig(4).autoSmelt());
        assertFalse(miner.isTargetAllowed("BEDROCK"));
        assertTrue(miner.isTargetAllowed("DIAMOND_ORE"));
        assertInstanceOf(JobBehaviorSpec.MinerBehavior.class, miner.behavior());
        assertEquals("LINE", ((JobBehaviorSpec.MinerBehavior) miner.behavior()).scanMode());
        // Verify level-based appearance evolution stages
        assertFalse(miner.levelConfig(1).appearance().evolvedAtThisLevel());
        assertTrue(miner.levelConfig(4).appearance().evolvedAtThisLevel());
        assertTrue(miner.levelConfig(7).appearance().evolvedAtThisLevel());
        assertTrue(miner.levelConfig(7).appearance().model().scale() > miner.levelConfig(1).appearance().model().scale());

        JobSpec slayer = config.job("slayer");
        assertNotNull(slayer);
        assertEquals(EntityModelType.ARMOR_STAND, slayer.modelType());
        assertInstanceOf(JobBehaviorSpec.SlayerBehavior.class, slayer.behavior());
        assertEquals(24.0, ((JobBehaviorSpec.SlayerBehavior) slayer.behavior()).damage());

        JobSpec seller = config.job("seller");
        assertNotNull(seller);
        assertEquals(EntityModelType.ARMOR_STAND, seller.modelType());
        assertTrue(seller.levelConfig(1).autoSell());

        JobSpec healer = config.job("healer");
        assertNotNull(healer);
        assertEquals(EntityModelType.ARMOR_STAND, healer.modelType());
        assertInstanceOf(JobBehaviorSpec.HealerBehavior.class, healer.behavior());
        assertEquals(1, ((JobBehaviorSpec.HealerBehavior) healer.behavior()).effects().size());
        assertEquals("REGENERATION", ((JobBehaviorSpec.HealerBehavior) healer.behavior()).effects().getFirst().potionEffect());

        JobSpec fisher = config.job("fisher");
        assertNotNull(fisher);
        assertInstanceOf(JobBehaviorSpec.FisherBehavior.class, fisher.behavior());
        assertFalse(((JobBehaviorSpec.FisherBehavior) fisher.behavior()).loot().isEmpty());

        JobSpec lumberjack = config.job("lumberjack");
        assertNotNull(lumberjack);
        assertInstanceOf(JobBehaviorSpec.LumberjackBehavior.class, lumberjack.behavior());
        assertEquals(2, ((JobBehaviorSpec.LumberjackBehavior) lumberjack.behavior()).leafExtraRange());

        JobSpec feeder = config.job("feeder");
        assertNotNull(feeder);
        assertInstanceOf(JobBehaviorSpec.FeederBehavior.class, feeder.behavior());
        assertFalse(((JobBehaviorSpec.FeederBehavior) feeder.behavior()).feedOtherFeeders());

        // Verify settings/economy.yml & settings/cosmetics.yml unified v2 catalogs
        assertEquals(Material.IRON_INGOT, config.smeltMap().get(Material.RAW_IRON));
        assertTrue(config.worthMap().getOrDefault(Material.DIAMOND, 0.0) > 0.0);
        assertFalse(config.economy().foods().isEmpty());
        assertTrue(config.skins().containsKey("owner-mirror"));
        assertEquals(EntityModelType.PLAYER, config.skins().get("owner-mirror").modelType());
        assertTrue(config.skins().containsKey("aether-drone"));
        assertEquals(EntityModelType.ITEM_DISPLAY, config.skins().get("aether-drone").modelType());

        MainConfig main = config.main();
        assertEquals(5, main.gameplay().confirm().timeoutSeconds());
        assertEquals(0.0, main.gameplay().confirm().highCostThreshold());
        assertTrue(main.gameplay().smartHandInteract());
        assertFalse(main.featurePermissions().enforce());
        assertNotNull(classpathProvider.open("dialogs/confirm.yml"), "Bundled dialogs/confirm.yml must exist");
        assertEquals(MainConfig.OverflowPolicy.PAUSE, main.gameplay().overflowPolicy());
        assertTrue(main.gameplay().refillHungerOnUpgrade());
        assertTrue(main.gameplay().autoUnlinkInvalidChest());
        assertEquals(MainConfig.ClickAction.QUICK_COLLECT_ALL, main.gameplay().clickActions().sneakRightClick());
        assertTrue(main.gameplay().visuals().targetLookTracking());
        assertTrue(main.hologram().style().fullBright());
        assertTrue(main.hologram().style().alertIconEnabled());
        assertTrue(main.performance().enableDormancy());

        for (Map.Entry<String, com.aether.gui.menu.MenuSpec> e : config.menus().entrySet()) {
            for (List<String> layoutRows : e.getValue().layouts().values()) {
                assertTrue(layoutRows.size() >= 3, "Menu " + e.getKey() + " too small");
                for (String row : layoutRows) {
                    assertEquals(9, row.length(), "Menu " + e.getKey() + " row length must be 9: " + row);
                }
            }
        }

        // Verify hot reload also produces zero errors and bumps revision
        long revBefore = config.revision();
        ConfigDiagnostics reloadDiag = config.reload();
        assertFalse(reloadDiag.hasErrors(), () -> "Reload errors:\n" + reloadDiag.formatAll());
        assertFalse(reloadDiag.hasWarnings(), () -> "Unexpected reload warnings:\n" + reloadDiag.formatAll());
        assertEquals(revBefore + 1, config.revision());

        // Check unified {key} placeholder rendering
        String rendered = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
            .serialize(config.messages().message(
                "upgrade.upgraded",
                MessageBundle.unparsed("level", "3")
            ));
        assertTrue(rendered.contains("Lv.3"), () -> "Rendered message unexpected: " + rendered);
    }

    @Test
    void compiledDefaultsAndFeaturePermissionsRemainValid() {
        ConfigDiagnostics diag = new ConfigDiagnostics();
        new MainConfig(null, null, null, null, null, null, null, null, null, null, null, null, null, null, null).validate(diag);
        assertFalse(diag.hasErrors());
        assertFalse(diag.hasWarnings());

        assertNotNull(MainConfig.GameplaySettings.DEFAULT.advanced());
        assertNotNull(MainConfig.GameplaySettings.DEFAULT.clickActions());
        assertNotNull(MainConfig.GameplaySettings.DEFAULT.visuals());
        assertTrue(MainConfig.HologramSettings.DEFAULT.style().fullBright());

        // Verify feature-permissions enforce toggle
        var mockPlayer = org.mockito.Mockito.mock(org.bukkit.entity.Player.class);
        org.mockito.Mockito.when(mockPlayer.hasPermission(org.mockito.ArgumentMatchers.anyString())).thenReturn(false);
        assertTrue(MainConfig.FeaturePermissionsSettings.DEFAULT.hasFeature(mockPlayer, "aetherminions.feature.batch-feed"));
        var enforced = new MainConfig.FeaturePermissionsSettings(
            true,
            "aetherminions.feature.smart-hand",
            "aetherminions.feature.quick-collect",
            "aetherminions.feature.quick-sell",
            "aetherminions.feature.batch-feed",
            "aetherminions.feature.batch-exp",
            "aetherminions.feature.batch-toggle",
            "aetherminions.feature.remote-manage"
        );
        assertFalse(enforced.hasFeature(mockPlayer, enforced.batchFeed()));
        org.mockito.Mockito.when(mockPlayer.hasPermission("aetherminions.feature.batch-feed")).thenReturn(true);
        assertTrue(enforced.hasFeature(mockPlayer, enforced.batchFeed()));
    }

    @Test
    void cosmeticsUpgradesAndTypedBehaviorsParseCleanly(@TempDir Path tempDir) {
        ResourceProvider cp = path -> getClass().getClassLoader().getResourceAsStream(path.startsWith("/") ? path.substring(1) : path);
        ConfigDiagnostics diag = new ConfigDiagnostics();
        PluginConfig config = new PluginConfig(PluginConfig.createConfigManager(), tempDir, cp, diag::addAll);
        assertFalse(diag.hasErrors(), () -> diag.formatAll());
        assertFalse(diag.hasWarnings(), () -> diag.formatAll());

        assertEquals(12, config.cosmetics().orderedParticles().size());
        assertNotNull(config.cosmetics().sounds().get("particle-changed"));
        assertNotNull(config.cosmetics().sounds().get("particle-preview"));
        assertNotNull(config.cosmetics().sounds().get("level-evolve"));
        assertNotNull(config.cosmetics().sounds().get("smart-feed"));
        assertNotNull(config.cosmetics().sounds().get("batch-action"));
        assertNotNull(config.compiledAnimation("swing"));
        assertNotNull(config.compiledAnimation("mech_pulse"));
        assertEquals("FIXED", config.main().hologram().style().alertIconTransform());
        assertFalse(config.job("miner").allowsIdleHeadLook());
        assertTrue(config.job("farmer").allowsIdleHeadLook());
        assertEquals(3, ((JobBehaviorSpec.FarmerBehavior) config.job("farmer").behavior()).tallCropMaxHeight());
        assertEquals(12, ((JobBehaviorSpec.SpawnerBehavior) config.job("spawner").behavior()).maxNearbyMobs());

        var cm = PluginConfig.createConfigManager();
        var jobDiag = new ConfigDiagnostics();
        var sec = cm.parseSection("custom-healer.yml", new java.io.StringReader("""
            strategy: healer
            translated-name: "治疗者"
            hunger-cost: 2
            model:
              type: ARMOR_STAND
              idle-head-look: false
            behavior:
              offline-sample-material: DIAMOND
              min-range: 4.0
              base-amount: 4.0
              level-step: 2.0
              food-restore: 4
              effects:
                - effect: "REGENERATION"
                  min-level: 2
                  duration-ticks: 160
                  amplifier: 1
            levels:
              "1":
                action-ticks: 40
            """), jobDiag);
        JobSpec parsed = JobSpec.parse("custom_healer", sec, MainConfig.BalanceSettings.DEFAULT);
        assertNotNull(parsed);
        assertFalse(jobDiag.hasWarnings(), () -> jobDiag.formatAll());
        assertFalse(parsed.allowsIdleHeadLook());
        assertEquals(2, parsed.resolveHungerCost(1));
        assertInstanceOf(JobBehaviorSpec.HealerBehavior.class, parsed.behavior());
        var hb = (JobBehaviorSpec.HealerBehavior) parsed.behavior();
        assertEquals("DIAMOND", hb.offlineSampleMaterial());
        assertEquals(4.0, hb.minRange());
        assertEquals(4, hb.foodRestore());
        assertEquals(1, hb.effects().size());
        assertEquals("REGENERATION", hb.effects().getFirst().potionEffect());
    }
}
