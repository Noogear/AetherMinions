package com.aether.minions.config;

import com.aether.runtime.PaperMaterials;
import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Default;
import com.aether.config.annotation.Header;
import com.aether.config.annotation.Range;
import com.aether.config.annotation.Version;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.SourceSpan;
import com.aether.item.CustomItemRegistry;
import com.aether.item.LocalItemPriceTable;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import io.papermc.paper.datacomponent.DataComponentTypes;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Unified declarative economy & recipe configuration ({@code settings/economy.yml}):
 * local item valuation table ({@code worth}), smelting mappings ({@code smelt}),
 * and minion feed food table ({@code foods}).
 */
@Header({
    "AetherMinions 经济、熔炼与食物统一配置文件 (v2.0)",
    "1. worth: 本地物品收购单价表（支持原版材质与 ce:/ia:/nexo: 自定义物品键），优先级由 config.yml -> hooks.worth-priority 控制",
    "2. smelt: 自动熔炼与仓库一键熔炼的原料 -> 成品映射表",
    "3. foods: 工偶食物投喂表（支持材质、custom-model-float、item-model 及自定义物品 ID 匹配）"
})
@Version(value = 2, key = "economy-version", autoBackup = true)
public record EconomyConfig(
    @Comment("本地收购价格表（单位：金币/个）")
    WorthSection worth,
    @Comment("熔炼转化映射表（原料材质 -> 成品材质）")
    Map<String, String> smelt,
    @Comment("可喂食食物定义表（键名 -> 食物规则）")
    Map<String, FeedFoodSpec> foods
) {

    public record WorthSection(
        @Comment("是否启用本地收购价格表")
        @Default("true") boolean enabled,
        @Comment("物品材质名或自定义物品 ID（如 ce:ruby）-> 收购单价")
        Map<String, Double> prices
    ) {
        public static final WorthSection DEFAULT = new WorthSection(true, defaultWorthPrices());

        public WorthSection {
            if (prices == null) {
                prices = defaultWorthPrices();
            } else {
                prices = Collections.unmodifiableMap(new LinkedHashMap<>(prices));
            }
        }
    }

    public record FeedFoodSpec(
        @Comment("喂食单个该食物恢复的饱食度（范围 1~100000）")
        @Range(min = 1, max = 100000) int hungerRestore,
        @Comment("匹配的原版物品材质名（当使用 custom-item 时可留空）")
        @Default("") String material,
        @Comment("可选第三方自定义物品 ID（如 ce:golden_snack / ia:apple_pie，留空不启用）")
        @Nullable String customItem,
        @Comment("在 CustomModelData floats 列表中匹配数值（留空不限制）")
        @Nullable Float customModelFloat,
        @Comment("可选物品模型键 item-model（留空不限制）")
        @Nullable String itemModel,
        @Comment("展示名称（仅作配置说明）")
        @Default("") String name,
        @Comment("展示描述（仅作配置说明）")
        List<String> lore
    ) {
        public FeedFoodSpec {
            material = material == null ? "" : material.trim();
            name = name == null ? "" : name;
            lore = lore == null ? List.of() : List.copyOf(lore);
        }

        public @Nullable Material resolveMaterial() {
            return material.isBlank() ? null : PaperMaterials.find(material);
        }

        public boolean matches(@Nullable ItemStack item) {
            if (item == null || item.getType() == Material.AIR) {
                return false;
            }
            if (customItem != null && !customItem.isBlank()) {
                if (!CustomItemRegistry.matches(item, customItem.trim())) {
                    return false;
                }
            } else {
                Material expected = resolveMaterial();
                if (expected == null || item.getType() != expected) {
                    return false;
                }
            }
            if (itemModel != null && !itemModel.isBlank()) {
                var model = item.getData(DataComponentTypes.ITEM_MODEL);
                if (model == null || !itemModel.trim().equalsIgnoreCase(model.asString())) {
                    return false;
                }
            }
            if (customModelFloat != null) {
                var data = item.getData(DataComponentTypes.CUSTOM_MODEL_DATA);
                return data != null && data.floats().contains(customModelFloat);
            }
            return true;
        }
    }

    public record CompiledWorthTable(boolean enabled, LocalItemPriceTable prices) {
        public static final CompiledWorthTable EMPTY = new CompiledWorthTable(false, LocalItemPriceTable.EMPTY);

        public double priceOf(@Nullable ItemStack item) {
            return prices.unitPriceDouble(item);
        }
    }

    public static final EconomyConfig DEFAULT = new EconomyConfig(
        WorthSection.DEFAULT,
        defaultSmeltMap(),
        defaultFoods()
    );

    public EconomyConfig {
        if (worth == null) worth = WorthSection.DEFAULT;
        if (smelt == null) smelt = defaultSmeltMap();
        else smelt = Collections.unmodifiableMap(new LinkedHashMap<>(smelt));
        if (foods == null) foods = defaultFoods();
        else foods = Collections.unmodifiableMap(new LinkedHashMap<>(foods));
    }

    public CompiledWorthTable compileWorthTable(@Nullable ConfigDiagnostics diagnostics) {
        return worth.enabled() ? new CompiledWorthTable(true,
                LocalItemPriceTable.compileDoubles(worth.prices(), diagnostics, "settings/economy.yml"))
                : CompiledWorthTable.EMPTY;
    }

    public Map<Material, Material> compileSmeltMap(@Nullable ConfigDiagnostics diagnostics) {
        Map<Material, Material> map = new EnumMap<>(Material.class);
        for (Map.Entry<String, String> entry : smelt.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) continue;
            Material src = PaperMaterials.find(entry.getKey().trim());
            Material dst = PaperMaterials.find(entry.getValue().trim());
            if (src == null || dst == null) {
                if (diagnostics != null) {
                    diagnostics.warn(
                        DiagnosticCategory.VALIDATION,
                        SourceSpan.ofSource("settings/economy.yml"),
                        "smelt." + entry.getKey(),
                        "无法解析熔炼映射: " + entry.getKey() + " -> " + entry.getValue()
                    );
                }
                continue;
            }
            map.put(src, dst);
        }
        return Collections.unmodifiableMap(map);
    }

    private static Map<String, Double> defaultWorthPrices() {
        Map<String, Double> p = new LinkedHashMap<>();
        p.put("COBBLESTONE", 0.5);
        p.put("STONE", 1.0);
        p.put("COAL", 2.0);
        p.put("COAL_BLOCK", 18.0);
        p.put("RAW_IRON", 4.0);
        p.put("IRON_INGOT", 5.0);
        p.put("IRON_BLOCK", 45.0);
        p.put("RAW_COPPER", 2.5);
        p.put("COPPER_INGOT", 3.5);
        p.put("COPPER_BLOCK", 31.5);
        p.put("RAW_GOLD", 8.0);
        p.put("GOLD_INGOT", 10.0);
        p.put("GOLD_BLOCK", 90.0);
        p.put("REDSTONE", 2.0);
        p.put("REDSTONE_BLOCK", 18.0);
        p.put("LAPIS_LAZULI", 3.0);
        p.put("LAPIS_BLOCK", 27.0);
        p.put("DIAMOND", 45.0);
        p.put("DIAMOND_BLOCK", 405.0);
        p.put("EMERALD", 50.0);
        p.put("EMERALD_BLOCK", 450.0);
        p.put("NETHERITE_SCRAP", 120.0);
        p.put("NETHERITE_INGOT", 520.0);
        p.put("OAK_LOG", 2.0);
        p.put("BIRCH_LOG", 2.0);
        p.put("SPRUCE_LOG", 2.0);
        p.put("JUNGLE_LOG", 2.5);
        p.put("ACACIA_LOG", 2.5);
        p.put("DARK_OAK_LOG", 2.5);
        p.put("CHERRY_LOG", 3.0);
        p.put("WHEAT", 2.0);
        p.put("HAY_BLOCK", 18.0);
        p.put("CARROT", 1.8);
        p.put("POTATO", 1.8);
        p.put("BEETROOT", 2.2);
        p.put("NETHER_WART", 4.0);
        p.put("MELON_SLICE", 1.5);
        p.put("MELON", 13.5);
        p.put("PUMPKIN", 4.0);
        p.put("SUGAR_CANE", 2.0);
        p.put("COD", 4.0);
        p.put("SALMON", 6.0);
        p.put("TROPICAL_FISH", 12.0);
        p.put("PUFFERFISH", 10.0);
        p.put("ROTTEN_FLESH", 1.5);
        p.put("BONE", 2.5);
        p.put("STRING", 2.0);
        p.put("GUNPOWDER", 4.0);
        p.put("ENDER_PEARL", 12.0);
        p.put("BLAZE_ROD", 15.0);
        return Collections.unmodifiableMap(p);
    }

    private static Map<String, String> defaultSmeltMap() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("IRON_ORE", "IRON_INGOT");
        map.put("DEEPSLATE_IRON_ORE", "IRON_INGOT");
        map.put("RAW_IRON", "IRON_INGOT");
        map.put("GOLD_ORE", "GOLD_INGOT");
        map.put("DEEPSLATE_GOLD_ORE", "GOLD_INGOT");
        map.put("RAW_GOLD", "GOLD_INGOT");
        map.put("COPPER_ORE", "COPPER_INGOT");
        map.put("DEEPSLATE_COPPER_ORE", "COPPER_INGOT");
        map.put("RAW_COPPER", "COPPER_INGOT");
        map.put("COBBLESTONE", "STONE");
        map.put("SAND", "GLASS");
        map.put("NETHERRACK", "NETHER_BRICK");
        map.put("ANCIENT_DEBRIS", "NETHERITE_SCRAP");
        map.put("CLAY_BALL", "BRICK");
        map.put("OAK_LOG", "CHARCOAL");
        map.put("BIRCH_LOG", "CHARCOAL");
        map.put("SPRUCE_LOG", "CHARCOAL");
        return Collections.unmodifiableMap(map);
    }

    private static Map<String, FeedFoodSpec> defaultFoods() {
        Map<String, FeedFoodSpec> map = new LinkedHashMap<>();
        map.put("apple", new FeedFoodSpec(10, "APPLE", null, null, null, "<red>红苹果", List.of("<gray>为工偶恢复 <green>+10</green> 饱食度")));
        map.put("bread", new FeedFoodSpec(20, "BREAD", null, null, null, "<yellow>小麦面包", List.of("<gray>为工偶恢复 <green>+20</green> 饱食度")));
        map.put("golden-apple", new FeedFoodSpec(50, "GOLDEN_APPLE", null, null, null, "<gold>能量金苹果", List.of("<gray>为工偶恢复 <green>+50</green> 饱食度")));
        return Collections.unmodifiableMap(map);
    }
}
