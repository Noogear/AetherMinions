package com.aether.minions.config;

import com.aether.config.view.ConfigSection;
import com.aether.minions.api.appearance.ItemTemplateSpec;
import net.momirealms.sparrow.ui.pane.Structure;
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
        @Nullable ItemTemplateSpec item,
        @Nullable String permission,
        java.util.Set<String> visibleJobs,
        @Nullable String clickSound
    ) {
        public ButtonSpec(char symbol, String action, @Nullable ItemTemplateSpec item) {
            this(symbol, action, item, null, java.util.Set.of(), null);
        }

        public ButtonSpec {
            visibleJobs = visibleJobs == null ? java.util.Set.of() : java.util.Set.copyOf(visibleJobs);
        }

        public boolean isVisibleFor(org.bukkit.entity.Player viewer, @Nullable String jobId, @Nullable String strategyId) {
            if (permission != null && !permission.isBlank() && !viewer.hasPermission(permission)) {
                return false;
            }
            if (!visibleJobs.isEmpty()) {
                String j = jobId != null ? jobId.toLowerCase(java.util.Locale.ROOT) : "";
                String s = strategyId != null ? strategyId.toLowerCase(java.util.Locale.ROOT) : "";
                return visibleJobs.contains(j) || visibleJobs.contains(s);
            }
            return true;
        }
    }

    private final String id;
    private final String title;
    private final List<String> rows;
    private final Map<Character, ButtonSpec> buttons;
    private final @Nullable ItemTemplateSpec templateItem;
    private final @Nullable ItemTemplateSpec fillerItem;
    private final @Nullable com.aether.gui.menu.MenuSpec menuSpec;
    private final Structure structure;

    public MenuLayoutSpec(
        String id,
        String title,
        List<String> rows,
        Map<Character, ButtonSpec> buttons,
        @Nullable ItemTemplateSpec templateItem,
        @Nullable ItemTemplateSpec fillerItem,
        @Nullable com.aether.gui.menu.MenuSpec menuSpec
    ) {
        this.id = id;
        this.title = title;
        this.rows = List.copyOf(rows);
        this.buttons = Map.copyOf(buttons);
        this.templateItem = templateItem;
        this.fillerItem = fillerItem;
        this.menuSpec = menuSpec;
        this.structure = Structure.of(this.rows.toArray(String[]::new));
    }

    public String id() {
        return id;
    }

    public String title() {
        return title;
    }

    public Structure structure() {
        return structure;
    }

    public String[] patternArray() {
        return rows.toArray(String[]::new);
    }

    public static boolean isStrictlyStatic(@Nullable ItemTemplateSpec spec) {
        if (spec == null) return true;
        if (spec.skullSkin() != null && spec.skullSkin().getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT).contains("mirror")) return false;
        if (containsDynamic(spec.displayName())) return false;
        for (String line : spec.lore()) {
            if (containsDynamic(line)) return false;
        }
        return true;
    }

    private static boolean containsDynamic(@Nullable String s) {
        if (s == null || s.isEmpty()) return false;
        if (s.indexOf('{') >= 0) return true;
        int pct = s.indexOf('%');
        return pct >= 0 && s.indexOf('%', pct + 1) > pct;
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

    public @Nullable com.aether.gui.menu.MenuSpec menuSpec() {
        return menuSpec;
    }

    public long clickThrottleMs() {
        return menuSpec != null && menuSpec.minClickDelayMs() > 0 ? menuSpec.minClickDelayMs() : 100L;
    }

    public static @Nullable MenuLayoutSpec parse(String id, ConfigSection sec) {
        if (sec == null || sec.isEmpty()) {
            return null;
        }
        com.aether.gui.menu.MenuSpec base = com.aether.gui.menu.MenuParser.parse(id, sec);
        String title = base.primaryTitle().isBlank() ? id : base.primaryTitle();
        List<String> rows = base.layout().isEmpty()
            ? List.of("#########", "#.......#", "#.......#", "#########")
            : base.layout();

        ConfigSection iconsSec = sec.section("Icons");
        ItemTemplateSpec filler = new ItemTemplateSpec(Material.GRAY_STAINED_GLASS_PANE, 0, null, Map.of(), " ", List.of(), null);
        ItemTemplateSpec template = null;
        Map<Character, ButtonSpec> buttons = new LinkedHashMap<>();

        for (String key : iconsSec.keys()) {
            if (key.isEmpty()) {
                continue;
            }
            char sym = key.charAt(0);
            ConfigSection icon = iconsSec.section(key);
            ConfigSection display = icon.section("display");
            String action = "";
            String sound = null;
            if (icon.has("actions")) {
                ConfigSection actionsSec = icon.section("actions");
                for (String clickKey : actionsSec.keys()) {
                    for (String line : actionsSec.getStringList(clickKey)) {
                        if (line == null) continue;
                        String trimmed = line.trim();
                        String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
                        if (lower.startsWith("call:") && action.isEmpty()) {
                            action = trimmed.substring("call:".length()).trim();
                        } else if (lower.startsWith("open:") && action.isEmpty()) {
                            String targetMenu = trimmed.substring("open:".length()).trim().toLowerCase(java.util.Locale.ROOT);
                            action = switch (targetMenu) {
                                case "storage" -> "open_storage";
                                case "feed_food" -> "open_feed_food";
                                case "settings" -> "open_settings";
                                case "manage_users" -> "open_users";
                                case "skins" -> "open_skins";
                                case "particles" -> "open_particles";
                                case "upgrades" -> "open_upgrades";
                                case "minion" -> "open_minion";
                                default -> targetMenu;
                            };
                        } else if (lower.equals("page: prev") && action.isEmpty()) {
                            action = "prev_page";
                        } else if (lower.equals("page: next") && action.isEmpty()) {
                            action = "next_page";
                        } else if (lower.equals("back") && action.isEmpty()) {
                            action = "back";
                        } else if (lower.equals("close") && action.isEmpty()) {
                            action = "close";
                        } else if (lower.startsWith("sound:") && sound == null) {
                            sound = trimmed.substring("sound:".length()).trim();
                        }
                    }
                }
            }
            if (sym == '#' && action.isBlank()) {
                filler = MinionCodecs.parseItemSection(display, Material.GRAY_STAINED_GLASS_PANE);
                continue;
            }
            if (sym == '.') {
                template = MinionCodecs.parseItemSection(display, Material.PAPER);
                continue;
            }
            ItemTemplateSpec item = MinionCodecs.parseItemSection(display, Material.STONE);
            String perm = icon.getString("permission", "");
            if (perm != null && perm.isBlank()) perm = null;
            java.util.Set<String> visJobs = new java.util.HashSet<>();
            for (String j : icon.getStringList("visible-jobs")) {
                if (j != null && !j.isBlank()) {
                    visJobs.add(j.trim().toLowerCase(java.util.Locale.ROOT));
                }
            }
            buttons.put(sym, new ButtonSpec(sym, action, item, perm, visJobs, sound));
        }
        return new MenuLayoutSpec(id, title, rows, buttons, template, filler, base);
    }
}
