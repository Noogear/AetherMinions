package com.aether.minions.config;

import com.aether.config.view.ConfigSection;
import com.aether.item.CustomBlockRegistry;
import com.aether.minions.api.model.FilterMode;
import com.aether.minions.job.JobRegistry;
import com.aether.minions.job.JobStrategy;
import com.aether.runtime.PaperMaterials;
import org.bukkit.Material;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Strongly-typed, per-strategy job behavior configuration replacing the monolithic 65-field {@code JobExtras}.
 */
public interface JobBehaviorSpec {

    @Nullable String offlineSampleMaterial();

    record MinerBehavior(
        String scanMode,
        int yOffset,
        int planeWidth,
        int planeHeight,
        int maxBlocksPerCycle,
        @Nullable String offlineSampleMaterial
    ) implements JobBehaviorSpec {
        public static final MinerBehavior DEFAULT = new MinerBehavior("LINE", 0, 3, 3, 0, null);
    }

    record LumberjackBehavior(
        int maxTreeHeight,
        int leafExtraRange,
        boolean plantSaplings,
        boolean collectLogs,
        boolean collectLeaves,
        FilterMode soilFilterMode,
        Set<String> soilTargets,
        EnumSet<Material> extraLogs,
        EnumSet<Material> extraLeaves,
        Map<Material, Material> extraSaplings,
        Set<String> extraCustomLogs,
        Set<String> extraCustomLeaves,
        Map<String, String> extraCustomSaplings,
        @Nullable String offlineSampleMaterial
    ) implements JobBehaviorSpec {
        public static final Set<String> DEFAULT_SOIL_TARGETS = Set.of(
            "DIRT", "GRASS_BLOCK", "PODZOL", "MYCELIUM", "MOSS_BLOCK", "ROOTED_DIRT", "MUD"
        );
        public static final LumberjackBehavior DEFAULT = new LumberjackBehavior(
            12, 2, true, true, true,
            FilterMode.WHITE_LIST, DEFAULT_SOIL_TARGETS,
            EnumSet.noneOf(Material.class), EnumSet.noneOf(Material.class),
            Map.of(), Set.of(), Set.of(), Map.of(), null
        );
    }

    record FarmerBehavior(
        FilterMode soilFilterMode,
        Set<String> soilTargets,
        boolean harvestTallCrops,
        int tallCropMaxHeight,
        Set<Material> tallCrops,
        boolean tillSoil,
        boolean replantCrops,
        boolean hydrateFarmland,
        int sweetBerryMin,
        int sweetBerryMax,
        @Nullable String offlineSampleMaterial
    ) implements JobBehaviorSpec {
        public static final Set<Material> DEFAULT_TALL_CROPS = Set.of(Material.SUGAR_CANE, Material.CACTUS, Material.BAMBOO);
        public static final FarmerBehavior DEFAULT = new FarmerBehavior(
            FilterMode.WHITE_LIST,
            Set.of("DIRT", "GRASS_BLOCK", "PODZOL", "MYCELIUM"),
            true, 3, DEFAULT_TALL_CROPS, true, true, true, 2, 3, null
        );
    }

    record FishLoot(Material material, double weight, int minAmount, int maxAmount, boolean treasure) {
    }

    record FisherBehavior(
        int waterSearchX,
        int waterSearchY,
        int waterSearchZ,
        int waterRescanTicks,
        Set<Material> liquids,
        List<FishLoot> loot,
        double luckBonusPerLevel,
        double treasureLuckFactor,
        boolean scaleWithTool,
        @Nullable String offlineSampleMaterial
    ) implements JobBehaviorSpec {
        public static final List<FishLoot> DEFAULT_LOOT = List.of(
            new FishLoot(Material.COD, 55.0, 1, 2, false),
            new FishLoot(Material.SALMON, 28.0, 1, 1, false),
            new FishLoot(Material.TROPICAL_FISH, 10.0, 1, 1, false),
            new FishLoot(Material.PUFFERFISH, 7.0, 1, 1, false)
        );
        public static final FisherBehavior DEFAULT = new FisherBehavior(
            3, 2, 3, 200, Set.of(Material.WATER), DEFAULT_LOOT, 1.0, 0.04, true, null
        );
    }

    record SlayerBehavior(
        double damage,
        boolean actLikePlayer,
        boolean scaleWithTool,
        int maxTargetsPerTick,
        boolean protectNamed,
        boolean protectTamed,
        boolean protectVillagers,
        @Nullable String offlineSampleMaterial
    ) implements JobBehaviorSpec {
        public static final SlayerBehavior DEFAULT = new SlayerBehavior(
            20.0, true, true, 6, false, false, false, null
        );
    }

    record FeederBehavior(
        String mode,
        int fixedAmount,
        boolean feedOtherFeeders,
        @Nullable String offlineSampleMaterial
    ) implements JobBehaviorSpec {
        public static final FeederBehavior DEFAULT = new FeederBehavior("FIXED", 0, false, null);
    }

    record CollectorBehavior(
        int maxItemsPerCycle,
        long overflowCooldownMs,
        @Nullable String offlineSampleMaterial
    ) implements JobBehaviorSpec {
        public static final CollectorBehavior DEFAULT = new CollectorBehavior(576, 10_000L, null);
    }

    record SellerBehavior(
        boolean notifyOwner,
        double minNotifyMoney,
        @Nullable String offlineSampleMaterial
    ) implements JobBehaviorSpec {
        public static final SellerBehavior DEFAULT = new SellerBehavior(true, 50.0, null);
    }

    record GeneratorLoot(
        @Nullable Material vanillaMaterial,
        @Nullable String customBlockId,
        double weight
    ) {
        public boolean isCustom() {
            return customBlockId != null && !customBlockId.isBlank();
        }
    }

    record GeneratorBehavior(
        int maxRange,
        int yOffset,
        List<GeneratorLoot> loot,
        @Nullable String offlineSampleMaterial
    ) implements JobBehaviorSpec {
        public static final List<Material> DEFAULT_RESOURCES = List.of(
            Material.COBBLESTONE, Material.COAL_ORE, Material.IRON_ORE, Material.COPPER_ORE, Material.GOLD_ORE
        );
        public static final GeneratorBehavior DEFAULT = new GeneratorBehavior(4, -1, List.of(), null);
    }

    record SpawnerMobSpec(String entityType, double weight, int count) {
    }

    record SpawnerBehavior(
        int maxNearbyMobs,
        int maxRange,
        List<SpawnerMobSpec> mobs,
        int spawnCount,
        boolean baby,
        boolean noAi,
        boolean requireDarkness,
        int maxLightLevel,
        @Nullable String offlineSampleMaterial
    ) implements JobBehaviorSpec {
        public static final SpawnerBehavior DEFAULT = new SpawnerBehavior(
            12, 6, List.of(), 1, false, false, false, 7, null
        );
    }

    record HealerEffectSpec(String potionEffect, int minLevel, int durationTicks, int amplifier) {
    }

    record HealerBehavior(
        double minRange,
        double baseAmount,
        double levelStep,
        int foodRestore,
        String targetMode,
        List<HealerEffectSpec> effects,
        @Nullable String offlineSampleMaterial
    ) implements JobBehaviorSpec {
        public static final HealerBehavior DEFAULT = new HealerBehavior(
            2.0, 2.0, 1.0, 2, "OWNER_TRUSTED", List.of(), null
        );
    }

    record GenericBehavior(@Nullable String offlineSampleMaterial) implements JobBehaviorSpec {
        public static final GenericBehavior DEFAULT = new GenericBehavior(null);
    }

    static JobBehaviorSpec parse(String strategyId, @Nullable ConfigSection sec) {
        JobStrategy strategy = JobRegistry.defaults().find(strategyId);
        if (strategy == null) {
            return parseGeneric(sec);
        }
        return (sec == null || sec.isEmpty()) ? strategy.defaultBehavior() : strategy.parseBehavior(sec);
    }

    static JobBehaviorSpec defaultFor(String strategyId) {
        JobStrategy strategy = JobRegistry.defaults().find(strategyId);
        return strategy != null ? strategy.defaultBehavior() : GenericBehavior.DEFAULT;
    }

    static GenericBehavior parseGeneric(@Nullable ConfigSection sec) {
        if (sec == null || sec.isEmpty()) return GenericBehavior.DEFAULT;
        return new GenericBehavior(blankToNull(sec.getString("offline-sample-material", null)));
    }

    static MinerBehavior parseMiner(ConfigSection sec) {
        String sample = blankToNull(sec.getString("offline-sample-material", null));
        return new MinerBehavior(
            sec.getString("scan-mode", "LINE").trim().toUpperCase(Locale.ROOT),
            Math.max(-4, Math.min(4, sec.getInt("y-offset", 0))),
            Math.max(1, Math.min(11, sec.getInt("plane-width", 3))),
            Math.max(1, Math.min(8, sec.getInt("plane-height", 3))),
            Math.max(0, Math.min(64, sec.getInt("max-blocks-per-cycle", 0))),
            sample
        );
    }

    static SlayerBehavior parseSlayer(ConfigSection sec) {
        String sample = blankToNull(sec.getString("offline-sample-material", null));
        return new SlayerBehavior(
            Math.max(1.0, sec.getDouble("damage", 20.0)),
            sec.getBoolean("act-like-player", true),
            sec.getBoolean("scale-with-tool", true),
            Math.max(1, Math.min(32, sec.getInt("max-targets-per-tick", 6))),
            sec.getBoolean("protect-named", false),
            sec.getBoolean("protect-tamed", false),
            sec.getBoolean("protect-villagers", false),
            sample
        );
    }

    static FeederBehavior parseFeeder(ConfigSection sec) {
        String sample = blankToNull(sec.getString("offline-sample-material", null));
        return new FeederBehavior(
            sec.getString("mode", "FIXED").trim().toUpperCase(Locale.ROOT),
            Math.max(0, sec.getInt("fixed-amount", 0)),
            sec.getBoolean("feed-other-feeders", false),
            sample
        );
    }

    static CollectorBehavior parseCollector(ConfigSection sec) {
        String sample = blankToNull(sec.getString("offline-sample-material", null));
        return new CollectorBehavior(
            Math.max(1, Math.min(4096, sec.getInt("max-items-per-cycle", 576))),
            Math.max(0L, sec.getLong("overflow-cooldown-ms", 10_000L)),
            sample
        );
    }

    static SellerBehavior parseSeller(ConfigSection sec) {
        String sample = blankToNull(sec.getString("offline-sample-material", null));
        return new SellerBehavior(
            sec.getBoolean("notify-owner", true),
            Math.max(0.0, sec.getDouble("min-notify-money", 50.0)),
            sample
        );
    }

    static LumberjackBehavior parseLumberjack(ConfigSection sec) {
        return parseLumberjack(sec, blankToNull(sec.getString("offline-sample-material", null)));
    }

    static FarmerBehavior parseFarmer(ConfigSection sec) {
        return parseFarmer(sec, blankToNull(sec.getString("offline-sample-material", null)));
    }

    static FisherBehavior parseFisher(ConfigSection sec) {
        return parseFisher(sec, blankToNull(sec.getString("offline-sample-material", null)));
    }

    static GeneratorBehavior parseGenerator(ConfigSection sec) {
        return parseGenerator(sec, blankToNull(sec.getString("offline-sample-material", null)));
    }

    static SpawnerBehavior parseSpawner(ConfigSection sec) {
        return parseSpawner(sec, blankToNull(sec.getString("offline-sample-material", null)));
    }

    static HealerBehavior parseHealer(ConfigSection sec) {
        return parseHealer(sec, blankToNull(sec.getString("offline-sample-material", null)));
    }

    private static LumberjackBehavior parseLumberjack(ConfigSection sec, @Nullable String sample) {
        EnumSet<Material> extraLogs = EnumSet.noneOf(Material.class);
        Set<String> extraCustomLogs = new HashSet<>();
        for (String name : sec.getStringList("extra-logs")) {
            String trimmed = name.trim();
            if (CustomBlockRegistry.hasPrefix(trimmed)) extraCustomLogs.add(normalizeKey(trimmed));
            else {
                Material m = PaperMaterials.find(trimmed);
                if (m != null) extraLogs.add(m);
            }
        }
        EnumSet<Material> extraLeaves = EnumSet.noneOf(Material.class);
        Set<String> extraCustomLeaves = new HashSet<>();
        for (String name : sec.getStringList("extra-leaves")) {
            String trimmed = name.trim();
            if (CustomBlockRegistry.hasPrefix(trimmed)) extraCustomLeaves.add(normalizeKey(trimmed));
            else {
                Material m = PaperMaterials.find(trimmed);
                if (m != null) extraLeaves.add(m);
            }
        }
        Map<Material, Material> extraSaplings = new EnumMap<>(Material.class);
        Map<String, String> extraCustomSaplings = new HashMap<>();
        if (sec.has("extra-saplings")) {
            ConfigSection sapSec = sec.section("extra-saplings");
            for (String logKey : sapSec.keys()) {
                String sapRaw = sapSec.getString(logKey, null);
                if (sapRaw == null || sapRaw.isBlank()) continue;
                String trimmedLog = logKey.trim();
                String trimmedSap = sapRaw.trim();
                if (CustomBlockRegistry.hasPrefix(trimmedLog) || CustomBlockRegistry.hasPrefix(trimmedSap)) {
                    extraCustomSaplings.put(normalizeKey(trimmedLog), trimmedSap);
                } else {
                    Material lm = PaperMaterials.find(trimmedLog);
                    Material sm = PaperMaterials.find(trimmedSap);
                    if (lm != null && sm != null) extraSaplings.put(lm, sm);
                }
            }
        }
        ConfigSection soilSec = sec.section("soil-filter");
        FilterMode soilMode = "BLACK_LIST".equalsIgnoreCase(soilSec.getString("mode", "WHITE_LIST"))
            ? FilterMode.BLACK_LIST : FilterMode.WHITE_LIST;
        Set<String> soilTargets = new HashSet<>();
        List<String> soilList = soilSec.getStringList("targets");
        if (soilList.isEmpty()) soilTargets.addAll(LumberjackBehavior.DEFAULT_SOIL_TARGETS);
        else soilList.forEach(s -> soilTargets.add(s.trim().toUpperCase(Locale.ROOT)));

        return new LumberjackBehavior(
            Math.max(4, Math.min(32, sec.getInt("max-tree-height", 12))),
            Math.max(0, Math.min(6, sec.getInt("leaf-extra-range", 2))),
            sec.getBoolean("plant-saplings", true),
            sec.getBoolean("collect-logs", true),
            sec.getBoolean("collect-leaves", true),
            soilMode, Set.copyOf(soilTargets),
            extraLogs, extraLeaves,
            Collections.unmodifiableMap(extraSaplings),
            Set.copyOf(extraCustomLogs), Set.copyOf(extraCustomLeaves),
            Collections.unmodifiableMap(extraCustomSaplings),
            sample
        );
    }

    private static FarmerBehavior parseFarmer(ConfigSection sec, @Nullable String sample) {
        ConfigSection soilSec = sec.section("soil-filter");
        FilterMode soilMode = "BLACK_LIST".equalsIgnoreCase(soilSec.getString("mode", "WHITE_LIST"))
            ? FilterMode.BLACK_LIST : FilterMode.WHITE_LIST;
        Set<String> soilTargets = new HashSet<>();
        List<String> soilList = soilSec.getStringList("targets");
        if (soilList.isEmpty()) soilTargets.addAll(FarmerBehavior.DEFAULT.soilTargets());
        else soilList.forEach(s -> soilTargets.add(s.trim().toUpperCase(Locale.ROOT)));

        Set<Material> tallCrops = new HashSet<>();
        for (String tc : sec.getStringList("tall-crops")) {
            Material m = PaperMaterials.find(tc.trim());
            if (m != null) tallCrops.add(m);
        }
        if (tallCrops.isEmpty()) tallCrops.addAll(FarmerBehavior.DEFAULT_TALL_CROPS);

        int berryMin = Math.max(1, Math.min(16, sec.getInt("sweet-berry-min", 2)));
        int berryMax = Math.max(berryMin, Math.min(16, sec.getInt("sweet-berry-max", 3)));
        return new FarmerBehavior(
            soilMode, Set.copyOf(soilTargets),
            sec.getBoolean("harvest-tall-crops", true),
            Math.max(1, Math.min(16, sec.getInt("tall-crop-max-height", 3))),
            Set.copyOf(tallCrops),
            sec.getBoolean("till-soil", true),
            sec.getBoolean("replant-crops", true),
            sec.getBoolean("hydrate-farmland", true),
            berryMin, berryMax, sample
        );
    }

    private static FisherBehavior parseFisher(ConfigSection sec, @Nullable String sample) {
        List<FishLoot> loot = new ArrayList<>();
        for (ConfigSection itemSec : sec.getSectionList("loot")) {
            Material mat = PaperMaterials.find(itemSec.getString("material", "COD").trim());
            if (mat != null) {
                loot.add(new FishLoot(
                    mat,
                    Math.max(0.01, itemSec.getDouble("weight", itemSec.getDouble("chance", 10.0))),
                    Math.max(1, itemSec.getInt("min-amount", 1)),
                    Math.max(1, itemSec.getInt("max-amount", 1)),
                    itemSec.getBoolean("treasure", false)
                ));
            }
        }
        if (loot.isEmpty()) loot = FisherBehavior.DEFAULT_LOOT;

        Set<Material> liquids = new HashSet<>();
        for (String liq : sec.getStringList("liquids")) {
            Material m = PaperMaterials.find(liq.trim());
            if (m != null) liquids.add(m);
        }
        if (liquids.isEmpty()) liquids.add(Material.WATER);

        return new FisherBehavior(
            Math.max(1, Math.min(12, sec.getInt("water-search-x", 3))),
            Math.max(1, Math.min(8, sec.getInt("water-search-y", 2))),
            Math.max(1, Math.min(12, sec.getInt("water-search-z", 3))),
            Math.max(20, Math.min(6000, sec.getInt("water-rescan-ticks", 200))),
            Set.copyOf(liquids), List.copyOf(loot),
            Math.max(0.0, sec.getDouble("luck-bonus-per-level", 1.0)),
            Math.max(0.0, Math.min(1.0, sec.getDouble("treasure-luck-factor", 0.04))),
            sec.getBoolean("scale-with-tool", true),
            sample
        );
    }

    private static GeneratorBehavior parseGenerator(ConfigSection sec, @Nullable String sample) {
        List<GeneratorLoot> loot = new ArrayList<>();
        for (ConfigSection itemSec : sec.getSectionList("loot")) {
            String rawMat = itemSec.getString("material", "").trim();
            if (rawMat.isEmpty()) continue;
            double weight = Math.max(0.01, itemSec.getDouble("weight", itemSec.getDouble("chance", 10.0)));
            if (CustomBlockRegistry.hasPrefix(rawMat)) {
                loot.add(new GeneratorLoot(null, rawMat.toLowerCase(Locale.ROOT), weight));
            } else {
                Material mat = PaperMaterials.find(rawMat);
                if (mat != null && (org.bukkit.Bukkit.getServer() == null || mat.isBlock())) {
                    loot.add(new GeneratorLoot(mat, null, weight));
                }
            }
        }
        return new GeneratorBehavior(
            Math.max(1, Math.min(16, sec.getInt("max-range", 4))),
            Math.max(-4, Math.min(4, sec.getInt("y-offset", -1))),
            List.copyOf(loot), sample
        );
    }

    private static SpawnerBehavior parseSpawner(ConfigSection sec, @Nullable String sample) {
        List<SpawnerMobSpec> mobs = new ArrayList<>();
        for (ConfigSection mobSec : sec.getSectionList("mobs")) {
            String type = mobSec.getString("type", "").trim().toUpperCase(Locale.ROOT);
            if (!type.isEmpty()) {
                mobs.add(new SpawnerMobSpec(
                    type,
                    Math.max(0.01, mobSec.getDouble("weight", 10.0)),
                    Math.max(1, Math.min(16, mobSec.getInt("count", 1)))
                ));
            }
        }
        return new SpawnerBehavior(
            Math.max(1, Math.min(128, sec.getInt("max-nearby-mobs", 12))),
            Math.max(1, Math.min(16, sec.getInt("max-range", 6))),
            List.copyOf(mobs),
            Math.max(1, Math.min(16, sec.getInt("spawn-count", 1))),
            sec.getBoolean("baby", false),
            sec.getBoolean("no-ai", false),
            sec.getBoolean("require-darkness", false),
            Math.max(0, Math.min(15, sec.getInt("max-light-level", 7))),
            sample
        );
    }

    private static HealerBehavior parseHealer(ConfigSection sec, @Nullable String sample) {
        List<HealerEffectSpec> effects = new ArrayList<>();
        for (ConfigSection effSec : sec.getSectionList("effects")) {
            String effectName = effSec.getString("effect", "").trim().toUpperCase(Locale.ROOT);
            if (!effectName.isEmpty()) {
                effects.add(new HealerEffectSpec(
                    effectName,
                    Math.max(1, effSec.getInt("min-level", 1)),
                    Math.max(20, effSec.getInt("duration-ticks", 100)),
                    Math.max(0, Math.min(10, effSec.getInt("amplifier", 0)))
                ));
            }
        }
        return new HealerBehavior(
            Math.max(1.0, Math.min(32.0, sec.getDouble("min-range", 2.0))),
            Math.max(0.5, sec.getDouble("base-amount", 2.0)),
            Math.max(0.0, sec.getDouble("level-step", 1.0)),
            Math.max(0, Math.min(20, sec.getInt("food-restore", 2))),
            sec.getString("target-mode", "OWNER_TRUSTED").trim().toUpperCase(Locale.ROOT),
            List.copyOf(effects), sample
        );
    }

    private static String normalizeKey(String raw) {
        String trimmed = raw.trim();
        return CustomBlockRegistry.hasPrefix(trimmed) ? trimmed.toLowerCase(Locale.ROOT) : trimmed.toUpperCase(Locale.ROOT);
    }

    private static @Nullable String blankToNull(@Nullable String raw) {
        return (raw == null || raw.isBlank()) ? null : raw.trim();
    }
}
