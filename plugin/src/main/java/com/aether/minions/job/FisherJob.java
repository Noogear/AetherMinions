package com.aether.minions.job;

import com.aether.minions.actor.MinionActor;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobBehaviorSpec;
import com.aether.minions.config.JobSpec;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Fisher strategy: runs almost 100% asynchronously on the {@code WorkerShard} once nearby water
 * is confirmed (cached and refreshed periodically via a fast region scan).
 */
public final class FisherJob implements JobStrategy {

    @Override
    public String id() {
        return "fisher";
    }

    @Override
    public String defaultAnimationId() {
        return "cast";
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec defaultBehavior() {
        return com.aether.minions.config.JobBehaviorSpec.FisherBehavior.DEFAULT;
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec parseBehavior(@org.jetbrains.annotations.Nullable com.aether.config.view.ConfigSection sec) {
        return sec == null || sec.isEmpty() ? defaultBehavior() : com.aether.minions.config.JobBehaviorSpec.parseFisher(sec);
    }

    @Override
    public @org.jetbrains.annotations.Nullable org.bukkit.Material offlineSampleMaterial(JobSpec job) {
        var fish = job.behaviorAs(com.aether.minions.config.JobBehaviorSpec.FisherBehavior.class, com.aether.minions.config.JobBehaviorSpec.FisherBehavior.DEFAULT);
        return !fish.loot().isEmpty() ? fish.loot().getFirst().material() : org.bukkit.Material.COD;
    }

    @Override
    public boolean hasOfflineCatchup(JobSpec job) {
        var fish = job.behaviorAs(com.aether.minions.config.JobBehaviorSpec.FisherBehavior.class, com.aether.minions.config.JobBehaviorSpec.FisherBehavior.DEFAULT);
        for (var loot : fish.loot()) {
            if (loot.material() != null && loot.material() != org.bukkit.Material.AIR && job.isTargetAllowed(loot.material().name())) {
                return true;
            }
        }
        return JobStrategy.super.hasOfflineCatchup(job);
    }

    @Override
    public java.util.Map<org.bukkit.Material, Integer> rollOfflineCatchup(JobSpec job, int cycles) {
        var fish = job.behaviorAs(com.aether.minions.config.JobBehaviorSpec.FisherBehavior.class, com.aether.minions.config.JobBehaviorSpec.FisherBehavior.DEFAULT);
        if (!fish.loot().isEmpty()) {
            var rolled = com.aether.minions.runtime.OfflineCatchupService.rollWeightedFishLoot(job, fish, cycles);
            if (!rolled.isEmpty()) return rolled;
        }
        return JobStrategy.super.rollOfflineCatchup(job, cycles);
    }

    @Override
    public List<com.aether.registry.SchemaDescriptor.FieldDescriptor> behaviorFields() {
        return List.of(
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("water-search-x", false, 3, 1.0, 12.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("water-search-y", false, 2, 1.0, 8.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("water-search-z", false, 3, 1.0, 12.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.number("luck-bonus-per-level", false, 1.0, 0.0, null),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("scale-with-tool", false, true)
        );
    }

    @Override
    public void executeAsyncTick(
        MinionActor actor,
        JobSpec job,
        JobSpec.JobLevelSpec level,
        MinionSnapshot snapshot,
        JobServices services
    ) {
        if (!actor.isWaterScanned()) {
            scheduleWaterProbeAndCatch(actor, job, level, snapshot, services);
            return;
        }
        if (!actor.cachedHasWater()) {
            return;
        }
        performCatch(actor, job, level, snapshot, services, null);
    }

    private static void performCatch(
        MinionActor actor,
        JobSpec job,
        JobSpec.JobLevelSpec level,
        MinionSnapshot snapshot,
        JobServices services,
        @Nullable BlockPos waterFocus
    ) {
        JobBehaviorSpec.FisherBehavior behavior = job.behaviorAs(
            JobBehaviorSpec.FisherBehavior.class, JobBehaviorSpec.FisherBehavior.DEFAULT);
        int luckLevel = 0;
        int lureLevel = 0;
        if (services.config().main().gameplay().tools().enabled() && snapshot.hasCustomTool()) {
            ItemStack customRod = ToolSupport.deserializeTool(snapshot.customToolBytes());
            if (customRod != null) {
                luckLevel = ToolSupport.luckOfTheSeaLevel(customRod);
                lureLevel = customRod.getEnchantmentLevel(org.bukkit.enchantments.Enchantment.LURE);
            }
        } else if (behavior.scaleWithTool() && level.handTool() != null) {
            var enchants = level.handTool().enchantments();
            luckLevel = enchantLevel(enchants, "luck_of_the_sea");
            lureLevel = enchantLevel(enchants, "lure");
        }
        double effectiveLuck = luckLevel + Math.max(0.0, (level.level() - 1) * behavior.luckBonusPerLevel());
        int lureBonusChance = services.config().main().gameplay().tools().lureBonusChancePerLevel();
        int rolls = 1 + (lureLevel > 0 && lureBonusChance > 0 && ThreadLocalRandom.current().nextInt(100) < lureLevel * lureBonusChance ? 1 : 0);

        List<ItemStack> catches = new ArrayList<>(rolls);
        int exp = 0;
        List<JobBehaviorSpec.FishLoot> table = behavior.loot();
        for (int i = 0; i < rolls; i++) {
            JobBehaviorSpec.FishLoot rolled = pickWeighted(table, effectiveLuck, behavior.treasureLuckFactor());
            if (rolled == null || !job.isTargetAllowed(rolled.material().name())) {
                continue;
            }
            int min = Math.max(1, rolled.minAmount());
            int max = Math.max(min, rolled.maxAmount());
            int amount = min == max ? min : ThreadLocalRandom.current().nextInt(min, max + 1);
            catches.add(ItemStack.of(rolled.material(), amount));
            if (ThreadLocalRandom.current().nextDouble(100.0) < level.dropExpChance()) {
                exp += rolled.treasure()
                    ? job.expFor(rolled.material().name(), "TREASURE")
                    : job.expFor(rolled.material().name());
            }
        }
        if (catches.isEmpty()) {
            return;
        }

        BlockPos focus = waterFocus != null ? waterFocus : snapshot.position();
        if (snapshot.linkedChest() != null && services.regionDispatcher() != null) {
            if (!actor.tryBeginRegionJob()) {
                return;
            }
            final int caughtCount = catches.size();
            final int totalExp = exp;
            boolean ok = services.regionDispatcher().submitChunkTask(snapshot.position(), () -> {
                try {
                    World world = RegionJobSupport.resolveLoadedWorld(snapshot.position());
                    if (world == null) {
                        actor.submitWorkOutcome(new WorkOutcome(caughtCount, catches, totalExp, List.of(snapshot.position()), true, focus, false, 0, 0.0, false));
                        return;
                    }
                    RegionJobSupport.ProcessedDrops processed = RegionJobSupport.processProducedDrops(
                        services, world, snapshot, job, level, Bukkit.getPlayer(snapshot.ownerId()), catches
                    );
                    actor.submitWorkOutcome(WorkOutcome.processed(caughtCount, processed, totalExp, List.of(snapshot.position()), true, focus));
                } finally {
                    actor.finishRegionJob();
                }
            });
            if (!ok) {
                actor.finishRegionJob();
            }
            return;
        }

        actor.completeWorkCycle(new WorkOutcome(catches.size(), catches, exp, List.of(snapshot.position()), true, focus, false, 0, 0.0, false));
    }

    private static void scheduleWaterProbeAndCatch(
        MinionActor actor,
        JobSpec job,
        JobSpec.JobLevelSpec level,
        MinionSnapshot snapshot,
        JobServices services
    ) {
        var dispatcher = services.regionDispatcher();
        if (dispatcher == null || !actor.tryBeginRegionJob()) {
            return;
        }
        boolean submitted = dispatcher.submitChunkTask(snapshot.position(), () -> {
            try {
                JobBehaviorSpec.FisherBehavior behavior = job.behaviorAs(
                    JobBehaviorSpec.FisherBehavior.class, JobBehaviorSpec.FisherBehavior.DEFAULT);
                BlockPos waterPos = findWaterNearby(snapshot.position(), behavior);
                boolean found = waterPos != null;
                actor.shard().execute(() -> {
                    actor.updateWaterCache(found);
                    if (found) {
                        performCatch(actor, job, level, snapshot, services, waterPos);
                    }
                });
            } finally {
                actor.finishRegionJob();
            }
        });
        if (!submitted) {
            actor.finishRegionJob();
        }
    }

    private static @org.jetbrains.annotations.Nullable BlockPos findWaterNearby(
        BlockPos pos,
        JobBehaviorSpec.FisherBehavior behavior
    ) {
        World world = RegionJobSupport.resolveLoadedWorld(pos);
        if (world == null) {
            return null;
        }
        int sx = behavior.waterSearchX();
        int sy = behavior.waterSearchY();
        int sz = behavior.waterSearchZ();
        for (int dx = -sx; dx <= sx; dx++) {
            for (int dz = -sz; dz <= sz; dz++) {
                int tx = pos.x() + dx;
                int tz = pos.z() + dz;
                if (!RegionJobSupport.isBlockLoaded(world, tx, tz)) {
                    continue;
                }
                for (int dy = -sy; dy <= sy; dy++) {
                    Material mat = world.getBlockAt(tx, pos.y() + dy, tz).getType();
                    if (behavior.liquids().contains(mat)) {
                        return new BlockPos(pos.world(), tx, pos.y() + dy, tz);
                    }
                }
            }
        }
        return null;
    }

    private static int enchantLevel(java.util.Map<String, Integer> enchants, String key) {
        if (enchants == null || enchants.isEmpty()) {
            return 0;
        }
        Integer v = enchants.get("minecraft:" + key);
        if (v != null) {
            return v;
        }
        v = enchants.get(key);
        if (v != null) {
            return v;
        }
        for (var e : enchants.entrySet()) {
            String k = e.getKey();
            if (k != null && (k.equalsIgnoreCase(key) || k.equalsIgnoreCase("minecraft:" + key))) {
                return e.getValue() != null ? e.getValue() : 0;
            }
        }
        return 0;
    }

    private static JobBehaviorSpec.FishLoot pickWeighted(List<JobBehaviorSpec.FishLoot> list, double luckBonus, double luckFactor) {
        if (list.isEmpty()) {
            return null;
        }
        // Higher luck subtly compresses very high common weights so rare treasure weights gain relative share.
        double dampFactor = Math.max(0.4, 1.0 - (luckBonus * luckFactor));
        double totalWeight = 0.0;
        for (JobBehaviorSpec.FishLoot loot : list) {
            double w = Math.max(0.0, loot.weight());
            if (w > 20.0 && luckBonus > 0.0) {
                w *= dampFactor;
            }
            totalWeight += w;
        }
        if (totalWeight <= 0.0) {
            return list.get(0);
        }
        double r = ThreadLocalRandom.current().nextDouble(totalWeight);
        double acc = 0.0;
        for (JobBehaviorSpec.FishLoot loot : list) {
            double w = Math.max(0.0, loot.weight());
            if (w > 20.0 && luckBonus > 0.0) {
                w *= dampFactor;
            }
            acc += w;
            if (r <= acc) {
                return loot;
            }
        }
        return list.get(list.size() - 1);
    }
}
