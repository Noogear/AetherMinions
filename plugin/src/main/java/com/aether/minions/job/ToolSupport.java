package com.aether.minions.job;

import com.aether.item.InventorySerializer;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import org.bukkit.Material;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Encapsulates player-supplied enchanted tool validation, enchantment bonus calculation
 * (Fortune, Silk Touch, Efficiency, Looting, Sharpness/Smite/Bane, Luck of the Sea, Lure,
 * Unbreaking, Mending), and optional durability consumption with prevent-break protection.
 */
public final class ToolSupport {

    public enum DurabilityStatus {
        UNCHANGED,
        DAMAGED,
        REPAIRED_BY_MENDING,
        PAUSED_LOW_DURABILITY,
        BROKEN
    }

    public record DurabilityOutcome(
        DurabilityStatus status,
        @Nullable ItemStack updatedTool,
        int expConsumed
    ) {
        public boolean changed() {
            return status != DurabilityStatus.UNCHANGED;
        }
    }

    private ToolSupport() {
    }

    /** Whether a job (via custom allowed-tools or its strategy) supports equipping a custom player tool. */
    public static boolean supportsTool(@Nullable JobSpec job) {
        if (job == null) {
            return false;
        }
        return !job.allowedTools().isEmpty() || supportsStrategyTool(job.strategy());
    }

    private static boolean supportsStrategyTool(@Nullable String strategyId) {
        if (strategyId == null) {
            return false;
        }
        return switch (strategyId.toLowerCase(Locale.ROOT)) {
            case "miner", "generator", "lumberjack", "farmer", "slayer", "fisher" -> true;
            default -> false;
        };
    }

    /** Validates whether {@code stack} is a valid tool for the given job specification. */
    public static boolean isValidToolForJob(@Nullable JobSpec job, @Nullable ItemStack stack) {
        if (stack == null || stack.getType() == Material.AIR || stack.getAmount() <= 0) {
            return false;
        }
        return isValidToolMaterial(job, stack.getType());
    }

    /** Material-level check for job tool compatibility (safe in headless tests without Bukkit server registry). */
    public static boolean isValidToolMaterial(@Nullable JobSpec job, @Nullable Material material) {
        if (job == null || material == null || material == Material.AIR) {
            return false;
        }
        if (!job.allowedTools().isEmpty()) {
            String mat = material.name();
            for (String pattern : job.allowedTools()) {
                if (matchesToolPattern(mat, pattern)) {
                    return true;
                }
            }
            return false;
        }
        return isValidStrategyTool(job.strategy(), material);
    }

    private static boolean matchesToolPattern(String materialName, String rawPattern) {
        if (rawPattern == null || rawPattern.isBlank()) {
            return false;
        }
        String pattern = rawPattern.trim().toUpperCase(Locale.ROOT);
        if ("*".equals(pattern)) {
            return true;
        }
        if (pattern.startsWith("*") && pattern.endsWith("*") && pattern.length() > 2) {
            return materialName.contains(pattern.substring(1, pattern.length() - 1));
        }
        if (pattern.startsWith("*")) {
            return materialName.endsWith(pattern.substring(1));
        }
        if (pattern.startsWith("_")) {
            return materialName.endsWith(pattern);
        }
        if (pattern.endsWith("*")) {
            return materialName.startsWith(pattern.substring(0, pattern.length() - 1));
        }
        return materialName.equals(pattern);
    }

    private static boolean isValidStrategyTool(@Nullable String strategyId, Material material) {
        if (strategyId == null) {
            return false;
        }
        String mat = material.name();
        return switch (strategyId.toLowerCase(Locale.ROOT)) {
            case "miner", "generator" -> mat.endsWith("_PICKAXE") || mat.endsWith("_SHOVEL");
            case "lumberjack" -> mat.endsWith("_AXE");
            case "farmer" -> mat.endsWith("_HOE");
            case "slayer" -> mat.endsWith("_SWORD") || mat.endsWith("_AXE")
                || material == Material.TRIDENT || material == Material.MACE;
            case "fisher" -> material == Material.FISHING_ROD;
            default -> false;
        };
    }

    /** Safely deserializes stored tool bytes without throwing on corrupt or offline data. */
    public static @Nullable ItemStack deserializeTool(@Nullable byte[] bytes) {
        try {
            ItemStack stack = InventorySerializer.deserializeItem(bytes);
            return (stack == null || stack.isEmpty()) ? null : stack;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static @Nullable byte[] serializeTool(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        try {
            ItemStack single = stack.clone();
            single.setAmount(1);
            return InventorySerializer.serializeItem(single);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Remaining durability uses (Integer.MAX_VALUE if unbreakable or non-damageable). */
    public static int remainingDurability(@Nullable ItemStack tool) {
        if (tool == null || tool.getType() == Material.AIR) {
            return Integer.MAX_VALUE;
        }
        int max = tool.getType().getMaxDurability();
        if (max <= 0) {
            return Integer.MAX_VALUE;
        }
        ItemMeta meta = tool.getItemMeta();
        if (meta == null || meta.isUnbreakable()) {
            return Integer.MAX_VALUE;
        }
        if (meta instanceof Damageable dmg) {
            return Math.max(0, max - dmg.getDamage());
        }
        return max;
    }

    /** Returns true if tool is at or below the prevent-break threshold (1 remaining use). */
    public static boolean isDepletedForWork(@Nullable ItemStack tool, MainConfig.ToolSettings settings) {
        if (tool == null || !settings.consumeDurability() || !settings.preventBreak()) {
            return false;
        }
        int rem = remainingDurability(tool);
        return rem != Integer.MAX_VALUE && rem <= 1;
    }

    /** Computes action interval speed multiplier from Efficiency (or Lure for fisher). */
    public static double speedMultiplier(String strategyId, @Nullable ItemStack tool, MainConfig.ToolSettings settings) {
        if (tool == null || tool.getType() == Material.AIR || !settings.enabled()) {
            return 1.0;
        }
        int level = "fisher".equalsIgnoreCase(strategyId)
            ? tool.getEnchantmentLevel(Enchantment.LURE)
            : tool.getEnchantmentLevel(Enchantment.EFFICIENCY);
        if (level <= 0) {
            return 1.0;
        }
        double bonusPerLevel = Math.max(0.0, Math.min(0.25, settings.efficiencySpeedBonusPerLevel()));
        double maxReduction = settings.maxSpeedReduction();
        double reduction = Math.min(maxReduction, level * bonusPerLevel);
        return Math.max(Math.max(0.05, 1.0 - maxReduction), 1.0 - reduction);
    }

    /** Computes bonus melee damage respecting configurable Sharpness scaling parameters. */
    public static double slayerBonusDamage(@Nullable ItemStack tool, String entityTypeName, MainConfig.ToolSettings settings) {
        if (tool == null || tool.getType() == Material.AIR) {
            return 0.0;
        }
        MainConfig.ToolSettings ts = settings != null ? settings : MainConfig.ToolSettings.DEFAULT;
        double bonus = 0.0;
        int sharp = tool.getEnchantmentLevel(Enchantment.SHARPNESS);
        if (sharp > 0) {
            bonus += ts.sharpnessBaseDamage() + ts.sharpnessDamagePerLevel() * sharp;
        }
        int smite = tool.getEnchantmentLevel(Enchantment.SMITE);
        if (smite > 0 && isUndead(entityTypeName)) {
            bonus += 2.5 * smite;
        }
        int bane = tool.getEnchantmentLevel(Enchantment.BANE_OF_ARTHROPODS);
        if (bane > 0 && isArthropod(entityTypeName)) {
            bonus += 2.5 * bane;
        }
        return bonus;
    }

    /** Computes Looting bonus item count for SlayerJob drops. */
    public static int rollLootingBonus(@Nullable ItemStack tool) {
        if (tool == null || tool.getType() == Material.AIR) {
            return 0;
        }
        int looting = tool.getEnchantmentLevel(Enchantment.LOOTING);
        if (looting <= 0) {
            return 0;
        }
        return ThreadLocalRandom.current().nextInt(looting + 1);
    }

    /** Computes Luck of the Sea enchantment level for FisherJob rare loot weighting. */
    public static int luckOfTheSeaLevel(@Nullable ItemStack tool) {
        if (tool == null || tool.getType() == Material.AIR) {
            return 0;
        }
        return Math.max(0, tool.getEnchantmentLevel(Enchantment.LUCK_OF_THE_SEA));
    }

    /**
     * Applies optional durability damage after {@code uses} work actions, respecting Unbreaking,
     * Mending (using minion stored exp), and prevent-break protection.
     */
    public static DurabilityOutcome consumeDurability(
        @Nullable ItemStack tool,
        int uses,
        int availableMinionExp,
        MainConfig.ToolSettings settings
    ) {
        if (tool == null || tool.getType() == Material.AIR || uses <= 0 || !settings.consumeDurability()) {
            return new DurabilityOutcome(DurabilityStatus.UNCHANGED, tool, 0);
        }
        int max = tool.getType().getMaxDurability();
        if (max <= 0) {
            return new DurabilityOutcome(DurabilityStatus.UNCHANGED, tool, 0);
        }
        ItemStack copy = tool.clone();
        ItemMeta meta = copy.getItemMeta();
        if (meta == null || meta.isUnbreakable() || !(meta instanceof Damageable dmg)) {
            return new DurabilityOutcome(DurabilityStatus.UNCHANGED, tool, 0);
        }

        int unbreaking = settings.respectUnbreaking() ? copy.getEnchantmentLevel(Enchantment.UNBREAKING) : 0;
        int damageToApply = 0;
        for (int i = 0; i < uses; i++) {
            if (unbreaking <= 0 || ThreadLocalRandom.current().nextInt(unbreaking + 1) == 0) {
                damageToApply++;
            }
        }
        if (damageToApply <= 0) {
            return new DurabilityOutcome(DurabilityStatus.UNCHANGED, tool, 0);
        }

        int currentDamage = dmg.getDamage();
        int nextDamage = currentDamage + damageToApply;

        // Optional Mending repair from minion stored exp (configurable repair per exp point).
        int expUsed = 0;
        int ratio = Math.max(1, settings.mendingRepairPerExp());
        if (settings.allowMending() && availableMinionExp > 0 && nextDamage > 0
            && copy.getEnchantmentLevel(Enchantment.MENDING) > 0) {
            int maxRepair = Math.min(nextDamage, availableMinionExp * ratio);
            expUsed = (maxRepair + ratio - 1) / ratio;
            nextDamage = Math.max(0, nextDamage - maxRepair);
            dmg.setDamage(nextDamage);
            copy.setItemMeta(dmg);
            if (nextDamage <= currentDamage) {
                return new DurabilityOutcome(DurabilityStatus.REPAIRED_BY_MENDING, copy, expUsed);
            }
        }

        if (nextDamage >= max) {
            if (settings.preventBreak()) {
                dmg.setDamage(Math.max(0, max - 1));
                copy.setItemMeta(dmg);
                return new DurabilityOutcome(DurabilityStatus.PAUSED_LOW_DURABILITY, copy, expUsed);
            }
            return new DurabilityOutcome(DurabilityStatus.BROKEN, null, expUsed);
        }

        dmg.setDamage(nextDamage);
        copy.setItemMeta(dmg);
        if (settings.preventBreak() && nextDamage >= max - 1) {
            return new DurabilityOutcome(DurabilityStatus.PAUSED_LOW_DURABILITY, copy, expUsed);
        }
        return new DurabilityOutcome(DurabilityStatus.DAMAGED, copy, expUsed);
    }

    private static boolean isUndead(String type) {
        return switch (type.toUpperCase(Locale.ROOT)) {
            case "ZOMBIE", "ZOMBIE_VILLAGER", "HUSK", "DROWNED", "SKELETON", "STRAY", "BOGGED",
                 "WITHER_SKELETON", "WITHER", "PHANTOM", "ZOMBIFIED_PIGLIN", "ZOGLIN", "SKELETON_HORSE", "ZOMBIE_HORSE" -> true;
            default -> false;
        };
    }

    private static boolean isArthropod(String type) {
        return switch (type.toUpperCase(Locale.ROOT)) {
            case "SPIDER", "CAVE_SPIDER", "SILVERFISH", "ENDERMITE", "BEE" -> true;
            default -> false;
        };
    }
}
