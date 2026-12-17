package com.aether.minions.job;

import com.aether.runtime.PaperMaterials;
import com.aether.item.CustomBlockRegistry;
import com.aether.minions.actor.MinionActor;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobBehaviorSpec;
import com.aether.minions.config.JobSpec;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Block Generator Miner strategy (Hypixel / Miner-Spawner style):
 * places configured resource blocks into empty spots within range, or mines an existing
 * generated block when spots are filled — eliminating the need for cobblestone generators.
 */
public final class BlockGeneratorJob implements JobStrategy {

    @Override
    public String id() {
        return "generator";
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec defaultBehavior() {
        return com.aether.minions.config.JobBehaviorSpec.GeneratorBehavior.DEFAULT;
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec parseBehavior(@org.jetbrains.annotations.Nullable com.aether.config.view.ConfigSection sec) {
        return sec == null || sec.isEmpty() ? defaultBehavior() : com.aether.minions.config.JobBehaviorSpec.parseGenerator(sec);
    }

    @Override
    public @org.jetbrains.annotations.Nullable org.bukkit.Material offlineSampleMaterial(JobSpec job) {
        return com.aether.minions.runtime.OfflineCatchupService.firstValidBlockMaterial(job, org.bukkit.Material.COBBLESTONE);
    }

    @Override
    public boolean hasOfflineCatchup(JobSpec job) {
        var gen = job.behaviorAs(com.aether.minions.config.JobBehaviorSpec.GeneratorBehavior.class, com.aether.minions.config.JobBehaviorSpec.GeneratorBehavior.DEFAULT);
        for (var loot : gen.loot()) {
            if (loot.vanillaMaterial() != null && loot.vanillaMaterial() != org.bukkit.Material.AIR && job.isTargetAllowed(loot.vanillaMaterial().name())) {
                return true;
            }
        }
        return JobStrategy.super.hasOfflineCatchup(job);
    }

    @Override
    public java.util.Map<org.bukkit.Material, Integer> rollOfflineCatchup(JobSpec job, int cycles) {
        var gen = job.behaviorAs(com.aether.minions.config.JobBehaviorSpec.GeneratorBehavior.class, com.aether.minions.config.JobBehaviorSpec.GeneratorBehavior.DEFAULT);
        if (!gen.loot().isEmpty()) {
            var rolled = com.aether.minions.runtime.OfflineCatchupService.rollWeightedGeneratorLoot(job, gen, cycles);
            if (!rolled.isEmpty()) return rolled;
        }
        return JobStrategy.super.rollOfflineCatchup(job, cycles);
    }

    @Override
    public List<com.aether.registry.SchemaDescriptor.FieldDescriptor> behaviorFields() {
        return List.of(
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("max-range", false, 4, 1.0, 16.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("y-offset", false, -1, -4.0, 4.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.list("loot", false, com.aether.registry.SchemaDescriptor.ParamKind.MAP)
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
        var dispatcher = services.regionDispatcher();
        if (dispatcher == null || !actor.tryBeginRegionJob()) {
            return;
        }
        ItemStack handTool = RegionJobSupport.resolveEffectiveTool(snapshot, level, services);
        boolean submitted = dispatcher.submitChunkTask(snapshot.position(), () -> {
            try {
                runRegionStep(actor, job, level, snapshot, services, handTool);
            } finally {
                actor.finishRegionJob();
            }
        });
        if (!submitted) {
            actor.finishRegionJob();
        }
    }

    private static void runRegionStep(
        MinionActor actor,
        JobSpec job,
        JobSpec.JobLevelSpec level,
        MinionSnapshot snapshot,
        JobServices services,
        ItemStack handTool
    ) {
        BlockPos origin = snapshot.position();
        World world = RegionJobSupport.resolveLoadedWorld(origin);
        if (world == null) {
            return;
        }
        Player owner = Bukkit.getPlayer(snapshot.ownerId());
        JobBehaviorSpec.GeneratorBehavior behavior = job.behaviorAs(
            JobBehaviorSpec.GeneratorBehavior.class, JobBehaviorSpec.GeneratorBehavior.DEFAULT);
        int range = Math.max(1, Math.min(behavior.maxRange(), level.range() + UpgradeModuleService.extraRange(snapshot)));
        int targetY = origin.y() + behavior.yOffset();

        List<Block> airSlots = new ArrayList<>();
        List<Block> mineableSlots = new ArrayList<>();
        for (int dx = -range; dx <= range; dx++) {
            for (int dz = -range; dz <= range; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                int tx = origin.x() + dx;
                int tz = origin.z() + dz;
                if (!RegionJobSupport.isBlockLoaded(world, tx, tz)) {
                    continue;
                }
                Block b = world.getBlockAt(tx, targetY, tz);
                Material mat = b.getType();
                if (mat.isAir()) {
                    if (RegionJobSupport.canPlaceBlock(services, snapshot, owner, b)) {
                        airSlots.add(b);
                    }
                } else if (job.isBlockAllowed(mat, CustomBlockRegistry.identify(b))
                    && RegionJobSupport.canBreakBlock(services, snapshot, owner, b)) {
                    mineableSlots.add(b);
                }
            }
        }

        // Phase A: fill an empty slot with a generated block (vanilla or CraftEngine custom block)
        if (!airSlots.isEmpty()) {
            Block chosen = airSlots.get(ThreadLocalRandom.current().nextInt(airSlots.size()));
            if (!RegionJobSupport.firePreWorkEvent(snapshot, List.of(chosen), List.of(), List.of())) {
                return;
            }
            GeneratedTarget picked = pickResourceTarget(job, behavior);
            if (picked.customBlockSpec() != null) {
                if (!CustomBlockRegistry.place(chosen.getLocation(), picked.customBlockSpec())) {
                    chosen.setType(picked.vanillaMaterial() != null ? picked.vanillaMaterial() : Material.COBBLESTONE, false);
                }
            } else {
                chosen.setType(picked.vanillaMaterial() != null ? picked.vanillaMaterial() : Material.COBBLESTONE, false);
            }
            BlockPos pos = BlockPos.of(chosen.getLocation());
            actor.submitWorkOutcome(new WorkOutcome(1, List.of(), 0, List.of(pos), false));
            return;
        }

        // Phase B: mine one of the generated blocks with the effective (possibly enchanted) tool
        if (mineableSlots.isEmpty()) {
            return;
        }
        Block target = mineableSlots.get(ThreadLocalRandom.current().nextInt(mineableSlots.size()));
        if (!RegionJobSupport.firePreWorkEvent(snapshot, List.of(target), List.of(), List.of())) {
            return;
        }
        Material brokenType = target.getType();
        String customId = CustomBlockRegistry.identify(target);
        List<ItemStack> drops = RegionJobSupport.breakBlockAndCollectDrops(target, customId, handTool, false);

        int exp = ThreadLocalRandom.current().nextDouble(100.0) < level.dropExpChance()
            ? job.expFor(customId != null ? customId : brokenType.name(), brokenType.name())
            : 0;
        RegionJobSupport.ProcessedDrops processed = RegionJobSupport.processProducedDrops(
            services, world, snapshot, job, level, owner, drops
        );
        actor.submitWorkOutcome(WorkOutcome.processed(1, processed, exp, List.of(BlockPos.of(target.getLocation())), true));
    }

    private record GeneratedTarget(@Nullable Material vanillaMaterial, @Nullable String customBlockSpec) {
    }

    private static GeneratedTarget pickResourceTarget(JobSpec job, JobBehaviorSpec.GeneratorBehavior behavior) {
        List<JobBehaviorSpec.GeneratorLoot> loot = behavior.loot();
        if (!loot.isEmpty()) {
            double totalWeight = 0.0;
            for (JobBehaviorSpec.GeneratorLoot entry : loot) {
                if (isValidGeneratorLoot(entry)) {
                    totalWeight += Math.max(0.0, entry.weight());
                }
            }
            if (totalWeight > 0.0) {
                double r = ThreadLocalRandom.current().nextDouble(totalWeight);
                double acc = 0.0;
                JobBehaviorSpec.GeneratorLoot lastValid = null;
                for (JobBehaviorSpec.GeneratorLoot entry : loot) {
                    if (isValidGeneratorLoot(entry)) {
                        lastValid = entry;
                        acc += Math.max(0.0, entry.weight());
                        if (r <= acc) {
                            return new GeneratedTarget(entry.vanillaMaterial(), entry.customBlockId());
                        }
                    }
                }
                if (lastValid != null) {
                    return new GeneratedTarget(lastValid.vanillaMaterial(), lastValid.customBlockId());
                }
            }
        }
        List<String> list = new ArrayList<>(job.filterTargets());
        if (!list.isEmpty()) {
            String pick = list.get(ThreadLocalRandom.current().nextInt(list.size()));
            if (CustomBlockRegistry.hasPrefix(pick)) {
                return new GeneratedTarget(Material.COBBLESTONE, pick.toLowerCase(java.util.Locale.ROOT));
            }
            Material mat = PaperMaterials.find(pick);
            if (mat != null && mat.isBlock() && !mat.isAir()) {
                return new GeneratedTarget(mat, null);
            }
        }
        List<Material> resources = JobBehaviorSpec.GeneratorBehavior.DEFAULT_RESOURCES;
        return new GeneratedTarget(resources.get(ThreadLocalRandom.current().nextInt(resources.size())), null);
    }

    private static boolean isValidGeneratorLoot(JobBehaviorSpec.GeneratorLoot entry) {
        if (entry.isCustom()) {
            return true;
        }
        Material mat = entry.vanillaMaterial();
        return mat != null && mat.isBlock() && !mat.isAir();
    }
}
