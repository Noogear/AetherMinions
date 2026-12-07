package com.aether.minions.config;

import com.aether.config.annotation.Comment;
import com.aether.config.annotation.Default;
import com.aether.config.annotation.Header;
import com.aether.config.annotation.Range;
import com.aether.config.annotation.Version;
import com.aether.item.GuiItemSpec;
import com.aether.math.FormulaSpec;
import org.bukkit.Material;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Declarative v2 schema for {@code settings/upgrades.yml}:
 * composable multi-effect upgrade modules, timed fuels with configurable vanilla aliases,
 * formula-driven slot unlocking, and multi-stage compactor recipes.
 */
@Header({
    "AetherMinions 插件槽模块、燃料与压缩配方配置 (v2.0)",
    "支持任意组合模块效果（加速/扩范围/扩容量/省饥饿/自动压缩/自动熔炼/自动出售），无硬编码燃料 ID 限制",
    "可在模块的 vanilla-aliases 中自由绑定原版物品材质（如 COAL_BLOCK / LAVA_BUCKET）作为燃料替代品"
})
@Version(value = 2, key = "upgrades-version", autoBackup = true)
public record UpgradesConfig(
    @Comment("最大插件槽数量（支持 1 ~ 9，与 menus/loadout.yml 中模块槽位数配合）")
    @Default("4") @Range(min = 1, max = 9) int maxSlots,

    @Comment("按等级解锁槽位公式（可用变量：level = 工偶等级，max_slots = 最大槽位数）")
    FormulaSpec slotUnlockFormula,

    @Comment("燃料与加速模块叠乘后的间隔倍率下限保护（越小越快，如 0.25 表示最低缩减至 25% 间隔）")
    @Default("0.25") @Range(min = 0.05, max = 1.0) double minSpeedMultiplier,

    @Comment("作业间隔倍率上限保护（>1.0 表示减速）")
    @Default("2.0") @Range(min = 1.0, max = 5.0) double maxSpeedMultiplier,

    @Comment("范围扩张模块累计可增加的额外半径上限（范围 0 ~ 32）")
    @Default("3") @Range(min = 0, max = 32) int maxExtraRange,

    @Comment("存储容量倍率累计上限（如 4.0 表示最多扩充至原容量 4 倍）")
    @Default("4.0") @Range(min = 1.0, max = 20.0) double maxStorageMultiplier,

    @Comment("模块与燃料定义表（键名即模块 ID，可通过 /aminion giveupgrade <玩家> <ID> 发放）")
    Map<String, ModuleEntry> modules,

    @Comment("压缩机配方表（输入材质 -> 输出材质与所需原料数量，支持多阶连续压缩）")
    Map<String, CompactionEntry> compactorRecipes
) {

    public static final FormulaSpec DEFAULT_SLOT_FORMULA = FormulaSpec.compile("min(max_slots, level)", "max_slots", "level");

    public record ModuleEffects(
        @Comment("作业间隔倍率（< 1.0 加速，如 0.85 表示加快 15%；1.0 不变）")
        @Default("1.0") double speedMultiplier,
        @Comment("额外增加的作业半径")
        @Default("0") int extraRange,
        @Comment("存储容量倍率（> 1.0 扩容，如 1.5 表示容量 +50%；1.0 不变）")
        @Default("1.0") double storageMultiplier,
        @Comment("饱食度消耗倍率（< 1.0 省饥饿，0.0 表示免消耗；1.0 不变）")
        @Default("1.0") double hungerCostMultiplier,
        @Comment("启用仓库自动压缩")
        @Default("false") boolean autoCompact,
        @Comment("无视等级启用自动熔炼")
        @Default("false") boolean autoSmelt,
        @Comment("无视等级启用自动出售")
        @Default("false") boolean autoSell
    ) {
        public static final ModuleEffects NONE = new ModuleEffects(1.0, 0, 1.0, 1.0, false, false, false);

        public ModuleEffects {
            if (!Double.isFinite(speedMultiplier) || speedMultiplier <= 0.0) speedMultiplier = 1.0;
            if (extraRange < 0) extraRange = 0;
            if (!Double.isFinite(storageMultiplier) || storageMultiplier <= 0.0) storageMultiplier = 1.0;
            if (!Double.isFinite(hungerCostMultiplier) || hungerCostMultiplier < 0.0) hungerCostMultiplier = 1.0;
        }
    }

    public record ModuleEntry(
        @Comment("模块物品外观（支持 material / item-model / custom-model-data / glow / ce: 等完整物品定义）")
        @Nullable GuiItemSpec item,
        @Comment("模块显示名称（支持 MiniMessage）")
        String displayName,
        @Comment("模块功能说明（支持 MiniMessage）")
        String description,
        @Comment("持续时长（秒）：0 = 常驻模块（可卸下返还），>0 = 消耗型限时燃料（到期消耗）")
        @Default("0") long durationSeconds,
        @Comment("可选原版物品材质别名（仅当 config.yml -> gameplay.allow-vanilla-fuels 为 true 时生效，如 [\"COAL_BLOCK\"]）")
        List<String> vanillaAliases,
        @Comment("模块生效属性集合（可自由叠加多项效果）")
        ModuleEffects effects
    ) {
        public ModuleEntry {
            displayName = (displayName == null || displayName.isBlank()) ? "Module" : displayName;
            description = description == null ? "" : description;
            durationSeconds = Math.max(0L, durationSeconds);
            vanillaAliases = vanillaAliases == null ? List.of() : List.copyOf(vanillaAliases);
            effects = effects != null ? effects : ModuleEffects.NONE;
            item = item != null ? item : GuiItemSpec.simple("NETHER_STAR");
        }

        public Material resolveIconMaterial() {
            return MinionCodecs.parseMaterial(item != null ? item.material() : null, Material.NETHER_STAR);
        }
    }

    public record CompactionEntry(
        @Comment("压缩后的成品原版材质名")
        String output,
        @Comment("合成 1 个成品所需原料数量（范围 2 ~ 64）")
        @Default("9") @Range(min = 2, max = 64) int inputPerOutput
    ) {
        public Material resolveOutput() {
            return MinionCodecs.parseMaterial(output, Material.AIR);
        }
    }

    public UpgradesConfig {
        maxSlots = Math.max(1, Math.min(9, maxSlots));
        if (slotUnlockFormula == null) slotUnlockFormula = DEFAULT_SLOT_FORMULA;
        if (!Double.isFinite(minSpeedMultiplier) || minSpeedMultiplier <= 0.0) minSpeedMultiplier = 0.25;
        if (!Double.isFinite(maxSpeedMultiplier) || maxSpeedMultiplier < minSpeedMultiplier) maxSpeedMultiplier = Math.max(2.0, minSpeedMultiplier);
        if (maxExtraRange < 0) maxExtraRange = 3;
        if (!Double.isFinite(maxStorageMultiplier) || maxStorageMultiplier < 1.0) maxStorageMultiplier = 4.0;
        modules = modules == null ? defaultModules() : Collections.unmodifiableMap(new LinkedHashMap<>(modules));
        compactorRecipes = compactorRecipes == null ? defaultCompactorRecipes() : Collections.unmodifiableMap(new LinkedHashMap<>(compactorRecipes));
    }

    public static UpgradesConfig defaults() {
        return new UpgradesConfig(
            4, DEFAULT_SLOT_FORMULA, 0.25, 2.0, 3, 4.0,
            defaultModules(), defaultCompactorRecipes()
        );
    }

    private static Map<String, ModuleEntry> defaultModules() {
        Map<String, ModuleEntry> map = new LinkedHashMap<>();
        map.put("compactor", new ModuleEntry(
            GuiItemSpec.simple("PISTON"),
            "<aqua>自动压缩核心",
            "<gray>将仓库中的原矿/作物按配方自动压缩为方块",
            0L, List.of(),
            new ModuleEffects(1.0, 0, 1.0, 1.0, true, false, false)
        ));
        map.put("auto_smelter", new ModuleEntry(
            GuiItemSpec.simple("BLAST_FURNACE"),
            "<gold>自动熔炼核心",
            "<gray>无视等级启用自动熔炼",
            0L, List.of(),
            new ModuleEffects(1.0, 0, 1.0, 1.0, false, true, false)
        ));
        map.put("auto_seller", new ModuleEntry(
            GuiItemSpec.simple("EMERALD_BLOCK"),
            "<green>自动出售核心",
            "<gray>无视等级启用自动出售并计入收益汇总",
            0L, List.of(),
            new ModuleEffects(1.0, 0, 1.0, 1.0, false, false, true)
        ));
        map.put("range_expander", new ModuleEntry(
            GuiItemSpec.simple("SPYGLASS"),
            "<yellow>范围扩张核心",
            "<gray>工偶作业半径额外 +1",
            0L, List.of(),
            new ModuleEffects(1.0, 1, 1.0, 1.0, false, false, false)
        ));
        map.put("storage_expander", new ModuleEntry(
            GuiItemSpec.simple("ENDER_CHEST"),
            "<light_purple>空间扩容核心",
            "<gray>工偶内部存储容量 +50%",
            0L, List.of(),
            new ModuleEffects(1.0, 0, 1.5, 1.0, false, false, false)
        ));
        map.put("fuel_coal", new ModuleEntry(
            GuiItemSpec.simple("COAL_BLOCK"),
            "<gray>高能煤块燃料",
            "<gray>消耗型燃料：作业速度 +15%，持续 1 小时",
            3600L, List.of("COAL_BLOCK"),
            new ModuleEffects(0.85, 0, 1.0, 1.0, false, false, false)
        ));
        map.put("fuel_lava", new ModuleEntry(
            GuiItemSpec.simple("LAVA_BUCKET"),
            "<gold>熔岩核心燃料",
            "<gray>消耗型燃料：作业速度 +25%，持续 12 小时",
            43200L, List.of("LAVA_BUCKET"),
            new ModuleEffects(0.75, 0, 1.0, 1.0, false, false, false)
        ));
        map.put("fuel_plasma", new ModuleEntry(
            GuiItemSpec.simple("NETHER_STAR"),
            "<gradient:#67e8f9:#c084fc>以太等离子燃料",
            "<gray>消耗型燃料：作业速度 +35% 且饱食消耗减半，持续 24 小时",
            86400L, List.of(),
            new ModuleEffects(0.65, 0, 1.0, 0.5, false, false, false)
        ));
        return Collections.unmodifiableMap(map);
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
        return Collections.unmodifiableMap(map);
    }
}
