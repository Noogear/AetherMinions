package com.aether.minions.job;

import com.aether.minions.actor.MinionActor;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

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
        int range = Math.max(1, Math.min(job.extras().generatorMaxRange(), level.range() + UpgradeModuleService.extraRange(snapshot)));
        int targetY = origin.y() + job.extras().generatorYOffset();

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
                } else if (job.isTargetAllowed(mat.name())
                    && RegionJobSupport.canBreakBlock(services, snapshot, owner, b)) {
                    mineableSlots.add(b);
                }
            }
        }

        // Phase A: fill an empty slot with a generated block
        if (!airSlots.isEmpty()) {
            Block chosen = airSlots.get(ThreadLocalRandom.current().nextInt(airSlots.size()));
            if (!RegionJobSupport.firePreWorkEvent(snapshot, List.of(chosen), List.of(), List.of())) {
                return;
            }
            Material mat = pickResourceMaterial(job);
            chosen.setType(mat, false);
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
        List<ItemStack> drops = new ArrayList<>(target.getDrops(handTool));
        target.setType(Material.AIR, false);

        int exp = ThreadLocalRandom.current().nextDouble(100.0) < level.dropExpChance()
            ? job.expFor(brokenType.name())
            : 0;
        RegionJobSupport.ProcessedDrops processed = RegionJobSupport.processProducedDrops(
            services, world, snapshot, job, level, owner, drops
        );
        actor.submitWorkOutcome(WorkOutcome.processed(1, processed, exp, List.of(BlockPos.of(target.getLocation())), true));
    }

    private static Material pickResourceMaterial(JobSpec job) {
        List<JobSpec.GeneratorLoot> loot = job.extras().generatorLoot();
        if (!loot.isEmpty()) {
            double totalWeight = 0.0;
            for (JobSpec.GeneratorLoot entry : loot) {
                Material mat = entry.material();
                if (mat != null && mat.isBlock() && !mat.isAir()) {
                    totalWeight += Math.max(0.0, entry.weight());
                }
            }
            if (totalWeight > 0.0) {
                double r = ThreadLocalRandom.current().nextDouble(totalWeight);
                double acc = 0.0;
                Material lastValid = null;
                for (JobSpec.GeneratorLoot entry : loot) {
                    Material mat = entry.material();
                    if (mat != null && mat.isBlock() && !mat.isAir()) {
                        lastValid = mat;
                        acc += Math.max(0.0, entry.weight());
                        if (r <= acc) {
                            return mat;
                        }
                    }
                }
                if (lastValid != null) {
                    return lastValid;
                }
            }
        }
        List<String> list = new ArrayList<>(job.filterTargets());
        if (!list.isEmpty()) {
            String pick = list.get(ThreadLocalRandom.current().nextInt(list.size()));
            Material mat = Material.matchMaterial(pick);
            if (mat != null && mat.isBlock() && !mat.isAir()) {
                return mat;
            }
        }
        List<Material> resources = JobSpec.JobExtras.DEFAULT_GENERATOR_RESOURCES;
        return resources.get(ThreadLocalRandom.current().nextInt(resources.size()));
    }
}
