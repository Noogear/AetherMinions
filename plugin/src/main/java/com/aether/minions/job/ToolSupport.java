package com.aether.minions.job;

import com.aether.item.InventorySerializer;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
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

    /** Whether a job (via custom allowed-tools or its strategy defaults) supports equipping a custom player tool. */
    public static boolean supportsTool(@Nullable JobSpec job) {
        return supportsTool(job, MainConfig.ToolSettings.DEFAULT);
    }

    public static boolean supportsTool(@Nullable JobSpec job, @Nullable MainConfig.ToolSettings settings) {
        if (job == null) {
            return false;
        }
        if (!job.allowedTools().isEmpty()) {
            return true;
        }
        MainConfig.ToolSettings ts = settings != null ? settings : MainConfig.ToolSettings.DEFAULT;
        return !ts.allowedPatternsForStrategy(job.strategy()).isEmpty();
    }

    /** Validates whether {@code stack} is a valid tool for the given job specification. */
    public static boolean isValidToolForJob(@Nullable JobSpec job, @Nullable ItemStack stack) {
        return isValidToolForJob(job, stack, MainConfig.ToolSettings.DEFAULT);
    }

    public static boolean isValidToolForJob(
        @Nullable JobSpec job,
        @Nullable ItemStack stack,
        @Nullable MainConfig.ToolSettings settings
    ) {
        if (stack == null || stack.getType() == Material.AIR || stack.getAmount() <= 0) {
            return false;
        }
        return isValidToolMaterial(job, stack.getType(), settings);
    }

    /** Material-level check for job tool compatibility (safe in headless tests without Bukkit server registry). */
    public static boolean isValidToolMaterial(@Nullable JobSpec job, @Nullable Material material) {
        return isValidToolMaterial(job, material, MainConfig.ToolSettings.DEFAULT);
    }

    public static boolean isValidToolMaterial(
        @Nullable JobSpec job,
        @Nullable Material material,
        @Nullable MainConfig.ToolSettings settings
    ) {
        if (job == null || material == null || material == Material.AIR) {
            return false;
        }
        String mat = material.name();
        if (!job.allowedTools().isEmpty()) {
            for (String pattern : job.allowedTools()) {
                if (matchesToolPattern(mat, pattern)) {
                    return true;
                }
            }
            return false;
        }
        MainConfig.ToolSettings ts = settings != null ? settings : MainConfig.ToolSettings.DEFAULT;
        List<String> defaults = ts.allowedPatternsForStrategy(job.strategy());
        for (String pattern : defaults) {
            if (matchesToolPattern(mat, pattern)) {
                return true;
            }
        }
        return false;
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
        Integer max = tool.getData(DataComponentTypes.MAX_DAMAGE);
        if (max == null || max <= 0 || tool.hasData(DataComponentTypes.UNBREAKABLE)) {
            return Integer.MAX_VALUE;
        }
        return Math.max(0, max - tool.getDataOrDefault(DataComponentTypes.DAMAGE, 0));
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
        double bonusPerLevel = Math.max(0.0, settings.efficiencySpeedBonusPerLevel());
        double maxReduction = settings.maxSpeedReduction();
        double reduction = Math.min(maxReduction, level * bonusPerLevel);
        return Math.max(Math.max(0.05, 1.0 - maxReduction), 1.0 - reduction);
    }

    /** Computes bonus melee damage respecting configurable Sharpness/Smite/Bane scaling parameters. */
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
            bonus += ts.smiteDamagePerLevel() * smite;
        }
        int bane = tool.getEnchantmentLevel(Enchantment.BANE_OF_ARTHROPODS);
        if (bane > 0 && isArthropod(entityTypeName)) {
            bonus += ts.baneDamagePerLevel() * bane;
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
        Integer max = tool.getData(DataComponentTypes.MAX_DAMAGE);
        if (max == null || max <= 0 || tool.hasData(DataComponentTypes.UNBREAKABLE)) {
            return new DurabilityOutcome(DurabilityStatus.UNCHANGED, tool, 0);
        }

        int unbreaking = settings.respectUnbreaking() ? tool.getEnchantmentLevel(Enchantment.UNBREAKING) : 0;
        int damageToApply = 0;
        for (int i = 0; i < uses; i++) {
            if (unbreaking <= 0 || ThreadLocalRandom.current().nextInt(unbreaking + 1) == 0) {
                damageToApply++;
            }
        }
        if (damageToApply <= 0) {
            return new DurabilityOutcome(DurabilityStatus.UNCHANGED, tool, 0);
        }

        ItemStack copy = tool.clone();
        int currentDamage = tool.getDataOrDefault(DataComponentTypes.DAMAGE, 0);
        int nextDamage = currentDamage + damageToApply;

        // Optional Mending repair from minion stored exp (configurable repair per exp point).
        int expUsed = 0;
        int ratio = Math.max(1, settings.mendingRepairPerExp());
        if (settings.allowMending() && availableMinionExp > 0 && nextDamage > 0
            && tool.getEnchantmentLevel(Enchantment.MENDING) > 0) {
            int maxRepair = Math.min(nextDamage, availableMinionExp * ratio);
            expUsed = (maxRepair + ratio - 1) / ratio;
            nextDamage = Math.max(0, nextDamage - maxRepair);
            copy.setData(DataComponentTypes.DAMAGE, nextDamage);
            if (nextDamage <= currentDamage) {
                return new DurabilityOutcome(DurabilityStatus.REPAIRED_BY_MENDING, copy, expUsed);
            }
        }

        if (nextDamage >= max) {
            if (settings.preventBreak()) {
                copy.setData(DataComponentTypes.DAMAGE, Math.max(0, max - 1));
                return new DurabilityOutcome(DurabilityStatus.PAUSED_LOW_DURABILITY, copy, expUsed);
            }
            return new DurabilityOutcome(DurabilityStatus.BROKEN, null, expUsed);
        }

        copy.setData(DataComponentTypes.DAMAGE, nextDamage);
        if (settings.preventBreak() && nextDamage >= max - 1) {
            return new DurabilityOutcome(DurabilityStatus.PAUSED_LOW_DURABILITY, copy, expUsed);
        }
        return new DurabilityOutcome(DurabilityStatus.DAMAGED, copy, expUsed);
    }

    private static @Nullable EntityType resolveEntityType(String raw) {
        if (Bukkit.getServer() == null) {
            return null;
        }
        NamespacedKey key = NamespacedKey.fromString(raw.trim().toLowerCase(Locale.ROOT));
        return key == null ? null : RegistryAccess.registryAccess().getRegistry(RegistryKey.ENTITY_TYPE).get(key);
    }

    private static boolean isUndead(String type) {
        if (type == null || type.isBlank()) {
            return false;
        }
        EntityType et = resolveEntityType(type);
        if (et != null) {
            return Tag.ENTITY_TYPES_SENSITIVE_TO_SMITE.isTagged(et);
        }
        String upper = type.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "ZOMBIE", "ZOMBIE_VILLAGER", "HUSK", "DROWNED", "SKELETON", "STRAY", "BOGGED",
                 "WITHER_SKELETON", "WITHER", "PHANTOM", "ZOMBIFIED_PIGLIN", "ZOGLIN", "SKELETON_HORSE", "ZOMBIE_HORSE" -> true;
            default -> false;
        };
    }

    private static boolean isArthropod(String type) {
        if (type == null || type.isBlank()) {
            return false;
        }
        EntityType et = resolveEntityType(type);
        if (et != null) {
            return Tag.ENTITY_TYPES_SENSITIVE_TO_BANE_OF_ARTHROPODS.isTagged(et);
        }
        String upper = type.trim().toUpperCase(Locale.ROOT);
        return switch (upper) {
            case "SPIDER", "CAVE_SPIDER", "SILVERFISH", "ENDERMITE", "BEE" -> true;
            default -> false;
        };
    }
}
