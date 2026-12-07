package com.aether.minions.runtime;

import com.aether.runtime.PaperMaterials;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobBehaviorSpec;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.job.ToolSupport;
import com.aether.minions.job.UpgradeModuleService;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Offline / unloaded-chunk catch-up simulator. Computes bounded simulated production
 * without force-loading chunks, strictly capped by:
 * <ol>
 *   <li>Configured {@code maxHours} and {@code efficiencyMultiplier}</li>
 *   <li>Minion remaining hunger (when hunger is enabled)</li>
 *   <li>Available internal storage capacity</li>
 *   <li>Equipped custom tool remaining durability (when durability consumption is enabled)</li>
 * </ol>
 */
public final class OfflineCatchupService {

    public record CatchupCalculation(
        int cycles,
        int hungerConsumed,
        List<ItemStack> producedDrops,
        int expGained
    ) {
        public static final CatchupCalculation NONE = new CatchupCalculation(0, 0, List.of(), 0);
    }

    private OfflineCatchupService() {
    }

    /**
     * Pure deterministic calculation of offline catch-up production for one minion.
     */
    public static CatchupCalculation calculate(
        MinionSnapshot snap,
        @Nullable JobSpec job,
        MainConfig main,
        @Nullable java.util.Map<Material, Material> smeltMap,
        long nowMillis
    ) {
        MainConfig.OfflineCatchupSettings cfg = main.gameplay().offlineCatchup();
        if (!cfg.enabled() || job == null || !snap.settings().working()) {
            return CatchupCalculation.NONE;
        }
        long lastWork = snap.lastWorkAt();
        if (lastWork <= 0L || nowMillis <= lastWork) {
            return CatchupCalculation.NONE;
        }
        String strategy = job.strategy().toLowerCase(Locale.ROOT);
        if (!hasCatchupOutput(strategy, job)) {
            return CatchupCalculation.NONE;
        }

        JobSpec.JobLevelSpec lv = job.levelConfig(snap.level());
        long maxElapsedMs = cfg.maxHours() * 3_600_000L;
        long elapsedMs = Math.min(nowMillis - lastWork, maxElapsedMs);
        long intervalMs = Math.max(200L, Math.round(lv.actionIntervalTicks() * UpgradeModuleService.speedMultiplier(snap) * 50.0));
        if (elapsedMs < intervalMs * 2L) {
            return CatchupCalculation.NONE;
        }

        int maxOfflineCycles = Math.max(100, main.gameplay().maxOfflineCycles());
        int rawCycles = (int) Math.min(maxOfflineCycles, Math.floor((elapsedMs / (double) intervalMs) * cfg.efficiencyMultiplier()));
        if (rawCycles <= 0) {
            return CatchupCalculation.NONE;
        }

        // Cap 1: hunger
        int cappedCycles = rawCycles;
        int baseHungerPerCycle = job.resolveHungerCost(main.gameplay().hungerCostPerCycle());
        int hungerPerCycle = (int) Math.round(baseHungerPerCycle * UpgradeModuleService.hungerCostMultiplier(snap));
        boolean consumeHunger = cfg.consumeHunger() && !main.gameplay().disableHunger() && hungerPerCycle > 0;
        if (consumeHunger) {
            if (snap.hunger() < hungerPerCycle) {
                return CatchupCalculation.NONE;
            }
            cappedCycles = Math.min(cappedCycles, snap.hunger() / hungerPerCycle);
        }

        // Cap 2: available storage space
        int freeSpace = snap.freeStorageSpace();
        if (freeSpace <= 0) {
            return CatchupCalculation.NONE;
        }
        cappedCycles = Math.min(cappedCycles, freeSpace);

        // Cap 3: custom tool remaining durability
        MainConfig.ToolSettings toolCfg = main.gameplay().tools();
        if (toolCfg.enabled() && toolCfg.consumeDurability() && snap.hasCustomTool() && ToolSupport.supportsTool(job, toolCfg)) {
            ItemStack tool = ToolSupport.deserializeTool(snap.customToolBytes());
            int remDur = ToolSupport.remainingDurability(tool);
            if (remDur != Integer.MAX_VALUE) {
                int usable = toolCfg.preventBreak() ? Math.max(0, remDur - 1) : remDur;
                cappedCycles = Math.min(cappedCycles, usable);
            }
        }

        if (cappedCycles <= 0) {
            return CatchupCalculation.NONE;
        }

        Map<Material, Integer> rawCounts = rollCatchupMaterials(strategy, job, cappedCycles);
        if (rawCounts.isEmpty()) {
            return CatchupCalculation.NONE;
        }

        boolean autoSmelt = lv.autoSmelt() || UpgradeModuleService.hasAutoSmelt(snap);
        Map<Material, Integer> finalCounts = new EnumMap<>(Material.class);
        long totalRawExp = 0L;
        for (Map.Entry<Material, Integer> entry : rawCounts.entrySet()) {
            Material rawMat = entry.getKey();
            int count = entry.getValue();
            totalRawExp += (long) count * job.expFor(rawMat.name());
            Material finalMat = rawMat;
            if (autoSmelt && smeltMap != null && !smeltMap.isEmpty()) {
                Material smelted = smeltMap.get(rawMat);
                if (smelted != null && smelted != Material.AIR) {
                    finalMat = smelted;
                }
            }
            finalCounts.merge(finalMat, count, Integer::sum);
        }

        List<ItemStack> drops = new ArrayList<>();
        for (Map.Entry<Material, Integer> entry : finalCounts.entrySet()) {
            drops.addAll(splitMaterial(entry.getKey(), entry.getValue()));
        }
        int totalExp = (int) Math.min(Integer.MAX_VALUE, Math.round(totalRawExp * (lv.dropExpChance() / 100.0)));
        return new CatchupCalculation(cappedCycles, consumeHunger ? cappedCycles * hungerPerCycle : 0, drops, Math.max(0, totalExp));
    }

    /** Executes catch-up on the actor's shard thread and returns total items produced. */
    public static int runForActor(MinionActor actor, PluginConfig config, long nowMillis) {
        MinionSnapshot snap = actor.snapshot();
        JobSpec job = config.job(snap.jobId());
        CatchupCalculation calc = calculate(snap, job, config.main(), config.smeltMap(), nowMillis);
        if (calc.cycles() <= 0) {
            actor.touchLastWorkAt(nowMillis);
            return 0;
        }
        int compactedAmount = 0;
        List<ItemStack> drops = calc.producedDrops();
        if (!drops.isEmpty() && UpgradeModuleService.hasAutoCompact(snap)) {
            List<com.aether.minions.api.model.MinionStorageEntry> temp = new ArrayList<>();
            for (ItemStack s : drops) {
                if (s != null && !s.isEmpty()) {
                    temp.add(new com.aether.minions.api.model.MinionStorageEntry(java.util.UUID.randomUUID(), s.clone(), s.getAmount()));
                }
            }
            compactedAmount = com.aether.minions.job.UpgradeModuleService.compactStorageInPlace(temp);
            if (compactedAmount > 0) {
                drops = new ArrayList<>();
                for (var entry : temp) {
                    int rem = entry.amount();
                    int maxStack = Math.max(1, entry.prototype().getMaxStackSize());
                    while (rem > 0) {
                        int take = Math.min(rem, maxStack);
                        ItemStack stack = entry.prototype().clone();
                        stack.setAmount(take);
                        drops.add(stack);
                        rem -= take;
                    }
                }
            }
        }
        return actor.applyOfflineCatchup(
            calc.cycles(),
            calc.hungerConsumed(),
            drops,
            calc.expGained()
        );
    }

    private static boolean hasCatchupOutput(String strategy, JobSpec job) {
        String customSample = job.behavior().offlineSampleMaterial();
        if (customSample != null && !customSample.isBlank()) {
            Material m = PaperMaterials.find(customSample.trim());
            if (m != null && m != Material.AIR) {
                return true;
            }
        }
        if ("generator".equals(strategy)) {
            var gen = job.behaviorAs(JobBehaviorSpec.GeneratorBehavior.class, JobBehaviorSpec.GeneratorBehavior.DEFAULT);
            for (JobBehaviorSpec.GeneratorLoot loot : gen.loot()) {
                if (loot.vanillaMaterial() != null && loot.vanillaMaterial() != Material.AIR
                    && job.isTargetAllowed(loot.vanillaMaterial().name())) {
                    return true;
                }
            }
        }
        if ("fisher".equals(strategy)) {
            var fish = job.behaviorAs(JobBehaviorSpec.FisherBehavior.class, JobBehaviorSpec.FisherBehavior.DEFAULT);
            for (JobBehaviorSpec.FishLoot loot : fish.loot()) {
                if (loot.material() != null && loot.material() != Material.AIR && job.isTargetAllowed(loot.material().name())) {
                    return true;
                }
            }
        }
        Material fallback = offlineSampleMaterial(strategy, job);
        return fallback != null && fallback != Material.AIR;
    }

    static Map<Material, Integer> rollCatchupMaterials(String strategy, JobSpec job, int cycles) {
        if (cycles <= 0) {
            return Map.of();
        }
        String customSample = job.behavior().offlineSampleMaterial();
        if (customSample != null && !customSample.isBlank()) {
            Material m = PaperMaterials.find(customSample.trim());
            if (m != null && m != Material.AIR) {
                return Map.of(m, cycles);
            }
        }
        if ("generator".equals(strategy)) {
            var gen = job.behaviorAs(JobBehaviorSpec.GeneratorBehavior.class, JobBehaviorSpec.GeneratorBehavior.DEFAULT);
            if (!gen.loot().isEmpty()) {
                Map<Material, Integer> rolled = rollWeightedGeneratorLoot(job, gen, cycles);
                if (!rolled.isEmpty()) {
                    return rolled;
                }
            }
        }
        if ("fisher".equals(strategy)) {
            var fish = job.behaviorAs(JobBehaviorSpec.FisherBehavior.class, JobBehaviorSpec.FisherBehavior.DEFAULT);
            if (!fish.loot().isEmpty()) {
                Map<Material, Integer> rolled = rollWeightedFishLoot(job, fish, cycles);
                if (!rolled.isEmpty()) {
                    return rolled;
                }
            }
        }
        Material mat = offlineSampleMaterial(strategy, job);
        if (mat == null || mat == Material.AIR) {
            return Map.of();
        }
        return Map.of(mat, cycles);
    }

    private static Map<Material, Integer> rollWeightedGeneratorLoot(
        JobSpec job,
        JobBehaviorSpec.GeneratorBehavior gen,
        int cycles
    ) {
        List<JobBehaviorSpec.GeneratorLoot> candidates = new ArrayList<>();
        double totalWeight = 0.0;
        for (JobBehaviorSpec.GeneratorLoot entry : gen.loot()) {
            Material mat = entry.vanillaMaterial();
            if (mat != null && mat != Material.AIR && job.isTargetAllowed(mat.name())) {
                double w = Math.max(0.0, entry.weight());
                if (w > 0.0) {
                    candidates.add(entry);
                    totalWeight += w;
                }
            }
        }
        if (candidates.isEmpty() || totalWeight <= 0.0) {
            return Map.of();
        }
        if (candidates.size() == 1) {
            return Map.of(candidates.getFirst().vanillaMaterial(), cycles);
        }
        Map<Material, Integer> counts = new EnumMap<>(Material.class);
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        for (int i = 0; i < cycles; i++) {
            double r = rnd.nextDouble(totalWeight);
            double acc = 0.0;
            Material chosen = candidates.getLast().vanillaMaterial();
            for (JobBehaviorSpec.GeneratorLoot entry : candidates) {
                acc += Math.max(0.0, entry.weight());
                if (r <= acc) {
                    chosen = entry.vanillaMaterial();
                    break;
                }
            }
            counts.merge(chosen, 1, Integer::sum);
        }
        return counts;
    }

    private static Map<Material, Integer> rollWeightedFishLoot(
        JobSpec job,
        JobBehaviorSpec.FisherBehavior fish,
        int cycles
    ) {
        List<JobBehaviorSpec.FishLoot> candidates = new ArrayList<>();
        double totalWeight = 0.0;
        for (JobBehaviorSpec.FishLoot entry : fish.loot()) {
            Material mat = entry.material();
            if (mat != null && mat != Material.AIR && job.isTargetAllowed(mat.name())) {
                double w = Math.max(0.0, entry.weight());
                if (w > 0.0) {
                    candidates.add(entry);
                    totalWeight += w;
                }
            }
        }
        if (candidates.isEmpty() || totalWeight <= 0.0) {
            return Map.of();
        }
        if (candidates.size() == 1) {
            return Map.of(candidates.getFirst().material(), cycles);
        }
        Map<Material, Integer> counts = new EnumMap<>(Material.class);
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        for (int i = 0; i < cycles; i++) {
            double r = rnd.nextDouble(totalWeight);
            double acc = 0.0;
            Material chosen = candidates.getLast().material();
            for (JobBehaviorSpec.FishLoot entry : candidates) {
                acc += Math.max(0.0, entry.weight());
                if (r <= acc) {
                    chosen = entry.material();
                    break;
                }
            }
            counts.merge(chosen, 1, Integer::sum);
        }
        return counts;
    }

    private static @Nullable Material offlineSampleMaterial(String strategy, JobSpec job) {
        String customSample = job.behavior().offlineSampleMaterial();
        if (customSample != null && !customSample.isBlank()) {
            Material m = PaperMaterials.find(customSample.trim());
            if (m != null && m != Material.AIR) {
                return m;
            }
        }
        return switch (strategy) {
            case "miner", "generator" -> firstValidBlockMaterial(job, Material.COBBLESTONE);
            case "lumberjack" -> firstValidBlockMaterial(job, Material.OAK_LOG);
            case "farmer" -> Material.WHEAT;
            case "fisher" -> {
                var fish = job.behaviorAs(JobBehaviorSpec.FisherBehavior.class, JobBehaviorSpec.FisherBehavior.DEFAULT);
                yield !fish.loot().isEmpty() ? fish.loot().getFirst().material() : Material.COD;
            }
            case "slayer" -> Material.ROTTEN_FLESH;
            default -> null;
        };
    }

    private static @Nullable Material firstValidBlockMaterial(JobSpec job, Material fallback) {
        if (job.filterMode() == com.aether.minions.api.model.FilterMode.WHITE_LIST) {
            for (String target : job.filterTargets()) {
                Material m = PaperMaterials.find(target);
                if (m != null && m != Material.AIR && m != Material.CAVE_AIR && m != Material.VOID_AIR) {
                    return m;
                }
            }
            return null;
        }
        return job.isTargetAllowed(fallback.name()) ? fallback : null;
    }

    private static List<ItemStack> splitMaterial(Material mat, int total) {
        if (org.bukkit.Bukkit.getServer() == null) {
            return List.of();
        }
        int maxStack = Math.max(1, mat.getMaxStackSize());
        List<ItemStack> out = new ArrayList<>((total / maxStack) + 1);
        int rem = total;
        while (rem > 0) {
            int take = Math.min(rem, maxStack);
            out.add(ItemStack.of(mat, take));
            rem -= take;
        }
        return out;
    }
}
