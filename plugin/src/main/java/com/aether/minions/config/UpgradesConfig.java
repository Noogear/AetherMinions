package com.aether.minions.config;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Default;
import com.aether.config.annotation.Header;
import com.aether.config.annotation.Range;
import com.aether.config.annotation.Version;
import com.aether.math.FormulaSpec;
import com.aether.minions.job.UpgradeModuleService;
import org.bukkit.Material;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Declarative schema for {@code upgrades.yml}, allowing server owners to freely customize
 * plugin-slot upgrade modules, timed fuel tiers, slot unlock formula, and compactor recipes.
 */
@Header({
    "AetherMinions 插件槽模块与压缩配方配置",
    "可自由新增/调整燃料档位、模块图标/描述/加速倍率/解锁公式、以及压缩机 9合1 / 4合1 配方"
})
public record UpgradesConfig(
    @Comment("最大插件槽数量（支持 1 ~ 6）")
    @Default("3") @Range(min = 1, max = 6) int maxSlots,

    @Comment("按等级解锁槽位公式（可用变量 level, max_slots）")
    FormulaSpec slotUnlockFormula,

    @Comment("燃料最小动作间隔倍率（越小越快，下限保护）")
    @Default("0.25") @Range(min = 0.05, max = 1.0) double minFuelMultiplier,

    @Comment("燃料最大动作间隔倍率（上限保护）")
    @Default("2.0") @Range(min = 1.0, max = 5.0) double maxFuelMultiplier,

    @Comment("范围扩张模块累计额外半径上限")
    @Default("2") @Range(min = 1, max = 32) int maxExtraRange,

    @Comment("模块定义表（key 为模块 ID，支持 /aminion giveupgrade <玩家> <key>）")
    Map<String, ModuleEntry> modules,

    @Comment("压缩机配方表（输入原版材质 -> 输出材质与所需数量）")
    Map<String, CompactionEntry> compactorRecipes
) {

    public static final FormulaSpec DEFAULT_SLOT_FORMULA = FormulaSpec.compile("min(max_slots, level)", "max_slots", "level");

    public record ModuleEntry(
        String type,
        String icon,
        String displayName,
        String description,
        @Default("0") long durationSeconds,
        @Default("1.0") double speedMultiplier,
        @Default("0") int extraRange
    ) {
        public UpgradeModuleService.ModuleType resolveType() {
            if (type == null || type.isBlank()) {
                return UpgradeModuleService.ModuleType.FUEL;
            }
            try {
                return UpgradeModuleService.ModuleType.valueOf(type.trim().toUpperCase());
            } catch (IllegalArgumentException ignored) {
                return UpgradeModuleService.ModuleType.FUEL;
            }
        }

        public Material resolveIcon() {
            return MinionCodecs.parseMaterial(icon, Material.NETHER_STAR);
        }
    }

    public record CompactionEntry(
        String output,
        @Default("9") @Range(min = 2, max = 64) int inputPerOutput
    ) {
        public Material resolveOutput() {
            return MinionCodecs.parseMaterial(output, Material.AIR);
        }
    }

    public UpgradesConfig {
        if (maxSlots <= 0) maxSlots = 3;
        if (slotUnlockFormula == null) slotUnlockFormula = DEFAULT_SLOT_FORMULA;
        if (!Double.isFinite(minFuelMultiplier) || minFuelMultiplier <= 0.0) minFuelMultiplier = 0.25;
        if (!Double.isFinite(maxFuelMultiplier) || maxFuelMultiplier < minFuelMultiplier) maxFuelMultiplier = Math.max(2.0, minFuelMultiplier);
        if (maxExtraRange <= 0) maxExtraRange = 2;
        modules = modules == null ? defaultModules() : Map.copyOf(modules);
        compactorRecipes = compactorRecipes == null ? defaultCompactorRecipes() : Map.copyOf(compactorRecipes);
    }

    public UpgradesConfig(
        int maxSlots,
        Map<String, ModuleEntry> modules,
        Map<String, CompactionEntry> compactorRecipes
    ) {
        this(maxSlots, DEFAULT_SLOT_FORMULA, 0.25, 2.0, 2, modules, compactorRecipes);
    }

    public static UpgradesConfig defaults() {
        return new UpgradesConfig(3, DEFAULT_SLOT_FORMULA, 0.25, 2.0, 2, defaultModules(), defaultCompactorRecipes());
    }

    private static Map<String, ModuleEntry> defaultModules() {
        Map<String, ModuleEntry> map = new LinkedHashMap<>();
        map.put("compactor", new ModuleEntry("COMPACTOR", "PISTON", "自动压缩核心",
            "将仓库中的原矿/圆石/作物按配方自动压缩为方块", 0L, 1.0, 0));
        map.put("auto_smelter", new ModuleEntry("AUTO_SMELTER", "BLAST_FURNACE", "自动熔炼核心",
            "插入后无视等级启用自动熔炼", 0L, 1.0, 0));
        map.put("auto_seller", new ModuleEntry("AUTO_SELLER", "EMERALD_BLOCK", "自动出售核心",
            "插入后无视等级启用自动出售并计入收益汇总", 0L, 1.0, 0));
        map.put("range_expander", new ModuleEntry("RANGE_EXPANDER", "SPYGLASS", "范围扩张核心",
            "工偶作业半径额外 +1（安全上限内生效）", 0L, 1.0, 1));
        map.put("fuel_coal", new ModuleEntry("FUEL", "COAL_BLOCK", "高能煤块燃料",
            "消耗型燃料：作业速度 +15%，持续 1 小时", 3600L, 0.85, 0));
        map.put("fuel_lava", new ModuleEntry("FUEL", "LAVA_BUCKET", "熔岩核心燃料",
            "消耗型燃料：作业速度 +25%，持续 12 小时", 43200L, 0.75, 0));
        map.put("fuel_plasma", new ModuleEntry("FUEL", "NETHER_STAR", "以太等离子燃料",
            "消耗型燃料：作业速度 +35%，持续 24 小时", 86400L, 0.65, 0));
        return map;
    }

    private static Map<String, CompactionEntry> defaultCompactorRecipes() {
        Map<String, CompactionEntry> map = new LinkedHashMap<>();
        map.put("RAW_IRON", new CompactionEntry("RAW_IRON_BLOCK", 9));
        map.put("IRON_INGOT", new CompactionEntry("IRON_BLOCK", 9));
        map.put("RAW_GOLD", new CompactionEntry("RAW_GOLD_BLOCK", 9));
        map.put("GOLD_INGOT", new CompactionEntry("GOLD_BLOCK", 9));
        map.put("RAW_COPPER", new CompactionEntry("RAW_COPPER_BLOCK", 9));
        map.put("COPPER_INGOT", new CompactionEntry("COPPER_BLOCK", 9));
        map.put("COAL", new CompactionEntry("COAL_BLOCK", 9));
        map.put("DIAMOND", new CompactionEntry("DIAMOND_BLOCK", 9));
        map.put("EMERALD", new CompactionEntry("EMERALD_BLOCK", 9));
        map.put("REDSTONE", new CompactionEntry("REDSTONE_BLOCK", 9));
        map.put("LAPIS_LAZULI", new CompactionEntry("LAPIS_BLOCK", 9));
        map.put("WHEAT", new CompactionEntry("HAY_BLOCK", 9));
        map.put("MELON_SLICE", new CompactionEntry("MELON", 9));
        map.put("SLIME_BALL", new CompactionEntry("SLIME_BLOCK", 9));
        map.put("BONE_MEAL", new CompactionEntry("BONE_BLOCK", 9));
        map.put("DRIED_KELP", new CompactionEntry("DRIED_KELP_BLOCK", 9));
        map.put("SNOWBALL", new CompactionEntry("SNOW_BLOCK", 4));
        map.put("GLOWSTONE_DUST", new CompactionEntry("GLOWSTONE", 4));
        map.put("QUARTZ", new CompactionEntry("QUARTZ_BLOCK", 4));
        map.put("CLAY_BALL", new CompactionEntry("CLAY", 4));
        return map;
    }
}
