package com.aether.minions.gui;

import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.paper.MessageBundle;
import com.aether.gui.menu.MenuIconSpec;
import com.aether.gui.menu.MenuRegistry;
import com.aether.action.ReactionSpec;
import com.aether.gui.menu.MenuSpec;
import com.aether.minions.config.PluginConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class DeclarativeMinionMenusTest {

    private static final Pattern LANG_TOKEN = Pattern.compile("[<{]lang:([^}>]+)[}>]", Pattern.CASE_INSENSITIVE);

    @Test
    void allMenusValidateZeroWarningsAndCompleteBilingualLangKeys(@TempDir Path tempDir) {
        ResourceProvider cp = path -> getClass().getClassLoader().getResourceAsStream(path.startsWith("/") ? path.substring(1) : path);
        ConfigDiagnostics diag = new ConfigDiagnostics();
        PluginConfig cfg = new PluginConfig(PluginConfig.createConfigManager(), tempDir, cp, diag::addAll);
        assertFalse(diag.hasErrors(), () -> "Config errors: " + diag.formatAll());

        MenuRegistry reg = new MenuRegistry();
        SparrowMenuEngine.registerForValidation(reg);
        Set<String> knownIds = cfg.menus().keySet();
        MessageBundle bundle = cfg.messages();
        reg.bindMessages(bundle);

        int langCount = 0;
        for (MenuSpec spec : cfg.menus().values()) {
            List<String> warnings = reg.validateMenuSpec(spec, knownIds);
            assertTrue(warnings.isEmpty(), () -> "Validation warnings in " + spec.id() + ": " + warnings);

            List<String> texts = new ArrayList<>(spec.titles());
            spec.icons().values().forEach(icon -> collectTexts(icon, texts));
            collectActions(spec.openActions(), texts);
            collectActions(spec.closeActions(), texts);
            if (spec.dialog() != null) texts.add(spec.dialog().body());
            for (String text : texts) {
                assertFalse(text.contains("sound: minecraft:"), () -> "Menu " + spec.id() + " still uses hardcoded sound: " + text);
                Matcher m = LANG_TOKEN.matcher(text);
                while (m.find()) {
                    String key = m.group(1).trim();
                    assertTrue(bundle.hasKey(Locale.SIMPLIFIED_CHINESE, key), "Missing zh_CN key '" + key + "' in menu " + spec.id());
                    assertTrue(bundle.hasKey(Locale.US, key), "Missing en_US key '" + key + "' in menu " + spec.id());
                    langCount++;
                }
            }
        }
        assertEquals(Set.of("hub", "minion", "storage", "loadout", "customize", "manage"), knownIds);
        assertTrue(langCount >= 60, "Expected at least 60 <lang:...> refs across all 6 menus, got " + langCount);
        var dialogDir = tempDir.resolve("dialogs");
        try {
            java.nio.file.Files.createDirectories(dialogDir);
            try (var in = cp.open("dialogs/confirm.yml")) {
                assertNotNull(in, "Missing bundled dialogs/confirm.yml");
                java.nio.file.Files.copy(in, dialogDir.resolve("confirm.yml"));
            }
        } catch (java.io.IOException e) {
            fail("Failed to copy dialogs/confirm.yml", e);
        }
        var dialogReg = new com.aether.dialog.DialogRegistry(bundle);
        dialogReg.registerValidationStubs(List.of("menu:sound", "menu:confirm"));
        var dialogDiag = dialogReg.reload(dialogDir);
        assertFalse(dialogDiag.hasErrors(), () -> "Dialog errors: " + dialogDiag.formatAll());
        assertFalse(dialogDiag.hasWarnings(), () -> "Dialog warnings: " + dialogDiag.formatAll());
        assertNotNull(cfg.cosmetics().sounds().get("menu-open"));
        assertNotNull(cfg.cosmetics().sounds().get("menu-close"));
        for (String navKey : List.of("gui.back", "gui.close", "gui.prev-page", "gui.next-page")) {
            assertTrue(bundle.hasKey(Locale.SIMPLIFIED_CHINESE, navKey), "Missing zh_CN nav key: " + navKey);
            assertTrue(bundle.hasKey(Locale.US, navKey), "Missing en_US nav key: " + navKey);
        }
    }

    private static void collectTexts(MenuIconSpec icon, List<String> out) {
        if (icon.display() != null) {
            if (icon.display().name() != null) out.add(icon.display().name());
            out.addAll(icon.display().lore());
        }
        icon.actions().values().forEach(reactions -> collectActions(reactions, out));
        icon.subIcons().forEach(sub -> collectTexts(sub, out));
    }

    private static void collectActions(List<ReactionSpec> reactions, List<String> out) {
        for (ReactionSpec reaction : reactions) {
            switch (reaction) {
                case ReactionSpec.ActionLine line -> out.add(line.raw());
                case ReactionSpec.Targeted target -> collectActions(target.actions(), out);
                case ReactionSpec.WeightedRandom random ->
                        random.entries().forEach(entry -> collectActions(entry.actions(), out));
                case ReactionSpec.Conditional branch -> {
                    collectActions(branch.actions(), out);
                    collectActions(branch.deny(), out);
                }
            }
        }
    }
}
