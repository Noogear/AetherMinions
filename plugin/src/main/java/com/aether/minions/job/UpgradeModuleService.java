package com.aether.minions.job;

import com.aether.runtime.PaperMaterials;
import com.aether.config.paper.MessageBundle;
import com.aether.item.GuiItemSpec;
import com.aether.math.MathEngine;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.api.model.MinionUpgradeEntry;
import com.aether.minions.config.UpgradesConfig;
import com.aether.packet.PacketItemFactory;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import com.aether.item.ItemComponents;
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
 * Composable v2 upgrade module & fuel catalog backed by {@code settings/upgrades.yml}.
 * Eliminates hardcoded module enums and fuel IDs: any module can combine speed, range,
 * storage capacity, hunger reduction, auto-compact, auto-smelt, auto-sell, duration, and
 * vanilla material aliases.
 */
public final class UpgradeModuleService {

    public static final NamespacedKey MODULE_KEY = new NamespacedKey("aetherminions", "upgrade_module");
    public static final int DEFAULT_MAX_SLOTS = 4;

    public record ModuleSpec(
        String id,
        GuiItemSpec itemSpec,
        Material icon,
        String displayName,
        String description,
        long durationMillis,
        List<String> vanillaAliases,
        UpgradesConfig.ModuleEffects effects
    ) {
        public boolean isTimed() { return durationMillis > 0L; }
        public double speedMultiplier() { return effects.speedMultiplier(); }
        public int extraRange() { return effects.extraRange(); }
        public double storageMultiplier() { return effects.storageMultiplier(); }
        public double hungerCostMultiplier() { return effects.hungerCostMultiplier(); }
        public boolean autoCompact() { return effects.autoCompact(); }
        public boolean autoSmelt() { return effects.autoSmelt(); }
        public boolean autoSell() { return effects.autoSell(); }
    }

    public record CompactionRule(Material output, int inputPerOutput) {
    }

    private static volatile int maxSlots = DEFAULT_MAX_SLOTS;
    private static volatile MathEngine.CompiledMathExpression slotUnlockCompiled =
        UpgradesConfig.DEFAULT_SLOT_FORMULA.compileFor("max_slots", "level");
    private static volatile double minSpeedMul = 0.25;
    private static volatile double maxSpeedMul = 2.0;
    private static volatile int maxExtraRangeCap = 3;
    private static volatile double maxStorageMulCap = 4.0;
    private static volatile Map<String, ModuleSpec> MODULES = Map.of();
    private static volatile Map<Material, ModuleSpec> VANILLA_ALIAS_MAP = Map.of();
    private static volatile Map<Material, CompactionRule> COMPACTION_RULES = Map.of();

    static {
        applyConfig(UpgradesConfig.defaults());
    }

    private UpgradeModuleService() {
    }

    /** Rebuilds runtime module catalog, vanilla alias table, and compactor recipes on load/reload. */
    public static void applyConfig(@Nullable UpgradesConfig cfg) {
        UpgradesConfig active = cfg != null ? cfg : UpgradesConfig.defaults();
        maxSlots = Math.max(1, Math.min(9, active.maxSlots()));
        var formula = active.slotUnlockFormula() != null
            ? active.slotUnlockFormula()
            : UpgradesConfig.DEFAULT_SLOT_FORMULA;
        try {
            slotUnlockCompiled = formula.compileFor("max_slots", "level");
        } catch (Throwable ignored) {
            slotUnlockCompiled = UpgradesConfig.DEFAULT_SLOT_FORMULA.compileFor("max_slots", "level");
        }
        minSpeedMul = active.minSpeedMultiplier();
        maxSpeedMul = active.maxSpeedMultiplier();
        maxExtraRangeCap = Math.max(0, active.maxExtraRange());
        maxStorageMulCap = Math.max(1.0, active.maxStorageMultiplier());

        Map<String, ModuleSpec> builtModules = new LinkedHashMap<>();
        Map<Material, ModuleSpec> builtAliases = new EnumMap<>(Material.class);

        for (Map.Entry<String, UpgradesConfig.ModuleEntry> e : active.modules().entrySet()) {
            String key = e.getKey().trim().toLowerCase(Locale.ROOT);
            var entry = e.getValue();
            if (key.isEmpty() || entry == null) continue;
            long durMs = Math.max(0L, entry.durationSeconds()) * 1000L;
            UpgradesConfig.ModuleEffects rawEff = entry.effects() != null ? entry.effects() : UpgradesConfig.ModuleEffects.NONE;
            double clampedSpeed = Math.max(minSpeedMul, Math.min(maxSpeedMul, rawEff.speedMultiplier()));
            UpgradesConfig.ModuleEffects eff = new UpgradesConfig.ModuleEffects(
                clampedSpeed,
                Math.max(0, rawEff.extraRange()),
                Math.max(0.1, rawEff.storageMultiplier()),
                Math.max(0.0, rawEff.hungerCostMultiplier()),
                rawEff.autoCompact(),
                rawEff.autoSmelt(),
                rawEff.autoSell()
            );
            ModuleSpec spec = new ModuleSpec(
                key,
                entry.item() != null ? entry.item() : GuiItemSpec.simple("NETHER_STAR"),
                entry.resolveIconMaterial(),
                entry.displayName(),
                entry.description(),
                durMs,
                entry.vanillaAliases(),
                eff
            );
            builtModules.put(key, spec);
            for (String alias : entry.vanillaAliases()) {
                Material m = PaperMaterials.find(alias.trim());
                if (m != null && m != Material.AIR) {
                    builtAliases.putIfAbsent(m, spec);
                }
            }
        }
        MODULES = Map.copyOf(builtModules);
        VANILLA_ALIAS_MAP = builtAliases.isEmpty() ? Map.of() : Map.copyOf(builtAliases);

        Map<Material, CompactionRule> builtRecipes = new EnumMap<>(Material.class);
        for (Map.Entry<String, UpgradesConfig.CompactionEntry> e : active.compactorRecipes().entrySet()) {
            Material input = PaperMaterials.find(e.getKey().trim());
            var entry = e.getValue();
            if (input == null || entry == null) continue;
            Material output = entry.resolveOutput();
            if (output != Material.AIR && entry.inputPerOutput() >= 2) {
                builtRecipes.put(input, new CompactionRule(output, entry.inputPerOutput()));
            }
        }
        COMPACTION_RULES = builtRecipes.isEmpty() ? Map.of() : Map.copyOf(builtRecipes);
    }

    public static Map<String, ModuleSpec> allModules() { return MODULES; }
    public static int maxSlots() { return maxSlots; }

    public static @Nullable ModuleSpec find(@Nullable String id) {
        if (id == null || id.isBlank()) return null;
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

    /** Finds the minimum job level that unlocks 0-based {@code slotIndex} according to the configured formula. */
    public static int minUnlockLevelForSlot(int slotIndex, int maxJobLevel) {
        int needed = slotIndex + 1;
        int cap = Math.max(1, Math.min(100, Math.max(maxJobLevel, maxSlots + 2)));
        for (int lvl = 1; lvl <= cap; lvl++) {
            if (unlockedSlotCount(lvl) >= needed) {
                return lvl;
            }
        }
        return needed;
    }

    /** Creates a localized, MiniMessage-rendered tagged module ItemStack (supports custom item models). */
    public static ItemStack buildModuleItem(
        ModuleSpec spec,
        int amount,
        @Nullable MessageBundle messages
    ) {
        return buildModuleItem(spec, amount, messages, null);
    }

    public static ItemStack buildModuleItem(
        ModuleSpec spec,
        int amount,
        @Nullable MessageBundle messages,
        @Nullable PacketItemFactory itemFactory
    ) {
        int clampedAmt = Math.max(1, Math.min(64, amount));
        ItemStack stack;
        if (itemFactory != null && spec.itemSpec() != null) {
            stack = itemFactory.toBukkit(spec.itemSpec(), null, (String) null);
            if (stack == null || stack.getType() == Material.AIR) {
                stack = ItemStack.of(spec.icon(), clampedAmt);
            } else {
                stack.setAmount(clampedAmt);
            }
        } else {
            stack = ItemStack.of(spec.icon(), clampedAmt);
        }
        Component nameComp = messages != null
            ? messages.deserialize(spec.displayName()).decoration(TextDecoration.ITALIC, false)
            : Component.text(spec.displayName(), NamedTextColor.AQUA).decoration(TextDecoration.ITALIC, false);
        Component descComp = messages != null
            ? messages.deserialize(spec.description()).decoration(TextDecoration.ITALIC, false)
            : Component.text(spec.description(), NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false);
        Component hintComp = messages != null
            ? messages.render("ui-labels.upgrade-item-hint").decoration(TextDecoration.ITALIC, false)
            : Component.text("Place in a minion module slot to activate", NamedTextColor.GREEN).decoration(TextDecoration.ITALIC, false);
        ItemComponents.setCustomName(stack, nameComp);
        ItemComponents.setLore(stack, List.of(descComp, hintComp));
        stack.editPersistentDataContainer(pdc -> pdc.set(MODULE_KEY, PersistentDataType.STRING, spec.id()));
        return stack;
    }

    public static @Nullable ModuleSpec resolveFromItem(@Nullable ItemStack stack) {
        return resolveFromItem(stack, true);
    }

    /** Resolves a ModuleSpec from PDC tag first, then configured {@code vanilla-aliases}. */
    public static @Nullable ModuleSpec resolveFromItem(@Nullable ItemStack stack, boolean allowVanillaFuels) {
        if (stack == null || stack.getType() == Material.AIR || stack.getAmount() <= 0) {
            return null;
        }
        String tagged = stack.getPersistentDataContainer().get(MODULE_KEY, PersistentDataType.STRING);
        if (tagged != null) {
            return find(tagged);
        }
        if (!allowVanillaFuels) {
            return null;
        }
        return VANILLA_ALIAS_MAP.get(stack.getType());
    }

    public static boolean hasAutoCompact(@Nullable MinionSnapshot snapshot) {
        return hasEffect(snapshot, ModuleSpec::autoCompact);
    }

    public static boolean hasAutoSmelt(@Nullable MinionSnapshot snapshot) {
        return hasEffect(snapshot, ModuleSpec::autoSmelt);
    }

    public static boolean hasAutoSell(@Nullable MinionSnapshot snapshot) {
        return hasEffect(snapshot, ModuleSpec::autoSell);
    }

    private static boolean hasEffect(@Nullable MinionSnapshot snapshot, java.util.function.Predicate<ModuleSpec> predicate) {
        if (snapshot == null || snapshot.upgrades().isEmpty()) {
            return false;
        }
        long now = System.currentTimeMillis();
        for (MinionUpgradeEntry u : snapshot.upgrades()) {
            if (u.isExpired(now)) continue;
            ModuleSpec spec = find(u.moduleId());
            if (spec != null && predicate.test(spec)) {
                return true;
            }
        }
        return false;
    }

    public static int extraRange(@Nullable MinionSnapshot snapshot) {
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

    public static double speedMultiplier(@Nullable MinionSnapshot snapshot) {
        if (snapshot == null || snapshot.upgrades().isEmpty()) {
            return 1.0;
        }
        long now = System.currentTimeMillis();
        double combined = 1.0;
        for (MinionUpgradeEntry u : snapshot.upgrades()) {
            if (u.isExpired(now)) continue;
            ModuleSpec spec = find(u.moduleId());
            if (spec != null && spec.speedMultiplier() != 1.0) {
                combined *= spec.speedMultiplier();
            }
        }
        return Math.max(minSpeedMul, Math.min(maxSpeedMul, combined));
    }

    public static double storageMultiplier(@Nullable MinionSnapshot snapshot) {
        if (snapshot == null || snapshot.upgrades().isEmpty()) {
            return 1.0;
        }
        long now = System.currentTimeMillis();
        double combined = 1.0;
        for (MinionUpgradeEntry u : snapshot.upgrades()) {
            if (u.isExpired(now)) continue;
            ModuleSpec spec = find(u.moduleId());
            if (spec != null && spec.storageMultiplier() != 1.0) {
                combined *= spec.storageMultiplier();
            }
        }
        return Math.max(0.1, Math.min(maxStorageMulCap, combined));
    }

    public static double hungerCostMultiplier(@Nullable MinionSnapshot snapshot) {
        if (snapshot == null || snapshot.upgrades().isEmpty()) {
            return 1.0;
        }
        long now = System.currentTimeMillis();
        double combined = 1.0;
        for (MinionUpgradeEntry u : snapshot.upgrades()) {
            if (u.isExpired(now)) continue;
            ModuleSpec spec = find(u.moduleId());
            if (spec != null && spec.hungerCostMultiplier() != 1.0) {
                combined *= spec.hungerCostMultiplier();
            }
        }
        return Math.max(0.0, Math.min(5.0, combined));
    }

    /**
     * Compacts eligible entries in-place using configured recipes (supports multi-stage chains up to 4 passes).
     * Uses zero-clone {@link MinionStorageEntry} helpers.
     */
    public static int compactStorageInPlace(List<MinionStorageEntry> storage) {
        if (storage == null || storage.isEmpty() || COMPACTION_RULES.isEmpty()) {
            return 0;
        }
        int grandTotal = 0;
        for (int pass = 0; pass < 4; pass++) {
            int passProduced = 0;
            List<ItemStack> newlyProduced = new ArrayList<>();
            for (int i = storage.size() - 1; i >= 0; i--) {
                MinionStorageEntry entry = storage.get(i);
                CompactionRule rule = COMPACTION_RULES.get(entry.material());
                if (rule == null || entry.amount() < rule.inputPerOutput() || entry.hasComponentOverrides()) {
                    continue;
                }
                int produced = entry.amount() / rule.inputPerOutput();
                int remainder = entry.amount() % rule.inputPerOutput();
                if (produced <= 0) continue;
                passProduced += produced;
                if (remainder <= 0) {
                    storage.remove(i);
                } else {
                    storage.set(i, entry.withAmount(remainder));
                }
                newlyProduced.add(ItemStack.of(rule.output(), produced));
            }
            if (passProduced <= 0) {
                break;
            }
            grandTotal += passProduced;
            for (ItemStack out : newlyProduced) {
                mergeCompacted(storage, out);
            }
        }
        return grandTotal;
    }

    private static void mergeCompacted(List<MinionStorageEntry> storage, ItemStack produced) {
        for (int i = 0; i < storage.size(); i++) {
            MinionStorageEntry existing = storage.get(i);
            if (existing.isSimilarTo(produced)) {
                storage.set(i, existing.withAmount(existing.amount() + produced.getAmount()));
                return;
            }
        }
        ItemStack proto = ItemStack.of(produced.getType(), 1);
        storage.add(new MinionStorageEntry(UUID.randomUUID(), proto, produced.getAmount()));
    }
}
