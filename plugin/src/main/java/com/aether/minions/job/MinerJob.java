package com.aether.minions.job;

import com.aether.item.CustomBlockRegistry;
import com.aether.minions.actor.MinionActor;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionFacing;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobBehaviorSpec;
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
 * Miner strategy: inspects and breaks blocks in a straight horizontal line ahead of the
 * minion's {@link MinionFacing} direction inside the owner chunk's Folia region thread.
 */
public final class MinerJob implements JobStrategy {

    @Override
    public String id() {
        return "miner";
    }

    @Override
    public boolean allowsIdleHeadLook() {
        return false;
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec defaultBehavior() {
        return com.aether.minions.config.JobBehaviorSpec.MinerBehavior.DEFAULT;
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec parseBehavior(@org.jetbrains.annotations.Nullable com.aether.config.view.ConfigSection sec) {
        return sec == null || sec.isEmpty() ? defaultBehavior() : com.aether.minions.config.JobBehaviorSpec.parseMiner(sec);
    }

    @Override
    public @org.jetbrains.annotations.Nullable org.bukkit.Material offlineSampleMaterial(JobSpec job) {
        return com.aether.minions.runtime.OfflineCatchupService.firstValidBlockMaterial(job, org.bukkit.Material.COBBLESTONE);
    }

    @Override
    public List<com.aether.registry.SchemaDescriptor.FieldDescriptor> behaviorFields() {
        return List.of(
                com.aether.registry.SchemaDescriptor.FieldDescriptor.choice("scan-mode", false, List.of("LINE", "PLANE", "CUBE"), "LINE"),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("y-offset", false, 0, -4.0, 4.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("plane-width", false, 3, 1.0, 11.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("plane-height", false, 3, 1.0, 8.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("max-blocks-per-cycle", false, 0, 0.0, 64.0)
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

        MinionFacing facing = snapshot.facing();
        Player owner = Bukkit.getPlayer(snapshot.ownerId());
        JobBehaviorSpec.MinerBehavior behavior = job.behaviorAs(
            JobBehaviorSpec.MinerBehavior.class, JobBehaviorSpec.MinerBehavior.DEFAULT);
        String scanMode = behavior.scanMode();
        int yOff = behavior.yOffset();
        int range = level.range() + UpgradeModuleService.extraRange(snapshot);
        List<Block> candidates = new ArrayList<>();

        if ("CUBE".equals(scanMode)) {
            for (int dx = -range; dx <= range; dx++) {
                for (int dz = -range; dz <= range; dz++) {
                    int tx = origin.x() + dx;
                    int tz = origin.z() + dz;
                    if (!RegionJobSupport.isBlockLoaded(world, tx, tz)) {
                        continue;
                    }
                    int halfH = Math.max(0, (behavior.planeHeight() - 1) / 2);
                    for (int dy = yOff - halfH; dy <= yOff + halfH; dy++) {
                        if (dx == 0 && dz == 0 && (dy == 0 || dy == -1)) {
                            continue;
                        }
                        Block target = world.getBlockAt(tx, origin.y() + dy, tz);
                        Material mat = target.getType();
                        if (!mat.isAir()) {
                            String customId = CustomBlockRegistry.identify(target);
                            if (job.isBlockAllowed(mat, customId)
                                && RegionJobSupport.canBreakBlock(services, snapshot, owner, target)) {
                                candidates.add(target);
                            }
                        }
                    }
                }
            }
        } else if ("FRONT_PLANE".equals(scanMode)) {
            int halfH = Math.max(0, (behavior.planeHeight() - 1) / 2);
            int halfW = Math.max(0, (behavior.planeWidth() - 1) / 2);
            int latX = facing.stepZ();
            int latZ = facing.stepX();
            for (int i = 1; i <= range; i++) {
                for (int side = -halfW; side <= halfW; side++) {
                    int tx = origin.x() + facing.stepX() * i + latX * side;
                    int tz = origin.z() + facing.stepZ() * i + latZ * side;
                    if (!RegionJobSupport.isBlockLoaded(world, tx, tz)) {
                        continue;
                    }
                    for (int dy = yOff - halfH; dy <= yOff + halfH; dy++) {
                        Block target = world.getBlockAt(tx, origin.y() + dy, tz);
                        Material mat = target.getType();
                        if (!mat.isAir()) {
                            String customId = CustomBlockRegistry.identify(target);
                            if (job.isBlockAllowed(mat, customId)
                                && RegionJobSupport.canBreakBlock(services, snapshot, owner, target)) {
                                candidates.add(target);
                            }
                        }
                    }
                }
            }
        } else {
            for (int i = 1; i <= range; i++) {
                int tx = origin.x() + facing.stepX() * i;
                int tz = origin.z() + facing.stepZ() * i;
                if (!RegionJobSupport.isBlockLoaded(world, tx, tz)) {
                    continue;
                }
                Block target = world.getBlockAt(tx, origin.y() + yOff, tz);
                Material mat = target.getType();
                if (mat.isAir()) {
                    continue;
                }
                String customId = CustomBlockRegistry.identify(target);
                if (!job.isBlockAllowed(mat, customId)) {
                    continue;
                }
                if (RegionJobSupport.canBreakBlock(services, snapshot, owner, target)) {
                    candidates.add(target);
                }
            }
        }

        int maxBlocks = behavior.maxBlocksPerCycle();
        if (maxBlocks > 0 && candidates.size() > maxBlocks) {
            candidates = new ArrayList<>(candidates.subList(0, maxBlocks));
        }
        if (candidates.isEmpty() || !RegionJobSupport.firePreWorkEvent(snapshot, candidates, List.of(), List.of())) {
            return;
        }

        List<ItemStack> drops = new ArrayList<>();
        List<BlockPos> points = new ArrayList<>(candidates.size());
        int exp = 0;

        for (Block block : candidates) {
            Material mat = block.getType();
            String customId = CustomBlockRegistry.identify(block);
            drops.addAll(RegionJobSupport.breakBlockAndCollectDrops(block, customId, handTool, true));
            if (points.size() < 24) {
                points.add(new BlockPos(origin.world(), block.getX(), block.getY(), block.getZ()));
            }
            if (ThreadLocalRandom.current().nextDouble(100.0) < level.dropExpChance()) {
                exp += job.expFor(customId != null ? customId : mat.name(), mat.name());
            }
        }

        RegionJobSupport.ProcessedDrops processed = RegionJobSupport.processProducedDrops(
            services, world, snapshot, job, level, owner, drops
        );
        actor.submitWorkOutcome(WorkOutcome.processed(candidates.size(), processed, exp, points, true));
    }
}
