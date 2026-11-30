package com.aether.minions.config;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Header;
import com.aether.config.annotation.Version;
import org.bukkit.Material;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Built-in item unit valuation table ({@code worth.yml}).
 */
@Header({
    "AetherMinions 内置物品收购价格表（单位：金币/个）",
    "同时支持外部插件通过 AetherMinionsAPI 注册自定义 PriceValuationProvider 扩展"
})
@Version(value = 1, key = "worth-version", autoBackup = true)
public record WorthConfig(
    @Comment("是否启用内置价格表")
    boolean enabled,
    @Comment("物品材质名 -> 单价")
    Map<String, Double> prices
) {

    public static final WorthConfig DEFAULT = createDefault();

    public WorthConfig {
        if (prices == null) {
            prices = DEFAULT.prices();
        }
    }

    public Map<Material, Double> compilePriceMap() {
        Map<Material, Double> map = new EnumMap<>(Material.class);
        if (!enabled) {
            return map;
        }
        for (Map.Entry<String, Double> entry : prices.entrySet()) {
            Material mat = Material.matchMaterial(entry.getKey().trim());
            if (mat != null && entry.getValue() != null && entry.getValue() > 0.0) {
                map.put(mat, entry.getValue());
            }
        }
        return map;
    }

    private static WorthConfig createDefault() {
        Map<String, Double> p = new LinkedHashMap<>();
        p.put("COBBLESTONE", 0.5);
        p.put("STONE", 1.0);
        p.put("COAL", 2.0);
        p.put("RAW_IRON", 4.0);
        p.put("IRON_INGOT", 5.0);
        p.put("RAW_COPPER", 2.5);
        p.put("COPPER_INGOT", 3.5);
        p.put("RAW_GOLD", 8.0);
        p.put("GOLD_INGOT", 10.0);
        p.put("REDSTONE", 2.0);
        p.put("LAPIS_LAZULI", 3.0);
        p.put("DIAMOND", 45.0);
        p.put("EMERALD", 50.0);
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
        p.put("CARROT", 1.8);
        p.put("POTATO", 1.8);
        p.put("BEETROOT", 2.2);
        p.put("NETHER_WART", 4.0);
        p.put("MELON_SLICE", 1.5);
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
        return new WorthConfig(true, p);
    }
}
