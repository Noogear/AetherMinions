package com.aether.minions.job;

import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.api.model.MinionUpgradeEntry;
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

    private static volatile int maxSlots = MAX_SLOTS;
    private static volatile com.aether.math.MathEngine.CompiledMathExpression slotUnlockCompiled =
        com.aether.minions.config.UpgradesConfig.DEFAULT_SLOT_FORMULA.compileFor("max_slots", "level");
    private static volatile int maxExtraRangeCap = 2;
    private static volatile Map<String, ModuleSpec> MODULES = Map.of();
    private static volatile Map<Material, CompactionRule> COMPACTION_RULES = Map.of();

    public record CompactionRule(Material output, int inputPerOutput) {
    }

    static {
        applyConfig(com.aether.minions.config.UpgradesConfig.defaults());
    }

    /** Rebuilds the runtime module catalog and compactor recipes from upgrades.yml on load/reload. */
    public static void applyConfig(@Nullable com.aether.minions.config.UpgradesConfig cfg) {
        com.aether.minions.config.UpgradesConfig active = cfg != null ? cfg : com.aether.minions.config.UpgradesConfig.defaults();
        maxSlots = Math.max(1, Math.min(6, active.maxSlots()));
        var formula = active.slotUnlockFormula() != null
            ? active.slotUnlockFormula()
            : com.aether.minions.config.UpgradesConfig.DEFAULT_SLOT_FORMULA;
        try {
            slotUnlockCompiled = formula.compileFor("max_slots", "level");
        } catch (Throwable ignored) {
            slotUnlockCompiled = com.aether.minions.config.UpgradesConfig.DEFAULT_SLOT_FORMULA.compileFor("max_slots", "level");
        }
        maxExtraRangeCap = Math.max(0, active.maxExtraRange());
        double minFuelMul = active.minFuelMultiplier();
        double maxFuelMul = active.maxFuelMultiplier();

        Map<String, ModuleSpec> builtModules = new LinkedHashMap<>();
        for (Map.Entry<String, com.aether.minions.config.UpgradesConfig.ModuleEntry> e : active.modules().entrySet()) {
            String key = e.getKey().trim().toLowerCase(Locale.ROOT);
            var entry = e.getValue();
            if (key.isEmpty() || entry == null) continue;
            long durMs = Math.max(0L, entry.durationSeconds()) * 1000L;
            double speed = (Double.isFinite(entry.speedMultiplier()) && entry.speedMultiplier() > 0.0)
                ? Math.max(minFuelMul, Math.min(maxFuelMul, entry.speedMultiplier()))
                : 1.0;
            builtModules.put(key, new ModuleSpec(
                key,
                entry.resolveType(),
                entry.resolveIcon(),
                entry.displayName() != null ? entry.displayName() : key,
                entry.description() != null ? entry.description() : "",
                durMs,
                speed,
                Math.max(0, entry.extraRange())
            ));
        }
        MODULES = Map.copyOf(builtModules);

        Map<Material, CompactionRule> builtRecipes = new EnumMap<>(Material.class);
        for (Map.Entry<String, com.aether.minions.config.UpgradesConfig.CompactionEntry> e : active.compactorRecipes().entrySet()) {
            Material input = Material.matchMaterial(e.getKey().trim());
            var entry = e.getValue();
            if (input == null || entry == null) continue;
            Material output = entry.resolveOutput();
            if (output != Material.AIR && entry.inputPerOutput() >= 2) {
                builtRecipes.put(input, new CompactionRule(output, entry.inputPerOutput()));
            }
        }
        COMPACTION_RULES = Map.copyOf(builtRecipes);
    }

    private UpgradeModuleService() {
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

    /** Evaluates unlocked module slots for the minion's level (bounded by [1, maxSlots]). */
    public static int unlockedSlotCount(int minionLevel) {
        try {
            double evaluated = slotUnlockCompiled.evaluate(maxSlots, Math.max(1, minionLevel));
            int count = Double.isFinite(evaluated) ? (int) Math.floor(evaluated) : minionLevel;
            return Math.max(1, Math.min(maxSlots, count));
        } catch (Throwable ignored) {
            return Math.max(1, Math.min(maxSlots, minionLevel));
        }
    }

    /** Creates a localized, MiniMessage-rendered tagged module ItemStack. */
    public static @Nullable ItemStack buildModuleItem(
        String moduleId,
        int amount,
        @Nullable com.aether.config.paper.MessageBundle messages
    ) {
        ModuleSpec spec = find(moduleId);
        if (spec == null) {
            return null;
        }
        ItemStack stack = new ItemStack(spec.icon(), Math.max(1, Math.min(64, amount)));
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            Component nameComp = messages != null
                ? messages.deserialize(spec.displayName()).decoration(TextDecoration.ITALIC, false)
                : Component.text(spec.displayName(), NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false);
            Component descComp = messages != null
                ? messages.deserialize(spec.description()).decoration(TextDecoration.ITALIC, false)
                : Component.text(spec.description(), NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false);
            Component hintComp = messages != null
                ? messages.render("ui-labels.upgrade-item-hint").decoration(TextDecoration.ITALIC, false)
                : Component.text("Place in a minion module slot to activate", NamedTextColor.GREEN).decoration(TextDecoration.ITALIC, false);
            meta.displayName(nameComp);
            meta.lore(List.of(descComp, hintComp));
            meta.getPersistentDataContainer().set(MODULE_KEY, PersistentDataType.STRING, spec.id());
            stack.setItemMeta(meta);
        }
        return stack;
    }

    /** Resolves a ModuleSpec from a PDC-tagged item or supported vanilla fuel (COAL_BLOCK / LAVA_BUCKET). */
    public static @Nullable ModuleSpec resolveFromItem(@Nullable ItemStack stack) {
        return resolveFromItem(stack, true);
    }

    /** Resolves a ModuleSpec from a PDC-tagged item or optionally vanilla fuel blocks/buckets. */
    public static @Nullable ModuleSpec resolveFromItem(@Nullable ItemStack stack, boolean allowVanillaFuels) {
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
        if (!allowVanillaFuels) {
            return null;
        }
        // Vanilla fuel convenience fallback so players can also burn regular coal blocks / lava buckets
        return switch (stack.getType()) {
            case COAL_BLOCK -> find("fuel_coal");
            case LAVA_BUCKET -> find("fuel_lava");
            default -> null;
        };
    }

    public static int maxSlots() {
        return maxSlots;
    }

    public static boolean hasActiveModule(@Nullable MinionSnapshot snapshot, ModuleType type) {
        if (snapshot == null || type == null || snapshot.upgrades().isEmpty()) {
            return false;
        }
        long now = System.currentTimeMillis();
        for (MinionUpgradeEntry u : snapshot.upgrades()) {
            if (u.isExpired(now)) continue;
            ModuleSpec spec = find(u.moduleId());
            if (spec != null && spec.type() == type) {
                return true;
            }
        }
        return false;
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
        return Math.min(maxExtraRangeCap, bonus);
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
