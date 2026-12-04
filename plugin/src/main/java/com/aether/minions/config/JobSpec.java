package com.aether.minions.config;

import com.aether.config.view.ConfigSection;
import com.aether.item.CustomBlockRegistry;
import com.aether.item.GuiItemSpec;
import com.aether.gui.menu.MenuParser;
import com.aether.hook.skin.SkinSource;
import com.aether.minions.api.job.JobDefinition;
import com.aether.minions.api.model.EntityModelType;
import com.aether.minions.api.model.FilterMode;
import org.bukkit.Material;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

/**
 * Compiled job definition parsed declaratively from {@code jobs/*.yml} via {@code aether-config}.
 * Decouples configuration file ID from its underlying {@code JobStrategy} implementation.
 */
public final class JobSpec {

    public record ArmorSpec(
        GuiItemSpec helmet,
        GuiItemSpec chestplate,
        GuiItemSpec leggings,
        GuiItemSpec boots
    ) {
    }

    public record ParticleSpec(String type, double chancePercent, int count) {
    }

    public record FishLoot(Material material, double weight, int minAmount, int maxAmount, boolean treasure) {
    }

    public record GeneratorLoot(@Nullable Material material, @Nullable String customBlockSpec, double weight) {
        public GeneratorLoot(Material material, double weight) {
            this(material, null, weight);
        }

        public boolean isCustomBlock() {
            return customBlockSpec != null && !customBlockSpec.isBlank();
        }
    }

    public record HealerEffectSpec(String potionEffect, int minLevel, int durationTicks, int amplifier) {
    }

    public record SpawnerMobSpec(String entityType, double weight, int count) {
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
        double taxPercent
    ) {
    }

    public record JobExtras(
        int maxTreeHeight,
        boolean plantSaplings,
        boolean collectLogs,
        boolean collectLeaves,
        EnumSet<Material> extraLogs,
        EnumSet<Material> extraLeaves,
        FilterMode soilFilterMode,
        Set<String> soilTargets,
        int waterSearchX,
        int waterSearchY,
        int waterSearchZ,
        List<FishLoot> fishLoot,
        double slayerDamage,
        boolean actLikePlayer,
        boolean sellerNotify,
        double sellerMinNotifyMoney,
        String minerScanMode,
        int minerYOffset,
        int minerPlaneHeight,
        int leafExtraRange,
        boolean harvestTallCrops,
        boolean tillSoil,
        boolean replantCrops,
        double fisherLuckBonusPerLevel,
        boolean fisherScaleWithTool,
        boolean slayerScaleWithTool,
        int slayerMaxTargetsPerTick,
        int collectorMaxItemsPerCycle,
        long collectorOverflowCooldownMs,
        String feederMode,
        int feederFixedAmount,
        boolean feederFeedOtherFeeders,
        @Nullable String offlineSampleMaterial,
        int generatorMaxRange,
        double healerMinRange,
        double healerBaseAmount,
        double healerLevelStep,
        int healerFoodRestore,
        int spawnerMaxNearbyMobs,
        int spawnerMaxRange,
        int farmerTallCropMaxHeight,
        double fisherTreasureLuckFactor,
        List<GeneratorLoot> generatorLoot,
        int generatorYOffset,
        List<HealerEffectSpec> healerEffects,
        String healerTargetMode,
        List<SpawnerMobSpec> spawnerMobs,
        int spawnerSpawnCount,
        boolean spawnerBaby,
        boolean spawnerNoAi,
        boolean spawnerRequireDarkness,
        int spawnerMaxLightLevel,
        Set<Material> fisherLiquids,
        boolean hydrateFarmland,
        int sweetBerryMin,
        int sweetBerryMax,
        int minerPlaneWidth,
        int minerMaxBlocksPerCycle,
        Map<Material, Material> extraSaplings,
        Set<String> extraCustomLogs,
        Set<String> extraCustomLeaves,
        Map<String, String> extraCustomSaplings,
        boolean slayerProtectNamed,
        boolean slayerProtectTamed,
        boolean slayerProtectVillagers
    ) {
        public static final List<Material> DEFAULT_GENERATOR_RESOURCES = List.of(
            Material.COBBLESTONE,
            Material.COAL_ORE,
            Material.IRON_ORE,
            Material.COPPER_ORE,
            Material.GOLD_ORE
        );

        public static final JobExtras DEFAULTS = new JobExtras(
            12, true, true, true,
            EnumSet.noneOf(Material.class), EnumSet.noneOf(Material.class),
            FilterMode.WHITE_LIST, Set.of("DIRT", "GRASS_BLOCK", "PODZOL", "MYCELIUM"),
            3, 2, 3,
            List.of(
                new FishLoot(Material.COD, 55.0, 1, 2, false),
                new FishLoot(Material.SALMON, 28.0, 1, 1, false),
                new FishLoot(Material.TROPICAL_FISH, 10.0, 1, 1, false),
                new FishLoot(Material.PUFFERFISH, 7.0, 1, 1, false)
            ),
            20.0, true, true, 50.0,
            "LINE", 0, 3,
            2, true, true, true,
            1.0, true,
            true, 6,
            576, 10_000L,
            "FIXED", 0, false,
            null,
            4,
            2.0, 2.0, 1.0, 2,
            12, 6,
            3, 0.04,
            List.of(), -1,
            List.of(), "OWNER_TRUSTED",
            List.of(), 1, false, false, false, 7,
            Set.of(Material.WATER),
            true, 2, 3,
            3, 0,
            Map.of(),
            Set.of(), Set.of(), Map.of(),
            false, false, false
        );
    }

    private final String id;
    private final String strategy;
    private final String translatedName;
    private final String customName;
    private final EntityModelType modelType;
    private final @Nullable SkinSource playerSkin;
    private final double shopPrice;
    private final boolean showOnShop;
    private final double feedMoneyPrice;
    private final @Nullable GuiItemSpec placeItemOverride;
    private final ArmorSpec armor;
    private final ParticleSpec particle;
    private final FilterMode filterMode;
    private final Set<String> filterTargetsUpper;
    private final boolean hasCustomFilterTargets;
    private final Map<String, Integer> expTableUpper;
    private final NavigableMap<Integer, JobLevelSpec> levels;
    private final JobExtras extras;
    private final com.aether.minions.packet.AnimationStyle animationStyle;
    private final @Nullable MinionPoseSpec restingPose;
    private final boolean allowsIdleHeadLook;
    private final int hungerCost;
    private final Set<String> allowedTools;

    public JobSpec(
        String id,
        String strategy,
        String translatedName,
        String customName,
        EntityModelType modelType,
        @Nullable SkinSource playerSkin,
        double shopPrice,
        boolean showOnShop,
        double feedMoneyPrice,
        @Nullable GuiItemSpec placeItemOverride,
        ArmorSpec armor,
        ParticleSpec particle,
        FilterMode filterMode,
        Set<String> filterTargetsUpper,
        Map<String, Integer> expTableUpper,
        NavigableMap<Integer, JobLevelSpec> levels,
        JobExtras extras,
        com.aether.minions.packet.AnimationStyle animationStyle,
        @Nullable MinionPoseSpec restingPose,
        boolean allowsIdleHeadLook,
        int hungerCost,
        Set<String> allowedTools
    ) {
        this.id = id.toLowerCase(Locale.ROOT);
        this.strategy = strategy.toLowerCase(Locale.ROOT);
        this.translatedName = translatedName;
        this.customName = customName;
        this.modelType = modelType;
        this.playerSkin = playerSkin;
        this.shopPrice = shopPrice;
        this.showOnShop = showOnShop;
        this.feedMoneyPrice = feedMoneyPrice;
        this.placeItemOverride = placeItemOverride;
        this.armor = armor;
        this.particle = particle;
        this.filterMode = filterMode;
        Set<String> normalizedTargets = new HashSet<>(filterTargetsUpper.size());
        boolean anyCustom = false;
        for (String target : filterTargetsUpper) {
            if (target == null || target.isBlank()) {
                continue;
            }
            String norm = normalizeTargetKey(target);
            normalizedTargets.add(norm);
            if (norm.indexOf(':') > 0) {
                anyCustom = true;
            }
        }
        this.filterTargetsUpper = Set.copyOf(normalizedTargets);
        this.hasCustomFilterTargets = anyCustom;
        Map<String, Integer> normalizedExp = new HashMap<>(expTableUpper.size());
        for (Map.Entry<String, Integer> entry : expTableUpper.entrySet()) {
            if (entry.getKey() != null && !entry.getKey().isBlank() && entry.getValue() != null) {
                normalizedExp.put(normalizeTargetKey(entry.getKey()), entry.getValue());
            }
        }
        this.expTableUpper = Map.copyOf(normalizedExp);
        this.levels = Collections.unmodifiableNavigableMap(new TreeMap<>(levels));
        this.extras = extras;
        this.animationStyle = animationStyle != null
            ? animationStyle
            : com.aether.minions.packet.AnimationStyle.fromStrategy(strategy);
        this.restingPose = restingPose;
        this.allowsIdleHeadLook = allowsIdleHeadLook;
        this.hungerCost = hungerCost;
        this.allowedTools = allowedTools != null ? Set.copyOf(allowedTools) : Set.of();
    }

    public Set<String> allowedTools() {
        return allowedTools;
    }

    public boolean allowsIdleHeadLook() {
        return allowsIdleHeadLook;
    }

    public int hungerCost() {
        return hungerCost;
    }

    public int resolveHungerCost(int globalDefault) {
        return hungerCost >= 0 ? hungerCost : Math.max(0, globalDefault);
    }

    public static boolean hasSellAbility(@Nullable JobSpec job, @Nullable com.aether.minions.api.model.MinionSnapshot snap) {
        if (snap == null) {
            return false;
        }
        if (job != null && job.levelConfig(snap.level()).sellAbility()) {
            return true;
        }
        return com.aether.minions.job.UpgradeModuleService.hasActiveModule(
            snap,
            com.aether.minions.job.UpgradeModuleService.ModuleType.AUTO_SELLER
        );
    }

    public String id() {
        return id;
    }

    public String strategy() {
        return strategy;
    }

    public com.aether.minions.packet.AnimationStyle animationStyle() {
        return animationStyle;
    }

    public @Nullable MinionPoseSpec restingPose() {
        return restingPose;
    }

    public String translatedName() {
        return translatedName;
    }

    public String customName() {
        return customName;
    }

    public EntityModelType modelType() {
        return modelType;
    }

    public @Nullable SkinSource playerSkin() {
        return playerSkin;
    }

    public double shopPrice() {
        return shopPrice;
    }

    public boolean showOnShop() {
        return showOnShop;
    }

    public double feedMoneyPrice() {
        return feedMoneyPrice;
    }

    public @Nullable GuiItemSpec placeItemOverride() {
        return placeItemOverride;
    }

    public ArmorSpec armor() {
        return armor;
    }

    public ParticleSpec particle() {
        return particle;
    }

    public FilterMode filterMode() {
        return filterMode;
    }

    public Set<String> filterTargets() {
        return filterTargetsUpper;
    }

    public boolean hasCustomFilterTargets() {
        return hasCustomFilterTargets;
    }

    public static String normalizeTargetKey(String raw) {
        String trimmed = raw.trim();
        if (trimmed.regionMatches(true, 0, "ce:", 0, 3)) {
            return "CRAFTENGINE:" + trimmed.substring(3).trim().toUpperCase(Locale.ROOT);
        }
        if (trimmed.regionMatches(true, 0, "ia:", 0, 3)) {
            return "ITEMSADDER:" + trimmed.substring(3).trim().toUpperCase(Locale.ROOT);
        }
        return trimmed.toUpperCase(Locale.ROOT);
    }

    public boolean isTargetAllowed(String targetName) {
        boolean matched = filterTargetsUpper.contains(normalizeTargetKey(targetName));
        return filterMode.allows(matched);
    }

    public boolean isBlockAllowed(Material material, @Nullable String customBlockId) {
        if (customBlockId != null && !customBlockId.isBlank()) {
            String normCustom = normalizeTargetKey(customBlockId);
            boolean customMatched = filterTargetsUpper.contains(normCustom);
            if (filterMode == FilterMode.WHITE_LIST) {
                return customMatched;
            }
            return !customMatched && !filterTargetsUpper.contains(material.name());
        }
        return isTargetAllowed(material.name());
    }

    public int expFor(String key) {
        return expFor(key, null);
    }

    public int expFor(@Nullable String key, @Nullable String fallbackKey) {
        if (key != null) {
            Integer specific = expTableUpper.get(normalizeTargetKey(key));
            if (specific != null) {
                return specific;
            }
        }
        if (fallbackKey != null) {
            Integer fallback = expTableUpper.get(normalizeTargetKey(fallbackKey));
            if (fallback != null) {
                return fallback;
            }
        }
        return expTableUpper.getOrDefault("DEFAULT", 1);
    }

    public JobLevelSpec levelConfig(int level) {
        JobLevelSpec exact = levels.get(level);
        if (exact != null) {
            return exact;
        }
        Map.Entry<Integer, JobLevelSpec> floor = levels.floorEntry(level);
        if (floor != null) {
            return floor.getValue();
        }
        return levels.firstEntry().getValue();
    }

    public @Nullable JobLevelSpec nextLevelConfig(int currentLevel) {
        Map.Entry<Integer, JobLevelSpec> higher = levels.higherEntry(currentLevel);
        return higher != null ? higher.getValue() : null;
    }

    public int maxLevel() {
        return levels.lastKey();
    }

    public JobExtras extras() {
        return extras;
    }

    public JobDefinition toDefinition(GuiItemSpec fallbackPlaceItem) {
        return new JobDefinition(
            id,
            translatedName,
            customName,
            modelType,
            shopPrice,
            showOnShop,
            feedMoneyPrice,
            placeItemOverride != null ? placeItemOverride : fallbackPlaceItem,
            maxLevel()
        );
    }

    public static @Nullable JobSpec parse(String id, ConfigSection sec) {
        if (sec == null || sec.isEmpty()) {
            return null;
        }
        String strategy = sec.getString("strategy", id).trim().toLowerCase(Locale.ROOT);
        String translated = sec.getString("translated-name", id);
        String customName = sec.getString("custom-name", translated);
        String modelRaw = sec.getString("model-type", "ARMOR_STAND");
        EntityModelType modelType = "PLAYER".equalsIgnoreCase(modelRaw.trim())
            ? EntityModelType.PLAYER
            : EntityModelType.ARMOR_STAND;
        SkinSource playerSkin = sec.has("player-skin") ? SkinSource.parse(sec.getString("player-skin", null)) : SkinSource.MIRROR;
        double shopPrice = sec.getDouble("shop-price", 1000.0);
        boolean showOnShop = sec.getBoolean("show-on-shop", true);
        double feedMoneyPrice = sec.getDouble("feed-money-price", 50.0);

        GuiItemSpec placeItem = sec.has("place-item")
            ? MenuParser.parseDisplay(sec.section("place-item"))
            : null;

        ArmorSpec armor = parseArmor(sec.section("armor"));
        ParticleSpec particle = parseParticle(sec.section("particle"));

        ConfigSection filterSec = sec.section("filter");
        String fModeRaw = filterSec.getString("mode", "BLACK_LIST");
        FilterMode filterMode = "WHITE_LIST".equalsIgnoreCase(fModeRaw.trim()) ? FilterMode.WHITE_LIST : FilterMode.BLACK_LIST;
        Set<String> targets = new HashSet<>();
        for (String t : filterSec.getStringList("targets")) {
            if (!t.isBlank()) {
                targets.add(t.trim().toUpperCase(Locale.ROOT));
            }
        }

        Map<String, Integer> expMap = new HashMap<>();
        ConfigSection expSec = sec.section("exp");
        for (String key : expSec.keys()) {
            expMap.put(key.trim().toUpperCase(Locale.ROOT), Math.max(0, expSec.getInt(key, 1)));
        }

        NavigableMap<Integer, JobLevelSpec> levels = new TreeMap<>();
        ConfigSection lvSec = sec.section("levels");
        for (String key : lvSec.keys()) {
            int lvl;
            try {
                lvl = Integer.parseInt(key.trim());
            } catch (NumberFormatException ignored) {
                continue;
            }
            ConfigSection entry = lvSec.section(key);
            GuiItemSpec handTool = entry.has("hand")
                ? MenuParser.parseDisplay(entry.section("hand"))
                : GuiItemSpec.simple("WOODEN_PICKAXE");
            levels.put(lvl, new JobLevelSpec(
                lvl,
                Math.max(1, entry.getInt("action-ticks", 80)),
                Math.max(1, entry.getInt("move-ticks", 4)),
                Math.max(20, entry.getInt("talk-ticks", 400)),
                Math.max(1, entry.getInt("max-storage", 64)),
                Math.max(1, entry.getInt("max-hunger", 100)),
                Math.max(1, Math.min(16, entry.getInt("range", 2))),
                Math.max(0, entry.getInt("upgrade-price", 1000)),
                handTool,
                Math.max(0.0, entry.getDouble("drop-exp-chance", 25.0)),
                entry.getBoolean("smelt-ability", false),
                entry.getBoolean("sell-ability", false),
                entry.getBoolean("auto-smelt", false),
                entry.getBoolean("auto-sell", false),
                Math.max(0.1, entry.getDouble("sell-multiplier", 1.0)),
                Math.max(0.0, Math.min(100.0, entry.getDouble("tax-percent", 5.0)))
            ));
        }

        if (levels.isEmpty()) {
            levels.put(1, new JobLevelSpec(
                1, 80, 4, 400, 64, 100, 2, 1000,
                GuiItemSpec.simple("IRON_PICKAXE"),
                25.0, false, false, false, false, 1.0, 5.0
            ));
        }

        JobExtras extras = parseExtras(sec.section("extras"));
        com.aether.minions.packet.AnimationStyle animStyle = com.aether.minions.packet.AnimationStyle.fromStrategy(strategy);
        if (sec.has("animation-style")) {
            try {
                animStyle = com.aether.minions.packet.AnimationStyle.valueOf(
                    sec.getString("animation-style", animStyle.name()).trim().toUpperCase(Locale.ROOT).replace('-', '_')
                );
            } catch (IllegalArgumentException ignored) {
            }
        }
        MinionPoseSpec restingPose = sec.has("pose") ? MinionPoseSpec.parseOptional(sec.section("pose")) : null;
        boolean allowsIdleHeadLook = sec.getBoolean("allows-idle-head-look", !"miner".equalsIgnoreCase(strategy));
        int hungerCost = sec.has("hunger-cost") ? Math.max(0, sec.getInt("hunger-cost", 1)) : -1;
        Set<String> allowedTools = new HashSet<>();
        List<String> rawTools = sec.getStringList("allowed-tools");
        if (rawTools.isEmpty()) {
            rawTools = sec.section("extras").getStringList("allowed-tools");
        }
        for (String toolPattern : rawTools) {
            if (toolPattern != null && !toolPattern.isBlank()) {
                allowedTools.add(toolPattern.trim().toUpperCase(Locale.ROOT));
            }
        }
        return new JobSpec(
            id, strategy, translated, customName, modelType, playerSkin,
            shopPrice, showOnShop, feedMoneyPrice, placeItem, armor, particle,
            filterMode, targets, expMap, levels, extras, animStyle, restingPose,
            allowsIdleHeadLook, hungerCost, allowedTools
        );
    }

    private static ArmorSpec parseArmor(ConfigSection sec) {
        GuiItemSpec helmet = sec.has("helmet")
            ? MenuParser.parseDisplay(sec.section("helmet"))
            : new GuiItemSpec(
                "PLAYER_HEAD", 1, null, List.of(), false, false, null, null, "mirror", null, List.of(), null,
                Map.of(), null, null, null, null, null, false, null, null, null,
                List.of(), List.of(), List.of(), List.of(), List.of()
            );
        GuiItemSpec chest = sec.has("chestplate")
            ? MenuParser.parseDisplay(sec.section("chestplate"))
            : GuiItemSpec.simple("LEATHER_CHESTPLATE");
        GuiItemSpec legs = sec.has("leggings")
            ? MenuParser.parseDisplay(sec.section("leggings"))
            : GuiItemSpec.simple("LEATHER_LEGGINGS");
        GuiItemSpec boots = sec.has("boots")
            ? MenuParser.parseDisplay(sec.section("boots"))
            : GuiItemSpec.simple("LEATHER_BOOTS");
        String globalColor = sec.has("color") ? sec.getString("color", null) : null;
        if (globalColor != null && !globalColor.isBlank()) {
            chest = chest.withColorIfMissing(globalColor.trim());
            legs = legs.withColorIfMissing(globalColor.trim());
            boots = boots.withColorIfMissing(globalColor.trim());
        }
        return new ArmorSpec(helmet, chest, legs, boots);
    }

    private static ParticleSpec parseParticle(ConfigSection sec) {
        return new ParticleSpec(
            sec.getString("type", "HAPPY_VILLAGER"),
            Math.max(0.0, Math.min(100.0, sec.getDouble("chance", 60.0))),
            Math.max(1, Math.min(32, sec.getInt("count", 2)))
        );
    }

    private static JobExtras parseExtras(ConfigSection sec) {
        if (sec.isEmpty()) {
            return JobExtras.DEFAULTS;
        }
        EnumSet<Material> extraLogs = EnumSet.noneOf(Material.class);
        Set<String> extraCustomLogs = new HashSet<>();
        for (String name : sec.getStringList("extra-logs")) {
            String trimmed = name.trim();
            if (CustomBlockRegistry.hasPrefix(trimmed)) {
                extraCustomLogs.add(normalizeTargetKey(trimmed));
            } else {
                Material m = Material.matchMaterial(trimmed);
                if (m != null) extraLogs.add(m);
            }
        }
        EnumSet<Material> extraLeaves = EnumSet.noneOf(Material.class);
        Set<String> extraCustomLeaves = new HashSet<>();
        for (String name : sec.getStringList("extra-leaves")) {
            String trimmed = name.trim();
            if (CustomBlockRegistry.hasPrefix(trimmed)) {
                extraCustomLeaves.add(normalizeTargetKey(trimmed));
            } else {
                Material m = Material.matchMaterial(trimmed);
                if (m != null) extraLeaves.add(m);
            }
        }

        ConfigSection soilSec = sec.section("soil-filter");
        FilterMode soilMode = "BLACK_LIST".equalsIgnoreCase(soilSec.getString("mode", "WHITE_LIST"))
            ? FilterMode.BLACK_LIST : FilterMode.WHITE_LIST;
        Set<String> soilTargets = new HashSet<>();
        List<String> soilList = soilSec.getStringList("targets");
        if (soilList.isEmpty()) {
            soilTargets.addAll(JobExtras.DEFAULTS.soilTargets());
        } else {
            soilList.forEach(s -> soilTargets.add(s.trim().toUpperCase(Locale.ROOT)));
        }

        List<FishLoot> loot = new ArrayList<>();
        for (ConfigSection itemSec : sec.getSectionList("fish-loot")) {
            Material mat = Material.matchMaterial(itemSec.getString("material", "COD").trim());
            if (mat != null) {
                loot.add(new FishLoot(
                    mat,
                    Math.max(0.01, itemSec.getDouble("chance", 10.0)),
                    Math.max(1, itemSec.getInt("min-amount", 1)),
                    Math.max(1, itemSec.getInt("max-amount", 1)),
                    itemSec.getBoolean("treasure", false)
                ));
            }
        }
        if (loot.isEmpty()) {
            loot = JobExtras.DEFAULTS.fishLoot();
        }

        List<GeneratorLoot> generatorLoot = new ArrayList<>();
        for (ConfigSection itemSec : sec.getSectionList("generator-loot")) {
            String rawMat = itemSec.getString("material", "").trim();
            if (rawMat.isEmpty()) {
                continue;
            }
            double weight = itemSec.has("weight")
                ? itemSec.getDouble("weight", 1.0)
                : itemSec.getDouble("chance", 1.0);
            if (CustomBlockRegistry.hasPrefix(rawMat)) {
                generatorLoot.add(new GeneratorLoot(null, rawMat, Math.max(0.01, weight)));
                continue;
            }
            Material mat = Material.matchMaterial(rawMat);
            if (mat != null
                && mat != Material.AIR
                && mat != Material.CAVE_AIR
                && mat != Material.VOID_AIR
                && (org.bukkit.Bukkit.getServer() == null || mat.isBlock())) {
                generatorLoot.add(new GeneratorLoot(mat, Math.max(0.01, weight)));
            }
        }

        List<HealerEffectSpec> healerEffects = new ArrayList<>();
        for (ConfigSection effSec : sec.getSectionList("healer-effects")) {
            String rawEff = effSec.getString("effect", effSec.getString("type", "")).trim();
            if (rawEff.isBlank()) {
                continue;
            }
            int minLvl = Math.max(1, effSec.getInt("min-level", 1));
            int durTicks = effSec.has("duration-ticks")
                ? Math.max(0, effSec.getInt("duration-ticks", 100))
                : Math.max(0, effSec.getInt("duration", 100));
            int amp = Math.max(0, Math.min(10, effSec.getInt("amplifier", 0)));
            if (durTicks > 0) {
                healerEffects.add(new HealerEffectSpec(rawEff.toUpperCase(Locale.ROOT), minLvl, durTicks, amp));
            }
        }

        int spawnerSpawnCount = Math.max(1, Math.min(16, sec.getInt("spawner-spawn-count", 1)));
        List<SpawnerMobSpec> spawnerMobs = new ArrayList<>();
        for (ConfigSection mobSec : sec.getSectionList("spawner-mobs")) {
            String rawType = mobSec.getString("type", mobSec.getString("mob", mobSec.getString("entity", ""))).trim();
            if (rawType.isBlank()) {
                continue;
            }
            double weight = mobSec.has("weight")
                ? mobSec.getDouble("weight", 1.0)
                : mobSec.getDouble("chance", 1.0);
            int count = Math.max(1, Math.min(16, mobSec.getInt("count", spawnerSpawnCount)));
            spawnerMobs.add(new SpawnerMobSpec(rawType.toUpperCase(Locale.ROOT), Math.max(0.01, weight), count));
        }

        EnumSet<Material> fisherLiquids = EnumSet.noneOf(Material.class);
        for (String rawLiquid : sec.getStringList("fisher-liquids")) {
            Material m = Material.matchMaterial(rawLiquid.trim());
            if (m != null && m != Material.AIR && m != Material.CAVE_AIR && m != Material.VOID_AIR) {
                fisherLiquids.add(m);
            }
        }
        if (fisherLiquids.isEmpty()) {
            fisherLiquids.add(Material.WATER);
        }

        int sweetBerryMin = Math.max(1, sec.getInt("sweet-berry-min", 2));
        int sweetBerryMax = Math.max(sweetBerryMin, sec.getInt("sweet-berry-max", Math.max(3, sweetBerryMin)));

        Map<Material, Material> extraSaplings = new HashMap<>();
        Map<String, String> extraCustomSaplings = new HashMap<>();
        ConfigSection sapSec = sec.section("extra-saplings");
        for (String key : sapSec.keys()) {
            String trimmedKey = key.trim();
            String rawVal = sapSec.getString(key, "").trim();
            if (rawVal.isEmpty()) {
                continue;
            }
            if (CustomBlockRegistry.hasPrefix(trimmedKey) || CustomBlockRegistry.hasPrefix(rawVal)) {
                extraCustomSaplings.put(normalizeTargetKey(trimmedKey), rawVal);
                continue;
            }
            Material logMat = Material.matchMaterial(trimmedKey);
            Material sapMat = Material.matchMaterial(rawVal);
            if (logMat != null && sapMat != null
                && sapMat != Material.AIR && sapMat != Material.CAVE_AIR && sapMat != Material.VOID_AIR) {
                extraSaplings.put(logMat, sapMat);
            }
        }

        return new JobExtras(
            Math.max(1, Math.min(48, sec.getInt("max-tree-height", 12))),
            sec.getBoolean("plant-saplings", true),
            sec.getBoolean("collect-logs", true),
            sec.getBoolean("collect-leaves", true),
            extraLogs,
            extraLeaves,
            soilMode,
            Set.copyOf(soilTargets),
            Math.max(1, Math.min(12, sec.getInt("water-search-x", 3))),
            Math.max(1, Math.min(8, sec.getInt("water-search-y", 2))),
            Math.max(1, Math.min(12, sec.getInt("water-search-z", 3))),
            List.copyOf(loot),
            Math.max(0.5, sec.getDouble("slayer-damage", 20.0)),
            sec.getBoolean("act-like-player", true),
            sec.getBoolean("seller-notify", true),
            Math.max(0.0, sec.getDouble("seller-min-notify", 50.0)),
            sec.getString("miner-scan-mode", "LINE").trim().toUpperCase(Locale.ROOT),
            Math.max(-4, Math.min(4, sec.getInt("miner-y-offset", 0))),
            Math.max(1, Math.min(5, sec.getInt("miner-plane-height", 3))),
            Math.max(0, Math.min(6, sec.getInt("leaf-extra-range", 2))),
            sec.getBoolean("harvest-tall-crops", true),
            sec.getBoolean("till-soil", true),
            sec.getBoolean("replant-crops", true),
            Math.max(0.0, sec.getDouble("fisher-luck-bonus-per-level", 1.0)),
            sec.getBoolean("fisher-scale-with-tool", true),
            sec.getBoolean("slayer-scale-with-tool", true),
            sec.getInt("slayer-max-targets-per-tick", 6),
            Math.max(1, sec.getInt("collector-max-items-per-cycle", 576)),
            Math.max(0L, sec.getInt("collector-overflow-cooldown-seconds", 10) * 1000L),
            sec.getString("feeder-mode", "FIXED").trim().toUpperCase(Locale.ROOT),
            Math.max(0, sec.getInt("feeder-fixed-amount", 0)),
            sec.getBoolean("feeder-feed-other-feeders", false),
            sec.getString("offline-sample-material", null),
            Math.max(1, Math.min(16, sec.getInt("generator-max-range", 4))),
            Math.max(0.5, sec.getDouble("healer-min-range", 2.0)),
            Math.max(0.0, sec.getDouble("healer-base-amount", 2.0)),
            Math.max(0.0, sec.getDouble("healer-level-step", 1.0)),
            Math.max(0, Math.min(20, sec.getInt("healer-food-restore", 2))),
            Math.max(1, Math.min(64, sec.getInt("spawner-max-nearby-mobs", 12))),
            Math.max(1, Math.min(16, sec.getInt("spawner-max-range", 6))),
            Math.max(1, Math.min(8, sec.getInt("farmer-tall-crop-max-height", 3))),
            Math.max(0.0, Math.min(0.25, sec.getDouble("fisher-treasure-luck-factor", 0.04))),
            List.copyOf(generatorLoot),
            Math.max(-8, Math.min(8, sec.getInt("generator-y-offset", -1))),
            List.copyOf(healerEffects),
            sec.getString("healer-target-mode", "OWNER_TRUSTED").trim().toUpperCase(Locale.ROOT),
            List.copyOf(spawnerMobs),
            spawnerSpawnCount,
            sec.getBoolean("spawner-baby", false),
            sec.getBoolean("spawner-no-ai", false),
            sec.getBoolean("spawner-require-darkness", false),
            Math.max(0, Math.min(15, sec.getInt("spawner-max-light-level", 7))),
            Set.copyOf(fisherLiquids),
            sec.getBoolean("hydrate-farmland", true),
            sweetBerryMin,
            sweetBerryMax,
            Math.max(1, Math.min(7, sec.getInt("miner-plane-width", 3))),
            Math.max(0, sec.getInt("miner-max-blocks-per-cycle", 0)),
            Map.copyOf(extraSaplings),
            Set.copyOf(extraCustomLogs),
            Set.copyOf(extraCustomLeaves),
            Map.copyOf(extraCustomSaplings),
            sec.getBoolean("slayer-protect-named", false),
            sec.getBoolean("slayer-protect-tamed", false),
            sec.getBoolean("slayer-protect-villagers", false)
        );
    }
}
