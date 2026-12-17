package com.aether.minions.config;

import com.aether.config.view.ConfigSection;
import com.aether.gui.menu.MenuParser;
import com.aether.hook.skin.SkinSource;
import com.aether.item.CustomBlockRegistry;
import com.aether.item.GuiItemSpec;
import com.aether.math.MathEngine;
import com.aether.minions.api.job.JobDefinition;
import com.aether.minions.api.model.EntityModelType;
import com.aether.minions.api.model.FilterMode;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.job.UpgradeModuleService;
import org.bukkit.Material;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

/**
 * Immutable v2 job definition loaded from {@code jobs/<id>.yml} (with {@code extends} inheritance),
 * combining formula-driven level progression, cumulative level appearance evolution,
 * strongly-typed {@link JobBehaviorSpec}, and global {@link MainConfig.BalanceSettings} multipliers.
 */
public final class JobSpec {

    public record ArmorSpec(
        @Nullable GuiItemSpec helmet,
        @Nullable GuiItemSpec chestplate,
        @Nullable GuiItemSpec leggings,
        @Nullable GuiItemSpec boots,
        @Nullable GuiItemSpec offHand
    ) {
        public static final ArmorSpec EMPTY = new ArmorSpec(null, null, null, null, null);

        public ArmorSpec mergeWith(@Nullable ArmorSpec overlay) {
            if (overlay == null) return this;
            return new ArmorSpec(
                overlay.helmet != null ? overlay.helmet : this.helmet,
                overlay.chestplate != null ? overlay.chestplate : this.chestplate,
                overlay.leggings != null ? overlay.leggings : this.leggings,
                overlay.boots != null ? overlay.boots : this.boots,
                overlay.offHand != null ? overlay.offHand : this.offHand
            );
        }
    }

    public record ParticleSpec(String type, double chancePercent, int count) {
        public static final ParticleSpec DEFAULT = new ParticleSpec("HAPPY_VILLAGER", 60.0, 2);
    }

    /**
     * Resolved cumulative appearance at a specific level, supporting visual evolution on upgrade.
     */
    public record LevelAppearanceStage(
        MinionModelSpec model,
        ArmorSpec armor,
        ParticleSpec particle,
        boolean evolvedAtThisLevel
    ) {
    }

    public record JobLevelSpec(
        int level,
        int actionIntervalTicks,
        int moveIntervalTicks,
        int talkIntervalTicks,
        int maxStorage,
        int maxHunger,
        int range,
        int upgradePrice,
        GuiItemSpec handTool,
        double dropExpChance,
        boolean smeltAbility,
        boolean sellAbility,
        boolean autoSmelt,
        boolean autoSell,
        double sellMultiplier,
        double taxPercent,
        LevelAppearanceStage appearance
    ) {
    }

    private final String id;
    private final String strategy;
    private final String translatedName;
    private final String customName;
    private final List<String> description;
    private final MinionModelSpec baseModel;
    private final double shopPrice;
    private final boolean showOnShop;
    private final double feedMoneyPrice;
    private final @Nullable GuiItemSpec placeItemOverride;
    private final ArmorSpec baseArmor;
    private final ParticleSpec baseParticle;
    private final FilterMode filterMode;
    private final Set<String> filterTargetsUpper;
    private final boolean hasCustomFilterTargets;
    private final Map<String, Integer> expTableUpper;
    private final NavigableMap<Integer, JobLevelSpec> levels;
    private final JobBehaviorSpec behavior;
    private final int hungerCost;
    private final Set<String> allowedTools;

    public JobSpec(
        String id,
        String strategy,
        String translatedName,
        String customName,
        List<String> description,
        MinionModelSpec baseModel,
        double shopPrice,
        boolean showOnShop,
        double feedMoneyPrice,
        @Nullable GuiItemSpec placeItemOverride,
        ArmorSpec baseArmor,
        ParticleSpec baseParticle,
        FilterMode filterMode,
        Set<String> filterTargetsUpper,
        Map<String, Integer> expTableUpper,
        NavigableMap<Integer, JobLevelSpec> levels,
        JobBehaviorSpec behavior,
        int hungerCost,
        Set<String> allowedTools
    ) {
        this.id = id;
        this.strategy = strategy;
        this.translatedName = translatedName;
        this.customName = customName;
        this.description = description == null ? List.of() : List.copyOf(description);
        this.baseModel = baseModel != null ? baseModel : MinionModelSpec.DEFAULT;
        this.shopPrice = Math.max(0.0, shopPrice);
        this.showOnShop = showOnShop;
        this.feedMoneyPrice = Math.max(0.0, feedMoneyPrice);
        this.placeItemOverride = placeItemOverride;
        this.baseArmor = baseArmor != null ? baseArmor : ArmorSpec.EMPTY;
        this.baseParticle = baseParticle != null ? baseParticle : ParticleSpec.DEFAULT;
        this.filterMode = filterMode != null ? filterMode : FilterMode.BLACK_LIST;
        Set<String> normalizedTargets = new HashSet<>(filterTargetsUpper.size());
        for (String target : filterTargetsUpper) {
            if (target != null && !target.isBlank()) {
                normalizedTargets.add(normalizeTargetKey(target));
            }
        }
        this.filterTargetsUpper = Set.copyOf(normalizedTargets);
        this.hasCustomFilterTargets = this.filterTargetsUpper.stream().anyMatch(CustomBlockRegistry::hasPrefix);
        Map<String, Integer> normalizedExp = new HashMap<>(expTableUpper.size());
        for (Map.Entry<String, Integer> e : expTableUpper.entrySet()) {
            if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null) {
                normalizedExp.put(normalizeTargetKey(e.getKey()), Math.max(0, e.getValue()));
            }
        }
        this.expTableUpper = Collections.unmodifiableMap(normalizedExp);
        this.levels = Collections.unmodifiableNavigableMap(new TreeMap<>(levels));
        this.behavior = behavior != null ? behavior : JobBehaviorSpec.defaultFor(strategy);
        this.hungerCost = hungerCost;
        this.allowedTools = allowedTools != null ? Set.copyOf(allowedTools) : Set.of();
    }

    public static boolean hasSellAbility(@Nullable JobSpec job, @Nullable MinionSnapshot snap) {
        if (job == null || snap == null) return false;
        JobLevelSpec lv = job.levelConfig(snap.level());
        return lv.sellAbility() || lv.autoSell()
            || UpgradeModuleService.hasAutoSell(snap);
    }

    public String id() { return id; }
    public String strategy() { return strategy; }
    public String translatedName() { return translatedName; }
    public String customName() { return customName; }
    public List<String> description() { return description; }
    public MinionModelSpec baseModel() { return baseModel; }
    public EntityModelType modelType() { return baseModel.resolvedType(); }
    public @Nullable SkinSource playerSkin() { return baseModel.playerSkin(); }
    public double shopPrice() { return shopPrice; }
    public boolean showOnShop() { return showOnShop; }
    public double feedMoneyPrice() { return feedMoneyPrice; }
    public @Nullable GuiItemSpec placeItemOverride() { return placeItemOverride; }
    public ArmorSpec armor() { return baseArmor; }
    public ParticleSpec particle() { return baseParticle; }
    public FilterMode filterMode() { return filterMode; }
    public Set<String> filterTargets() { return filterTargetsUpper; }
    public boolean hasCustomFilterTargets() { return hasCustomFilterTargets; }
    public JobBehaviorSpec behavior() { return behavior; }
    public Set<String> allowedTools() { return allowedTools; }
    public int hungerCost() { return hungerCost; }

    public int resolveHungerCost(int globalDefault) {
        return hungerCost >= 0 ? hungerCost : Math.max(0, globalDefault);
    }

    public boolean allowsIdleHeadLook() {
        if (baseModel.idleHeadLook() != null) {
            return baseModel.idleHeadLook();
        }
        var found = com.aether.minions.job.JobRegistry.defaults().find(strategy);
        return found == null || found.allowsIdleHeadLook();
    }

    public String resolvedAnimationId() {
        if (baseModel.animationId() != null && !baseModel.animationId().isBlank()) {
            return baseModel.animationId();
        }
        return MinionAnimationSpec.defaultIdForStrategy(strategy);
    }

    public <T extends JobBehaviorSpec> T behaviorAs(Class<T> type, T fallback) {
        return type.isInstance(behavior) ? type.cast(behavior) : fallback;
    }

    public static String normalizeTargetKey(String raw) {
        String trimmed = raw.trim();
        return CustomBlockRegistry.hasPrefix(trimmed)
            ? trimmed.toLowerCase(Locale.ROOT)
            : trimmed.toUpperCase(Locale.ROOT);
    }

    public boolean isTargetAllowed(String targetNameUpper) {
        boolean inSet = filterTargetsUpper.contains(normalizeTargetKey(targetNameUpper));
        return filterMode.allows(inSet);
    }

    public boolean isBlockAllowed(Material vanillaMaterial, @Nullable String customBlockId) {
        if (customBlockId != null && !customBlockId.isBlank()) {
            boolean matchedCustom = filterTargetsUpper.contains(customBlockId.trim().toLowerCase(Locale.ROOT));
            if (matchedCustom) {
                return filterMode == FilterMode.WHITE_LIST;
            }
            return filterMode == FilterMode.BLACK_LIST;
        }
        return isTargetAllowed(vanillaMaterial.name());
    }

    public int expFor(String target) {
        if (target != null && !target.isBlank()) {
            Integer exact = expTableUpper.get(normalizeTargetKey(target));
            if (exact != null) return exact;
        }
        return expTableUpper.getOrDefault("DEFAULT", 1);
    }

    public int expFor(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) {
            Integer exact = expTableUpper.get(normalizeTargetKey(primary));
            if (exact != null) return exact;
        }
        if (fallback != null && !fallback.isBlank()) {
            Integer fb = expTableUpper.get(normalizeTargetKey(fallback));
            if (fb != null) return fb;
        }
        return expTableUpper.getOrDefault("DEFAULT", 1);
    }

    public int expFor(Material material) {
        return expFor(material, null);
    }

    public int expFor(Material material, @Nullable String customBlockId) {
        if (customBlockId != null && !customBlockId.isBlank()) {
            Integer custom = expTableUpper.get(customBlockId.trim().toLowerCase(Locale.ROOT));
            if (custom != null) return custom;
        }
        Integer exact = expTableUpper.get(material.name());
        if (exact != null) return exact;
        return expTableUpper.getOrDefault("DEFAULT", 1);
    }

    public JobLevelSpec levelConfig(int level) {
        Map.Entry<Integer, JobLevelSpec> floor = levels.floorEntry(level);
        if (floor != null) return floor.getValue();
        return levels.firstEntry().getValue();
    }

    public @Nullable JobLevelSpec nextLevelConfig(int currentLevel) {
        Map.Entry<Integer, JobLevelSpec> higher = levels.higherEntry(currentLevel);
        return higher != null ? higher.getValue() : null;
    }

    public int maxLevel() {
        return levels.lastKey();
    }

    public NavigableMap<Integer, JobLevelSpec> allLevels() {
        return levels;
    }

    public JobDefinition toDefinition(GuiItemSpec defaultPlaceItem) {
        return new JobDefinition(
            id,
            translatedName,
            customName,
            description,
            modelType(),
            shopPrice,
            showOnShop,
            feedMoneyPrice,
            placeItemOverride != null ? placeItemOverride : defaultPlaceItem,
            maxLevel()
        );
    }

    public static @Nullable JobSpec parse(String id, ConfigSection sec) {
        return parse(id, sec, MainConfig.BalanceSettings.DEFAULT);
    }

    public static @Nullable JobSpec parse(String id, ConfigSection sec, MainConfig.BalanceSettings balance) {
        if (sec == null || sec.isEmpty()) {
            return null;
        }
        MainConfig.BalanceSettings bal = balance != null ? balance : MainConfig.BalanceSettings.DEFAULT;
        String strategy = sec.getString("strategy", id).trim().toLowerCase(Locale.ROOT);
        String translated = sec.getString("display-name", sec.getString("translated-name", id));
        String customName = sec.getString("custom-name", translated);
        List<String> description = sec.getStringList("description");

        MinionModelSpec baseModel = MinionModelSpec.DEFAULT;
        if (sec.has("model") && sec.isSection("model")) {
            baseModel = baseModel.mergeWith(MinionModelSpec.parseOptional(sec.section("model")));
        }

        double shopPrice = Math.max(0.0, sec.getDouble("shop-price", 1000.0) * bal.shopPriceMultiplier());
        boolean showOnShop = sec.getBoolean("show-on-shop", true);
        double feedMoneyPrice = Math.max(0.0, sec.getDouble("feed-money-price", 50.0));

        GuiItemSpec placeItem = sec.has("place-item") ? MenuParser.parseDisplay(sec.section("place-item")) : null;
        ArmorSpec baseArmor = parseArmor(sec.section("armor"), true);
        ParticleSpec baseParticle = parseParticle(sec.section("particle"), ParticleSpec.DEFAULT);

        ConfigSection filterSec = sec.section("filter");
        String fModeRaw = filterSec.getString("mode", "BLACK_LIST");
        FilterMode filterMode = "WHITE_LIST".equalsIgnoreCase(fModeRaw.trim()) ? FilterMode.WHITE_LIST : FilterMode.BLACK_LIST;
        Set<String> targets = new HashSet<>();
        for (String t : filterSec.getStringList("targets")) {
            if (!t.isBlank()) targets.add(t.trim());
        }

        Map<String, Integer> expMap = new HashMap<>();
        ConfigSection expSec = sec.section("exp");
        for (String key : expSec.keys()) {
            int rawExp = Math.max(0, expSec.getInt(key, 1));
            int scaled = bal.expGainMultiplier() == 1.0 ? rawExp : (int) Math.round(rawExp * bal.expGainMultiplier());
            expMap.put(key.trim(), Math.max(0, scaled));
        }

        JobBehaviorSpec behavior = JobBehaviorSpec.parse(strategy, sec.section("behavior"));
        int hungerCost = sec.has("hunger-cost") ? Math.max(0, sec.getInt("hunger-cost", 1)) : -1;

        Set<String> allowedTools = new HashSet<>();
        for (String pattern : sec.getStringList("allowed-tools")) {
            if (pattern != null && !pattern.isBlank()) {
                allowedTools.add(pattern.trim().toUpperCase(Locale.ROOT));
            }
        }

        NavigableMap<Integer, JobLevelSpec> levels = buildLevels(sec, bal, baseModel, baseArmor, baseParticle);

        return new JobSpec(
            id, strategy, translated, customName, description, baseModel,
            shopPrice, showOnShop, feedMoneyPrice, placeItem, baseArmor, baseParticle,
            filterMode, targets, expMap, levels, behavior, hungerCost, allowedTools
        );
    }

    private static NavigableMap<Integer, JobLevelSpec> buildLevels(
        ConfigSection sec,
        MainConfig.BalanceSettings bal,
        MinionModelSpec baseModel,
        ArmorSpec baseArmor,
        ParticleSpec baseParticle
    ) {
        NavigableMap<Integer, JobLevelSpec> levels = new TreeMap<>();
        ConfigSection progSec = sec.section("progression");
        ConfigSection explicitLevels = sec.section("levels");

        int maxLevel = progSec.has("max-level")
            ? Math.max(1, Math.min(100, progSec.getInt("max-level", 6)))
            : detectMaxExplicitLevel(explicitLevels, 4);

        MathEngine.CompiledMathExpression actionExpr = compileFormula(progSec, "action-ticks", "max(10, round(80 - (level - 1) * 10))");
        MathEngine.CompiledMathExpression moveExpr = compileFormula(progSec, "move-ticks", "20");
        MathEngine.CompiledMathExpression talkExpr = compileFormula(progSec, "talk-ticks", "400");
        MathEngine.CompiledMathExpression storageExpr = compileFormula(progSec, "max-storage", "round(128 * (1.5 ^ (level - 1)))");
        MathEngine.CompiledMathExpression hungerExpr = compileFormula(progSec, "max-hunger", "100 + (level - 1) * 35");
        MathEngine.CompiledMathExpression rangeExpr = compileFormula(progSec, "range", "min(8, 2 + floor(level / 2))");
        MathEngine.CompiledMathExpression priceExpr = compileFormula(progSec, "upgrade-price", "level == 1 ? 0 : round(1500 * (2 ^ (level - 2)))");
        MathEngine.CompiledMathExpression expChanceExpr = compileFormula(progSec, "drop-exp-chance", "min(100, 20 + level * 8)");
        MathEngine.CompiledMathExpression sellMulExpr = compileFormula(progSec, "sell-multiplier", "1.0 + (level - 1) * 0.05");
        MathEngine.CompiledMathExpression taxExpr = compileFormula(progSec, "tax-percent", "max(0, 8.0 - (level - 1) * 1.0)");

        ConfigSection overridesSec = progSec.section("overrides");

        // Cumulative state carried forward across levels for milestone overrides & appearance evolution
        GuiItemSpec cumHand = GuiItemSpec.simple("STONE_PICKAXE");
        boolean cumSmeltAbility = false;
        boolean cumSellAbility = false;
        boolean cumAutoSmelt = false;
        boolean cumAutoSell = false;
        MinionModelSpec cumModel = baseModel;
        ArmorSpec cumArmor = baseArmor;
        ParticleSpec cumParticle = baseParticle;

        for (int lvl = 1; lvl <= maxLevel; lvl++) {
            String lvlKey = String.valueOf(lvl);
            ConfigSection ov = overridesSec.has(lvlKey) ? overridesSec.section(lvlKey) : null;
            ConfigSection exp = explicitLevels.has(lvlKey) ? explicitLevels.section(lvlKey) : null;

            // Evaluate formula defaults
            int actionTicks = Math.max(1, (int) Math.round(eval(actionExpr, lvl, 60.0)));
            int moveTicks = Math.max(1, (int) Math.round(eval(moveExpr, lvl, 20.0)));
            int talkTicks = Math.max(20, (int) Math.round(eval(talkExpr, lvl, 400.0)));
            int maxStorage = Math.max(1, (int) Math.round(eval(storageExpr, lvl, 128.0)));
            int maxHunger = Math.max(1, (int) Math.round(eval(hungerExpr, lvl, 100.0)));
            int range = Math.max(1, Math.min(16, (int) Math.round(eval(rangeExpr, lvl, 2.0))));
            int upgradePrice = lvl == 1 ? 0 : Math.max(0, (int) Math.round(eval(priceExpr, lvl, 1000.0)));
            double dropExpChance = Math.max(0.0, Math.min(100.0, eval(expChanceExpr, lvl, 25.0)));
            double sellMul = Math.max(0.1, eval(sellMulExpr, lvl, 1.0));
            double taxPct = Math.max(0.0, Math.min(100.0, eval(taxExpr, lvl, 5.0)));

            boolean evolvedHere = false;
            // Apply milestone overrides (cumulative for abilities, hand tool, and appearance)
            for (ConfigSection layer : new ConfigSection[]{ov, exp}) {
                if (layer == null || layer.isEmpty()) continue;
                if (layer.has("action-ticks")) actionTicks = Math.max(1, layer.getInt("action-ticks", actionTicks));
                if (layer.has("move-ticks")) moveTicks = Math.max(1, layer.getInt("move-ticks", moveTicks));
                if (layer.has("talk-ticks")) talkTicks = Math.max(20, layer.getInt("talk-ticks", talkTicks));
                if (layer.has("max-storage")) maxStorage = Math.max(1, layer.getInt("max-storage", maxStorage));
                if (layer.has("max-hunger")) maxHunger = Math.max(1, layer.getInt("max-hunger", maxHunger));
                if (layer.has("range")) range = Math.max(1, Math.min(16, layer.getInt("range", range)));
                if (layer.has("upgrade-price")) upgradePrice = Math.max(0, layer.getInt("upgrade-price", upgradePrice));
                if (layer.has("drop-exp-chance")) dropExpChance = Math.max(0.0, Math.min(100.0, layer.getDouble("drop-exp-chance", dropExpChance)));
                if (layer.has("sell-multiplier")) sellMul = Math.max(0.1, layer.getDouble("sell-multiplier", sellMul));
                if (layer.has("tax-percent")) taxPct = Math.max(0.0, Math.min(100.0, layer.getDouble("tax-percent", taxPct)));

                if (layer.has("hand")) cumHand = MenuParser.parseDisplay(layer.section("hand"));
                if (layer.has("smelt-ability")) cumSmeltAbility = layer.getBoolean("smelt-ability", cumSmeltAbility);
                if (layer.has("sell-ability")) cumSellAbility = layer.getBoolean("sell-ability", cumSellAbility);
                if (layer.has("auto-smelt")) cumAutoSmelt = layer.getBoolean("auto-smelt", cumAutoSmelt);
                if (layer.has("auto-sell")) cumAutoSell = layer.getBoolean("auto-sell", cumAutoSell);

                if (layer.has("appearance") && layer.isSection("appearance")) {
                    ConfigSection appSec = layer.section("appearance");
                    MinionModelSpec modelPatch = MinionModelSpec.parseOptional(appSec.has("model") ? appSec.section("model") : appSec);
                    if (modelPatch != null) {
                        cumModel = cumModel.mergeWith(modelPatch);
                        evolvedHere = true;
                    }
                    if (appSec.has("armor") && appSec.isSection("armor")) {
                        ArmorSpec armorPatch = parseArmor(appSec.section("armor"), false);
                        cumArmor = cumArmor.mergeWith(armorPatch);
                        evolvedHere = true;
                    }
                    if (appSec.has("particle") && appSec.isSection("particle")) {
                        cumParticle = parseParticle(appSec.section("particle"), cumParticle);
                        evolvedHere = true;
                    }
                }
            }

            // Apply global balance multipliers cleanly
            int finalActionTicks = Math.max(1, (int) Math.round(actionTicks * bal.actionIntervalMultiplier()));
            int finalMaxStorage = Math.max(1, (int) Math.round(maxStorage * bal.storageCapacityMultiplier()));
            int finalMaxHunger = Math.max(1, (int) Math.round(maxHunger * bal.hungerCapacityMultiplier()));
            int finalUpgradePrice = lvl == 1 ? 0 : Math.max(0, (int) Math.round(upgradePrice * bal.upgradePriceMultiplier()));
            double finalSellMul = Math.max(0.05, sellMul * bal.sellRevenueMultiplier());

            LevelAppearanceStage stage = new LevelAppearanceStage(cumModel, cumArmor, cumParticle, lvl > 1 && evolvedHere);
            levels.put(lvl, new JobLevelSpec(
                lvl, finalActionTicks, moveTicks, talkTicks, finalMaxStorage, finalMaxHunger, range,
                finalUpgradePrice, cumHand, dropExpChance,
                cumSmeltAbility, cumSellAbility, cumAutoSmelt, cumAutoSell,
                finalSellMul, taxPct, stage
            ));
        }

        if (levels.isEmpty()) {
            LevelAppearanceStage stage = new LevelAppearanceStage(baseModel, baseArmor, baseParticle, false);
            levels.put(1, new JobLevelSpec(
                1, 60, 20, 400, 128, 100, 2, 0,
                GuiItemSpec.simple("IRON_PICKAXE"), 25.0, false, false, false, false, 1.0, 5.0, stage
            ));
        }
        return levels;
    }

    private static int detectMaxExplicitLevel(ConfigSection explicitLevels, int fallback) {
        int max = 0;
        for (String key : explicitLevels.keys()) {
            try {
                max = Math.max(max, Integer.parseInt(key.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        return max > 0 ? max : fallback;
    }

    private static MathEngine.CompiledMathExpression compileFormula(ConfigSection sec, String key, String defaultExpr) {
        String raw = sec.has(key) ? sec.getString(key, defaultExpr) : defaultExpr;
        if (raw == null || raw.isBlank()) raw = defaultExpr;
        try {
            return MathEngine.compileSafe(raw.trim(), "level");
        } catch (Throwable ignored) {
            return MathEngine.compileSafe(defaultExpr, "level");
        }
    }

    private static double eval(MathEngine.CompiledMathExpression expr, int level, double fallback) {
        try {
            double v = expr.evaluate((double) level);
            return Double.isFinite(v) ? v : fallback;
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static ArmorSpec parseArmor(ConfigSection sec, boolean fillDefaults) {
        GuiItemSpec helmet = sec.has("helmet")
            ? MenuParser.parseDisplay(sec.section("helmet"))
            : (fillDefaults ? new GuiItemSpec(
                "PLAYER_HEAD", 1, null, List.of(), false, false, null, "mirror", null, List.of(), null,
                Map.of(), null, null, null, null, null, false, null, null, null,
                List.of(), List.of(), List.of(), List.of(), List.of()
            ) : null);
        GuiItemSpec chest = sec.has("chestplate")
            ? MenuParser.parseDisplay(sec.section("chestplate"))
            : (fillDefaults ? GuiItemSpec.simple("LEATHER_CHESTPLATE") : null);
        GuiItemSpec legs = sec.has("leggings")
            ? MenuParser.parseDisplay(sec.section("leggings"))
            : (fillDefaults ? GuiItemSpec.simple("LEATHER_LEGGINGS") : null);
        GuiItemSpec boots = sec.has("boots")
            ? MenuParser.parseDisplay(sec.section("boots"))
            : (fillDefaults ? GuiItemSpec.simple("LEATHER_BOOTS") : null);
        GuiItemSpec offHand = sec.has("off-hand") ? MenuParser.parseDisplay(sec.section("off-hand")) : null;

        String globalColor = sec.has("color") ? sec.getString("color", null) : null;
        if (globalColor != null && !globalColor.isBlank()) {
            String c = globalColor.trim();
            if (chest != null) chest = chest.withColorIfMissing(c);
            if (legs != null) legs = legs.withColorIfMissing(c);
            if (boots != null) boots = boots.withColorIfMissing(c);
        }
        return new ArmorSpec(helmet, chest, legs, boots, offHand);
    }

    private static ParticleSpec parseParticle(ConfigSection sec, ParticleSpec fallback) {
        if (sec == null || sec.isEmpty()) {
            return fallback;
        }
        return new ParticleSpec(
            sec.getString("type", fallback.type()),
            Math.max(0.0, Math.min(100.0, sec.getDouble("chance", fallback.chancePercent()))),
            Math.max(1, Math.min(32, sec.getInt("count", fallback.count())))
        );
    }
}
