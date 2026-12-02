package com.aether.minions.gui;

import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.paper.MessageBundle;
import com.aether.gui.menu.MenuIconSpec;
import com.aether.gui.menu.MenuRegistry;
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
    void allThirteenMenusValidateZeroWarningsAndCompleteBilingualLangKeys(@TempDir Path tempDir) {
        ResourceProvider cp = path -> getClass().getClassLoader().getResourceAsStream(path.startsWith("/") ? path.substring(1) : path);
        ConfigDiagnostics diag = new ConfigDiagnostics();
        PluginConfig cfg = new PluginConfig(PluginConfig.createConfigManager(), tempDir, cp, diag::addAll);
        assertFalse(diag.hasErrors(), () -> "Config errors: " + diag.formatAll());

        MenuRegistry reg = new MenuRegistry();
        SparrowMenuEngine.registerForValidation(reg);
        Set<String> knownIds = cfg.menus().keySet();
        MessageBundle bundle = cfg.messages();

        int langCount = 0;
        for (MenuSpec spec : cfg.menus().values()) {
            List<String> warnings = reg.validateMenuSpec(spec, knownIds);
            assertTrue(warnings.isEmpty(), () -> "Validation warnings in " + spec.id() + ": " + warnings);

            List<String> texts = new ArrayList<>(spec.titles());
            spec.icons().values().forEach(icon -> collectTexts(icon, texts));
            for (String text : texts) {
                Matcher m = LANG_TOKEN.matcher(text);
                while (m.find()) {
                    String key = m.group(1).trim();
                    assertTrue(bundle.hasKey(Locale.SIMPLIFIED_CHINESE, key), "Missing zh_CN key '" + key + "' in menu " + spec.id());
                    assertTrue(bundle.hasKey(Locale.US, key), "Missing en_US key '" + key + "' in menu " + spec.id());
                    langCount++;
                }
            }
        }
        assertTrue(langCount >= 60, "Expected at least 60 <lang:...> refs across all 13 menus, got " + langCount);
    }

    private static void collectTexts(MenuIconSpec icon, List<String> out) {
        if (icon.display() != null) {
            if (icon.display().name() != null) out.add(icon.display().name());
            out.addAll(icon.display().lore());
        }
        icon.actions().values().forEach(out::addAll);
        icon.subIcons().forEach(sub -> collectTexts(sub, out));
    }
}
