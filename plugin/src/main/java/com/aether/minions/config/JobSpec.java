package com.aether.minions.config;

import com.aether.config.view.ConfigSection;
import com.aether.minions.api.appearance.ItemTemplateSpec;
import com.aether.minions.api.appearance.SkinSource;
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
        ItemTemplateSpec helmet,
        ItemTemplateSpec chestplate,
        ItemTemplateSpec leggings,
        ItemTemplateSpec boots
    ) {
    }

    public record ParticleSpec(String type, double chancePercent, int count) {
    }

    public record FishLoot(Material material, double weight, int minAmount, int maxAmount) {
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
        ItemTemplateSpec handTool,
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
        boolean feederFeedOtherFeeders
    ) {
        public static final JobExtras DEFAULTS = new JobExtras(
            12, true, true, true,
            EnumSet.noneOf(Material.class), EnumSet.noneOf(Material.class),
            FilterMode.WHITE_LIST, Set.of("DIRT", "GRASS_BLOCK", "PODZOL", "MYCELIUM"),
            3, 2, 3,
            List.of(
                new FishLoot(Material.COD, 55.0, 1, 2),
                new FishLoot(Material.SALMON, 28.0, 1, 1),
                new FishLoot(Material.TROPICAL_FISH, 10.0, 1, 1),
                new FishLoot(Material.PUFFERFISH, 7.0, 1, 1)
            ),
            20.0, true, true, 50.0,
            "LINE", 0, 3,
            2, true, true, true,
            1.0, true,
            true, 6,
            576, 10_000L,
            "FIXED", 0, false
        );

        public JobExtras(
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
            double sellerMinNotifyMoney
        ) {
            this(
                maxTreeHeight, plantSaplings, collectLogs, collectLeaves,
                extraLogs, extraLeaves, soilFilterMode, soilTargets,
                waterSearchX, waterSearchY, waterSearchZ, fishLoot,
                slayerDamage, actLikePlayer, sellerNotify, sellerMinNotifyMoney,
                "LINE", 0, 3,
                2, true, true, true,
                1.0, true,
                true, 6,
                576, 10_000L,
                "FIXED", 0, false
            );
        }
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
    private final @Nullable ItemTemplateSpec placeItemOverride;
    private final ArmorSpec armor;
    private final ParticleSpec particle;
    private final FilterMode filterMode;
    private final Set<String> filterTargetsUpper;
    private final Map<String, Integer> expTableUpper;
    private final NavigableMap<Integer, JobLevelSpec> levels;
    private final JobExtras extras;
    private final com.aether.minions.packet.AnimationStyle animationStyle;
    private final @Nullable MinionPoseSpec restingPose;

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
        @Nullable ItemTemplateSpec placeItemOverride,
        ArmorSpec armor,
        ParticleSpec particle,
        FilterMode filterMode,
        Set<String> filterTargetsUpper,
        Map<String, Integer> expTableUpper,
        NavigableMap<Integer, JobLevelSpec> levels,
        JobExtras extras
    ) {
        this(
            id, strategy, translatedName, customName, modelType, playerSkin,
            shopPrice, showOnShop, feedMoneyPrice, placeItemOverride, armor, particle,
            filterMode, filterTargetsUpper, expTableUpper, levels, extras,
            com.aether.minions.packet.AnimationStyle.fromStrategy(strategy), null
        );
    }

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
        @Nullable ItemTemplateSpec placeItemOverride,
        ArmorSpec armor,
        ParticleSpec particle,
        FilterMode filterMode,
        Set<String> filterTargetsUpper,
        Map<String, Integer> expTableUpper,
        NavigableMap<Integer, JobLevelSpec> levels,
        JobExtras extras,
        com.aether.minions.packet.AnimationStyle animationStyle,
        @Nullable MinionPoseSpec restingPose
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
        this.filterTargetsUpper = Set.copyOf(filterTargetsUpper);
        this.expTableUpper = Map.copyOf(expTableUpper);
        this.levels = Collections.unmodifiableNavigableMap(new TreeMap<>(levels));
        this.extras = extras;
        this.animationStyle = animationStyle != null
            ? animationStyle
            : com.aether.minions.packet.AnimationStyle.fromStrategy(strategy);
        this.restingPose = restingPose;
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

    public @Nullable ItemTemplateSpec placeItemOverride() {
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

    public boolean isTargetAllowed(String targetName) {
        boolean matched = filterTargetsUpper.contains(targetName.toUpperCase(Locale.ROOT));
        return filterMode.allows(matched);
    }

    public int expFor(String key) {
        if (key != null) {
            Integer specific = expTableUpper.get(key.toUpperCase(Locale.ROOT));
            if (specific != null) {
                return specific;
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

    public JobDefinition toDefinition(ItemTemplateSpec fallbackPlaceItem) {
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

        ItemTemplateSpec placeItem = sec.has("place-item")
            ? MinionCodecs.parseItemSection(sec.section("place-item"), Material.PLAYER_HEAD)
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
            ItemTemplateSpec handTool = entry.has("hand")
                ? MinionCodecs.parseItemSection(entry.section("hand"), Material.WOODEN_PICKAXE)
                : ItemTemplateSpec.ofMaterial(Material.WOODEN_PICKAXE);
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
                ItemTemplateSpec.ofMaterial(Material.IRON_PICKAXE),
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
        return new JobSpec(
            id, strategy, translated, customName, modelType, playerSkin,
            shopPrice, showOnShop, feedMoneyPrice, placeItem, armor, particle,
            filterMode, targets, expMap, levels, extras, animStyle, restingPose
        );
    }

    private static ArmorSpec parseArmor(ConfigSection sec) {
        ItemTemplateSpec helmet = sec.has("helmet")
            ? MinionCodecs.parseItemSection(sec.section("helmet"), Material.PLAYER_HEAD)
            : new ItemTemplateSpec(Material.PLAYER_HEAD, 0, null, Map.of(), null, List.of(), SkinSource.MIRROR);
        ItemTemplateSpec chest = sec.has("chestplate")
            ? MinionCodecs.parseItemSection(sec.section("chestplate"), Material.LEATHER_CHESTPLATE)
            : ItemTemplateSpec.ofMaterial(Material.LEATHER_CHESTPLATE);
        ItemTemplateSpec legs = sec.has("leggings")
            ? MinionCodecs.parseItemSection(sec.section("leggings"), Material.LEATHER_LEGGINGS)
            : ItemTemplateSpec.ofMaterial(Material.LEATHER_LEGGINGS);
        ItemTemplateSpec boots = sec.has("boots")
            ? MinionCodecs.parseItemSection(sec.section("boots"), Material.LEATHER_BOOTS)
            : ItemTemplateSpec.ofMaterial(Material.LEATHER_BOOTS);
        Integer globalRgb = sec.has("color") ? MinionCodecs.parseRgbOrNull(sec.getString("color", null)) : null;
        if (globalRgb != null) {
            chest = withColorIfMissing(chest, globalRgb);
            legs = withColorIfMissing(legs, globalRgb);
            boots = withColorIfMissing(boots, globalRgb);
        }
        return new ArmorSpec(helmet, chest, legs, boots);
    }

    private static ItemTemplateSpec withColorIfMissing(ItemTemplateSpec spec, int rgb) {
        if (spec.leatherColorRgb() != null) {
            return spec;
        }
        return new ItemTemplateSpec(
            spec.material(), spec.customModelData(), rgb,
            spec.enchantments(), spec.displayName(), spec.lore(), spec.skullSkin()
        );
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
        for (String name : sec.getStringList("extra-logs")) {
            Material m = Material.matchMaterial(name.trim());
            if (m != null) extraLogs.add(m);
        }
        EnumSet<Material> extraLeaves = EnumSet.noneOf(Material.class);
        for (String name : sec.getStringList("extra-leaves")) {
            Material m = Material.matchMaterial(name.trim());
            if (m != null) extraLeaves.add(m);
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
                    Math.max(1, itemSec.getInt("max-amount", 1))
                ));
            }
        }
        if (loot.isEmpty()) {
            loot = JobExtras.DEFAULTS.fishLoot();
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
            sec.getBoolean("feeder-feed-other-feeders", false)
        );
    }
}
