package com.aetherminions.job;

import com.aetherminions.api.model.MinionSnapshot;
import com.aetherminions.api.model.MinionStorageEntry;
import com.aetherminions.api.model.MinionUpgradeEntry;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Built-in Paper-native upgrade module & fuel catalog for minion plugin slots.
 * Supports 5 module families: COMPACTOR, AUTO_SMELTER, AUTO_SELLER, FUEL (coal/lava/plasma),
 * and RANGE_EXPANDER, identified via PDC tag or vanilla fuel fallback.
 */
public final class UpgradeModuleService {

    public static final NamespacedKey MODULE_KEY = new NamespacedKey("aetherminions", "upgrade_module");
    public static final int MAX_SLOTS = 3;

    public enum ModuleType {
        COMPACTOR,
        AUTO_SMELTER,
        AUTO_SELLER,
        FUEL,
        RANGE_EXPANDER
    }

    public record ModuleSpec(
        String id,
        ModuleType type,
        Material icon,
        String displayName,
        String description,
        long durationMillis,
        double speedMultiplier,
        int extraRange
    ) {
        public boolean isTimed() {
            return durationMillis > 0L;
        }
    }

    private static final Map<String, ModuleSpec> MODULES = new LinkedHashMap<>();
    private static final Map<Material, CompactionRule> COMPACTION_RULES = new EnumMap<>(Material.class);

    public record CompactionRule(Material output, int inputPerOutput) {
    }

    static {
        register(new ModuleSpec("compactor", ModuleType.COMPACTOR, Material.PISTON,
            "自动压缩核心", "将仓库中 9 个原矿/圆石/农作物自动压缩为方块", 0L, 1.0, 0));
        register(new ModuleSpec("auto_smelter", ModuleType.AUTO_SMELTER, Material.BLAST_FURNACE,
            "自动熔炼核心", "插入后无视等级启用自动熔炼", 0L, 1.0, 0));
        register(new ModuleSpec("auto_seller", ModuleType.AUTO_SELLER, Material.EMERALD_BLOCK,
            "自动出售核心", "插入后无视等级启用自动出售并计入收益汇总", 0L, 1.0, 0));
        register(new ModuleSpec("range_expander", ModuleType.RANGE_EXPANDER, Material.SPYGLASS,
            "范围扩张核心", "工偶作业半径额外 +1（安全上限内生效）", 0L, 1.0, 1));
        register(new ModuleSpec("fuel_coal", ModuleType.FUEL, Material.COAL_BLOCK,
            "高能煤块燃料", "消耗型燃料：作业速度 +15%，持续 1 小时", 3_600_000L, 0.85, 0));
        register(new ModuleSpec("fuel_lava", ModuleType.FUEL, Material.LAVA_BUCKET,
            "熔岩核心燃料", "消耗型燃料：作业速度 +25%，持续 12 小时", 43_200_000L, 0.75, 0));
        register(new ModuleSpec("fuel_plasma", ModuleType.FUEL, Material.NETHER_STAR,
            "以太等离子燃料", "消耗型燃料：作业速度 +35%，持续 24 小时", 86_400_000L, 0.65, 0));

        COMPACTION_RULES.put(Material.RAW_IRON, new CompactionRule(Material.RAW_IRON_BLOCK, 9));
        COMPACTION_RULES.put(Material.IRON_INGOT, new CompactionRule(Material.IRON_BLOCK, 9));
        COMPACTION_RULES.put(Material.RAW_GOLD, new CompactionRule(Material.RAW_GOLD_BLOCK, 9));
        COMPACTION_RULES.put(Material.GOLD_INGOT, new CompactionRule(Material.GOLD_BLOCK, 9));
        COMPACTION_RULES.put(Material.RAW_COPPER, new CompactionRule(Material.RAW_COPPER_BLOCK, 9));
        COMPACTION_RULES.put(Material.COPPER_INGOT, new CompactionRule(Material.COPPER_BLOCK, 9));
        COMPACTION_RULES.put(Material.COAL, new CompactionRule(Material.COAL_BLOCK, 9));
        COMPACTION_RULES.put(Material.DIAMOND, new CompactionRule(Material.DIAMOND_BLOCK, 9));
        COMPACTION_RULES.put(Material.EMERALD, new CompactionRule(Material.EMERALD_BLOCK, 9));
        COMPACTION_RULES.put(Material.REDSTONE, new CompactionRule(Material.REDSTONE_BLOCK, 9));
        COMPACTION_RULES.put(Material.LAPIS_LAZULI, new CompactionRule(Material.LAPIS_BLOCK, 9));
        COMPACTION_RULES.put(Material.WHEAT, new CompactionRule(Material.HAY_BLOCK, 9));
        COMPACTION_RULES.put(Material.MELON_SLICE, new CompactionRule(Material.MELON, 9));
        COMPACTION_RULES.put(Material.SLIME_BALL, new CompactionRule(Material.SLIME_BLOCK, 9));
        COMPACTION_RULES.put(Material.BONE_MEAL, new CompactionRule(Material.BONE_BLOCK, 9));
        COMPACTION_RULES.put(Material.DRIED_KELP, new CompactionRule(Material.DRIED_KELP_BLOCK, 9));
        COMPACTION_RULES.put(Material.SNOWBALL, new CompactionRule(Material.SNOW_BLOCK, 4));
        COMPACTION_RULES.put(Material.GLOWSTONE_DUST, new CompactionRule(Material.GLOWSTONE, 4));
        COMPACTION_RULES.put(Material.QUARTZ, new CompactionRule(Material.QUARTZ_BLOCK, 4));
        COMPACTION_RULES.put(Material.CLAY_BALL, new CompactionRule(Material.CLAY, 4));
    }

    private UpgradeModuleService() {
    }

    private static void register(ModuleSpec spec) {
        MODULES.put(spec.id().toLowerCase(Locale.ROOT), spec);
    }

    public static Map<String, ModuleSpec> allModules() {
        return Map.copyOf(MODULES);
    }

    public static @Nullable ModuleSpec find(@Nullable String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        return MODULES.get(id.trim().toLowerCase(Locale.ROOT));
    }

    /** Unlocks 1 slot at Lv.1, 2 slots at Lv.2, and 3 slots at Lv.3+. */
    public static int unlockedSlotCount(int minionLevel) {
        return Math.max(1, Math.min(MAX_SLOTS, minionLevel));
    }

    /** Creates a Paper-native tagged module ItemStack for admin grant or shop rewards. */
    public static @Nullable ItemStack buildModuleItem(String moduleId, int amount) {
        ModuleSpec spec = find(moduleId);
        if (spec == null) {
            return null;
        }
        ItemStack stack = new ItemStack(spec.icon(), Math.max(1, Math.min(64, amount)));
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            meta.displayName(Component.text(spec.displayName(), NamedTextColor.AQUA)
                .decoration(TextDecoration.ITALIC, false));
            meta.lore(List.of(
                Component.text(spec.description(), NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false),
                Component.text("放入工偶插件槽即可生效", NamedTextColor.GREEN).decoration(TextDecoration.ITALIC, false)
            ));
            meta.getPersistentDataContainer().set(MODULE_KEY, PersistentDataType.STRING, spec.id());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** Resolves a ModuleSpec from a PDC-tagged item or supported vanilla fuel (COAL_BLOCK / LAVA_BUCKET). */
    public static @Nullable ModuleSpec resolveFromItem(@Nullable ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR || stack.getAmount() <= 0) {
            return null;
        }
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            String tagged = meta.getPersistentDataContainer().get(MODULE_KEY, PersistentDataType.STRING);
            if (tagged != null) {
                return find(tagged);
            }
        }
        // Vanilla fuel convenience fallback so players can also burn regular coal blocks / lava buckets
        return switch (stack.getType()) {
            case COAL_BLOCK -> find("fuel_coal");
            case LAVA_BUCKET -> find("fuel_lava");
            default -> null;
        };
    }

    public static int extraRange(MinionSnapshot snapshot) {
        if (snapshot == null || snapshot.upgrades().isEmpty()) {
            return 0;
        }
        long now = System.currentTimeMillis();
        int bonus = 0;
        for (MinionUpgradeEntry u : snapshot.upgrades()) {
            if (u.isExpired(now)) continue;
            ModuleSpec spec = find(u.moduleId());
            if (spec != null && spec.extraRange() > 0) {
                bonus += spec.extraRange();
            }
        }
        return Math.min(2, bonus);
    }

    /**
     * Compacts eligible entries in-place using standard 9->1 / 4->1 block recipes.
     * Returns the number of output compacted blocks produced.
     */
    public static int compactStorageInPlace(List<MinionStorageEntry> storage) {
        if (storage == null || storage.isEmpty()) {
            return 0;
        }
        int totalProduced = 0;
        List<ItemStack> newlyProduced = new ArrayList<>();
        for (int i = storage.size() - 1; i >= 0; i--) {
            MinionStorageEntry entry = storage.get(i);
            CompactionRule rule = COMPACTION_RULES.get(entry.prototype().getType());
            if (rule == null || entry.amount() < rule.inputPerOutput()) {
                continue;
            }
            // Only compact plain vanilla items without custom meta to avoid destroying custom items
            if (entry.prototype().hasItemMeta()) {
                continue;
            }
            int produced = entry.amount() / rule.inputPerOutput();
            int remainder = entry.amount() % rule.inputPerOutput();
            if (produced <= 0) {
                continue;
            }
            totalProduced += produced;
            if (remainder <= 0) {
                storage.remove(i);
            } else {
                storage.set(i, new MinionStorageEntry(entry.entryId(), entry.prototype(), remainder));
            }
            ItemStack out = new ItemStack(rule.output(), produced);
            newlyProduced.add(out);
        }
        if (totalProduced > 0) {
            for (ItemStack out : newlyProduced) {
                mergeCompacted(storage, out);
            }
        }
        return totalProduced;
    }

    private static void mergeCompacted(List<MinionStorageEntry> storage, ItemStack produced) {
        for (int i = 0; i < storage.size(); i++) {
            MinionStorageEntry existing = storage.get(i);
            if (existing.prototype().isSimilar(produced)) {
                storage.set(i, new MinionStorageEntry(existing.entryId(), existing.prototype(), existing.amount() + produced.getAmount()));
                return;
            }
        }
        ItemStack proto = new ItemStack(produced.getType(), 1);
        storage.add(new MinionStorageEntry(UUID.randomUUID(), proto, produced.getAmount()));
    }
}
