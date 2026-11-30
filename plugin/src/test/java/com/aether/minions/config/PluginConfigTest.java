package com.aether.minions.config;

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
        assertEquals(13, config.menus().size(), "Should load all 13 SparrowUI menu layouts");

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

        for (Map.Entry<String, MenuLayoutSpec> e : config.menus().entrySet()) {
            String[] rows = e.getValue().patternArray();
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
                "minion-upgraded",
                MessageService.unparsed("level", "3")
            ));
        assertTrue(rendered.contains("Lv.3"), () -> "Rendered message unexpected: " + rendered);
    }

    @Test
    void compiledDefaultsRemainValid() {
        ConfigDiagnostics diag = new ConfigDiagnostics();
        new MainConfig(null, null, null, null, null, null, null, null, null, null, null, null).validate(diag);
        assertFalse(diag.hasErrors());
        assertFalse(diag.hasWarnings());

        var legacyGameplay = new MainConfig.GameplaySettings(
            true, true, false, false, false, 3, 100.0, 48, 32, true, true, "#,##0.00", true, true
        );
        assertNotNull(legacyGameplay.advanced());
        assertNotNull(legacyGameplay.clickActions());
        assertNotNull(legacyGameplay.visuals());

        var legacyHolo = new MainConfig.HologramSettings(true, 40, 2.15, 220, "#40000000", List.of("line"));
        assertTrue(legacyHolo.style().fullBright());
    }
}
