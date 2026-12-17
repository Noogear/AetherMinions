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
import org.bukkit.Tag;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Lumberjack strategy: harvests tree columns (logs + canopies up to {@code maxTreeHeight}) inside
 * the configured square radius on the region thread and replants matching saplings on fertile soil.
 */
public final class LumberjackJob implements JobStrategy {

    @Override
    public String id() {
        return "lumberjack";
    }

    @Override
    public String defaultAnimationId() {
        return "chop";
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec defaultBehavior() {
        return com.aether.minions.config.JobBehaviorSpec.LumberjackBehavior.DEFAULT;
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec parseBehavior(@org.jetbrains.annotations.Nullable com.aether.config.view.ConfigSection sec) {
        return sec == null || sec.isEmpty() ? defaultBehavior() : com.aether.minions.config.JobBehaviorSpec.parseLumberjack(sec);
    }

    @Override
    public @org.jetbrains.annotations.Nullable org.bukkit.Material offlineSampleMaterial(JobSpec job) {
        return com.aether.minions.runtime.OfflineCatchupService.firstValidBlockMaterial(job, org.bukkit.Material.OAK_LOG);
    }

    @Override
    public List<com.aether.registry.SchemaDescriptor.FieldDescriptor> behaviorFields() {
        return List.of(
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("max-tree-height", false, 12, 4.0, 32.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("leaf-extra-range", false, 2, 0.0, 6.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("plant-saplings", false, true),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("collect-logs", false, true),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("collect-leaves", false, true)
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

        JobBehaviorSpec.LumberjackBehavior behavior = job.behaviorAs(
            JobBehaviorSpec.LumberjackBehavior.class, JobBehaviorSpec.LumberjackBehavior.DEFAULT);
        Player owner = Bukkit.getPlayer(snapshot.ownerId());
        int range = level.range() + UpgradeModuleService.extraRange(snapshot);
        int leafRange = range + behavior.leafExtraRange();
        int maxH = Math.min(world.getMaxHeight() - origin.y() - 1, behavior.maxTreeHeight());

        List<Block> harvestBlocks = new ArrayList<>();
        List<Block> logBasesToReplant = new ArrayList<>();
        List<Material> baseLogMaterials = new ArrayList<>();
        List<@Nullable String> baseCustomLogIds = new ArrayList<>();
        boolean checkCustomBlocks = !behavior.extraCustomLogs().isEmpty()
            || !behavior.extraCustomLeaves().isEmpty()
            || job.hasCustomFilterTargets();

        for (int dx = -leafRange; dx <= leafRange; dx++) {
            for (int dz = -leafRange; dz <= leafRange; dz++) {
                if (dx == 0 && dz == 0) {
                    continue;
                }
                boolean insideLogRange = Math.abs(dx) <= range && Math.abs(dz) <= range;
                int tx = origin.x() + dx;
                int tz = origin.z() + dz;
                if (!RegionJobSupport.isBlockLoaded(world, tx, tz)) {
                    continue;
                }
                for (int dy = 0; dy <= maxH; dy++) {
                    Block block = world.getBlockAt(tx, origin.y() + dy, tz);
                    Material mat = block.getType();
                    if (mat == Material.DIRT) {
                        break;
                    }
                    String customId = (checkCustomBlocks && !mat.isAir()) ? CustomBlockRegistry.identify(block) : null;
                    String normCustom = customId != null ? JobSpec.normalizeTargetKey(customId) : null;
                    boolean isLog = insideLogRange
                        && (isLogMaterial(mat, behavior) || (normCustom != null && behavior.extraCustomLogs().contains(normCustom)));
                    boolean isLeaf = !isLog
                        && (isLeafMaterial(mat, behavior) || (normCustom != null && behavior.extraCustomLeaves().contains(normCustom)));
                    if (!isLog && !isLeaf) {
                        continue;
                    }
                    if (!job.isBlockAllowed(mat, customId)) {
                        continue;
                    }
                    if (!RegionJobSupport.canBreakBlock(services, snapshot, owner, block)) {
                        continue;
                    }
                    harvestBlocks.add(block);
                    if (isLog && isSoilAllowed(block.getRelative(BlockFace.DOWN).getType(), behavior)) {
                        logBasesToReplant.add(block);
                        baseLogMaterials.add(mat);
                        baseCustomLogIds.add(normCustom);
                    }
                }
            }
        }

        if (harvestBlocks.isEmpty() || !RegionJobSupport.firePreWorkEvent(snapshot, harvestBlocks, List.of(), List.of())) {
            return;
        }

        List<ItemStack> drops = new ArrayList<>();
        List<BlockPos> points = new ArrayList<>(harvestBlocks.size());
        int felledWorkCount = 0;
        int exp = 0;

        for (Block block : harvestBlocks) {
            Material mat = block.getType();
            String customId = checkCustomBlocks ? CustomBlockRegistry.identify(block) : null;
            String normCustom = customId != null ? JobSpec.normalizeTargetKey(customId) : null;
            boolean isLog = isLogMaterial(mat, behavior) || (normCustom != null && behavior.extraCustomLogs().contains(normCustom));
            if (isLog) {
                felledWorkCount++;
                if (behavior.collectLogs()) {
                    drops.addAll(RegionJobSupport.breakBlockAndCollectDrops(block, customId, handTool, true));
                } else if (customId == null || !CustomBlockRegistry.remove(block)) {
                    block.setType(Material.AIR, true);
                }
            } else {
                if (behavior.collectLeaves()) {
                    if (customId != null) {
                        drops.addAll(RegionJobSupport.breakBlockAndCollectDrops(block, customId, handTool, true));
                    } else {
                        collectLeafDrop(block, mat, handTool, drops);
                        block.setType(Material.AIR, true);
                    }
                } else if (customId == null || !CustomBlockRegistry.remove(block)) {
                    block.setType(Material.AIR, true);
                }
            }
            if (isLog && points.size() < 24) {
                points.add(new BlockPos(origin.world(), block.getX(), block.getY(), block.getZ()));
            }
            if (isLog && ThreadLocalRandom.current().nextDouble(100.0) < level.dropExpChance()) {
                exp += job.expFor(customId != null ? customId : mat.name(), mat.name());
            }
        }

        if (behavior.plantSaplings()) {
            for (int i = 0; i < logBasesToReplant.size(); i++) {
                Block base = logBasesToReplant.get(i);
                Block soil = base.getRelative(BlockFace.DOWN);
                if (isSoilAllowed(soil.getType(), behavior) && RegionJobSupport.canPlaceBlock(services, snapshot, owner, base)) {
                    String customLogKey = baseCustomLogIds.get(i);
                    String customSapling = customLogKey != null
                        ? behavior.extraCustomSaplings().get(customLogKey)
                        : behavior.extraCustomSaplings().get(baseLogMaterials.get(i).name());
                    if (customSapling != null) {
                        if (CustomBlockRegistry.hasPrefix(customSapling)) {
                            CustomBlockRegistry.place(base.getLocation(), customSapling);
                        } else {
                            Material sapMat = PaperMaterials.find(customSapling);
                            if (sapMat != null) {
                                base.setType(sapMat, true);
                            }
                        }
                        continue;
                    }
                    Material sapling = mapSapling(baseLogMaterials.get(i), behavior);
                    if (sapling != null) {
                        base.setType(sapling, true);
                    }
                }
            }
        }

        RegionJobSupport.ProcessedDrops processed = RegionJobSupport.processProducedDrops(
            services, world, snapshot, job, level, owner, drops
        );
        int finalWork = felledWorkCount > 0 ? felledWorkCount : harvestBlocks.size();
        actor.submitWorkOutcome(WorkOutcome.processed(finalWork, processed, exp, points, true));
    }

    private static void collectLeafDrop(Block block, Material mat, ItemStack tool, List<ItemStack> drops) {
        if (mat == Material.NETHER_WART_BLOCK || mat == Material.WARPED_WART_BLOCK || mat == Material.FLOWERING_AZALEA) {
            drops.add(ItemStack.of(mat, 1));
            return;
        }
        drops.addAll(block.getDrops(tool));
    }

    private static boolean isLogMaterial(Material mat, JobBehaviorSpec.LumberjackBehavior behavior) {
        return Tag.LOGS.isTagged(mat)
            || mat == Material.CRIMSON_STEM
            || mat == Material.WARPED_STEM
            || mat == Material.MANGROVE_ROOTS
            || mat == Material.MUDDY_MANGROVE_ROOTS
            || behavior.extraLogs().contains(mat);
    }

    private static boolean isLeafMaterial(Material mat, JobBehaviorSpec.LumberjackBehavior behavior) {
        return Tag.LEAVES.isTagged(mat)
            || mat == Material.NETHER_WART_BLOCK
            || mat == Material.WARPED_WART_BLOCK
            || mat == Material.SHROOMLIGHT
            || mat == Material.AZALEA_LEAVES
            || mat == Material.FLOWERING_AZALEA_LEAVES
            || mat == Material.MANGROVE_PROPAGULE
            || behavior.extraLeaves().contains(mat);
    }

    private static boolean isSoilAllowed(Material soil, JobBehaviorSpec.LumberjackBehavior behavior) {
        boolean matched = behavior.soilTargets().contains(soil.name());
        return behavior.soilFilterMode().allows(matched);
    }

    private static @Nullable Material mapSapling(Material log, JobBehaviorSpec.LumberjackBehavior behavior) {
        Material custom = behavior.extraSaplings().get(log);
        if (custom != null) {
            return custom;
        }
        return switch (log) {
            case OAK_LOG, OAK_WOOD -> Material.OAK_SAPLING;
            case SPRUCE_LOG, SPRUCE_WOOD -> Material.SPRUCE_SAPLING;
            case BIRCH_LOG, BIRCH_WOOD -> Material.BIRCH_SAPLING;
            case JUNGLE_LOG, JUNGLE_WOOD -> Material.JUNGLE_SAPLING;
            case ACACIA_LOG, ACACIA_WOOD -> Material.ACACIA_SAPLING;
            case DARK_OAK_LOG, DARK_OAK_WOOD -> Material.DARK_OAK_SAPLING;
            case CHERRY_LOG, CHERRY_WOOD -> Material.CHERRY_SAPLING;
            case PALE_OAK_LOG, PALE_OAK_WOOD -> Material.PALE_OAK_SAPLING;
            case MANGROVE_LOG, MANGROVE_WOOD -> Material.MANGROVE_PROPAGULE;
            case CRIMSON_STEM -> Material.CRIMSON_FUNGUS;
            case WARPED_STEM -> Material.WARPED_FUNGUS;
            default -> null;
        };
    }
}
