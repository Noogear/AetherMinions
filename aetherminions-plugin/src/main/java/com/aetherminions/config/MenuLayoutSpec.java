package com.aetherminions.config;

import com.aether.config.view.ConfigSection;
import com.aetherminions.api.appearance.ItemTemplateSpec;
import org.bukkit.Material;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Declarative SparrowUI layout blueprint parsed from {@code menus/*.yml}.
 */
public final class MenuLayoutSpec {

    public record ButtonSpec(
        char symbol,
        String action,
        @Nullable ItemTemplateSpec item
    ) {
    }

    private final String id;
    private final String title;
    private final List<String> rows;
    private final Map<Character, ButtonSpec> buttons;
    private final @Nullable ItemTemplateSpec templateItem;
    private final @Nullable ItemTemplateSpec fillerItem;

    public MenuLayoutSpec(
        String id,
        String title,
        List<String> rows,
        Map<Character, ButtonSpec> buttons,
        @Nullable ItemTemplateSpec templateItem,
        @Nullable ItemTemplateSpec fillerItem
    ) {
        this.id = id;
        this.title = title;
        this.rows = List.copyOf(rows);
        this.buttons = Map.copyOf(buttons);
        this.templateItem = templateItem;
        this.fillerItem = fillerItem;
    }

    public String id() {
        return id;
    }

    public String title() {
        return title;
    }

    public String[] patternArray() {
        return rows.toArray(String[]::new);
    }

    public Map<Character, ButtonSpec> buttons() {
        return buttons;
    }

    public @Nullable ItemTemplateSpec templateItem() {
        return templateItem;
    }

    public @Nullable ItemTemplateSpec fillerItem() {
        return fillerItem;
    }

    public static @Nullable MenuLayoutSpec parse(String id, ConfigSection sec) {
        if (sec == null || sec.isEmpty()) {
            return null;
        }
        String title = sec.getString("title", id);
        List<String> rows = sec.getStringList("rows");
        if (rows.isEmpty()) {
            rows = List.of(
                "#########",
                "#.......#",
                "#.......#",
                "#########"
            );
        }
        ItemTemplateSpec template = sec.has("template-item")
            ? MinionCodecs.parseItemSection(sec.section("template-item"), Material.PAPER)
            : null;
        ItemTemplateSpec filler = sec.has("filler-item")
            ? MinionCodecs.parseItemSection(sec.section("filler-item"), Material.BLACK_STAINED_GLASS_PANE)
            : new ItemTemplateSpec(Material.GRAY_STAINED_GLASS_PANE, 0, null, Map.of(), " ", List.of(), null);

        Map<Character, ButtonSpec> buttons = new LinkedHashMap<>();
        ConfigSection btnSec = sec.section("buttons");
        for (String key : btnSec.keys()) {
            if (key.isEmpty()) {
                continue;
            }
            char sym = key.charAt(0);
            ConfigSection b = btnSec.section(key);
            String action = b.getString("action", "");
            ItemTemplateSpec item = MinionCodecs.parseItemSection(b, Material.STONE);
            buttons.put(sym, new ButtonSpec(sym, action, item));
        }
        return new MenuLayoutSpec(id, title, rows, buttons, template, filler);
    }
}
