package com.aether.minions.job;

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
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.Ageable;
import org.bukkit.block.data.type.Farmland;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Farmer strategy: tills configured fertile soil at foot level into hydrated farmland and
 * harvests mature crops (resetting crop growth without uprooting seeds).
 */
public final class FarmerJob implements JobStrategy {

    @Override
    public String id() {
        return "farmer";
    }

    @Override
    public String defaultAnimationId() {
        return "harvest";
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec defaultBehavior() {
        return com.aether.minions.config.JobBehaviorSpec.FarmerBehavior.DEFAULT;
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec parseBehavior(@org.jetbrains.annotations.Nullable com.aether.config.view.ConfigSection sec) {
        return sec == null || sec.isEmpty() ? defaultBehavior() : com.aether.minions.config.JobBehaviorSpec.parseFarmer(sec);
    }

    @Override
    public @org.jetbrains.annotations.Nullable org.bukkit.Material offlineSampleMaterial(JobSpec job) {
        return org.bukkit.Material.WHEAT;
    }

    @Override
    public List<com.aether.registry.SchemaDescriptor.FieldDescriptor> behaviorFields() {
        return List.of(
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("harvest-tall-crops", false, true),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("tall-crop-max-height", false, 3, 1.0, 16.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("till-soil", false, true),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("replant-crops", false, true),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("hydrate-farmland", false, true)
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

        JobBehaviorSpec.FarmerBehavior behavior = job.behaviorAs(
            JobBehaviorSpec.FarmerBehavior.class, JobBehaviorSpec.FarmerBehavior.DEFAULT);
        Player owner = Bukkit.getPlayer(snapshot.ownerId());
        int range = level.range() + UpgradeModuleService.extraRange(snapshot);
        List<Block> cropsToHarvest = new ArrayList<>();
        List<Block> soilsToTill = new ArrayList<>();
        boolean checkCustomCrops = job.hasCustomFilterTargets();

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

                Block cropBlock = world.getBlockAt(tx, origin.y(), tz);
                Material cropMat = cropBlock.getType();
                if (!cropMat.isAir()) {
                    if (checkCustomCrops) {
                        String customId = CustomBlockRegistry.identify(cropBlock);
                        if (customId != null) {
                            if (job.isBlockAllowed(cropMat, customId)
                                && RegionJobSupport.canBreakBlock(services, snapshot, owner, cropBlock)) {
                                cropsToHarvest.add(cropBlock);
                            }
                            continue;
                        }
                    }
                    if (behavior.harvestTallCrops() && behavior.tallCrops().contains(cropMat)) {
                        for (int dy = behavior.tallCropMaxHeight(); dy >= 1; dy--) {
                            Block upper = world.getBlockAt(tx, origin.y() + dy, tz);
                            Material upMat = upper.getType();
                            if (upMat == cropMat
                                && job.isTargetAllowed(upMat.name())
                                && RegionJobSupport.canBreakBlock(services, snapshot, owner, upper)) {
                                cropsToHarvest.add(upper);
                            }
                        }
                        continue;
                    }
                    if (isHarvestableCrop(cropBlock, cropMat) && job.isTargetAllowed(cropMat.name())) {
                        if (RegionJobSupport.canBreakBlock(services, snapshot, owner, cropBlock)) {
                            cropsToHarvest.add(cropBlock);
                        }
                        continue;
                    }
                }

                if (behavior.tillSoil() && cropMat.isAir()) {
                    Block below = world.getBlockAt(tx, origin.y() - 1, tz);
                    Material belowMat = below.getType();
                    boolean soilMatched = behavior.soilTargets().contains(belowMat.name());
                    if (behavior.soilFilterMode().allows(soilMatched)
                        && belowMat != Material.FARMLAND
                        && RegionJobSupport.canPlaceBlock(services, snapshot, owner, below)) {
                        soilsToTill.add(below);
                    }
                }
            }
        }

        if (cropsToHarvest.isEmpty() && soilsToTill.isEmpty()) {
            return;
        }

        List<Block> allAffected = new ArrayList<>(cropsToHarvest.size() + soilsToTill.size());
        allAffected.addAll(cropsToHarvest);
        allAffected.addAll(soilsToTill);
        if (!RegionJobSupport.firePreWorkEvent(snapshot, allAffected, List.of(), List.of())) {
            return;
        }

        for (Block soil : soilsToTill) {
            soil.setType(Material.FARMLAND, false);
            if (behavior.hydrateFarmland() && soil.getBlockData() instanceof Farmland farmland) {
                farmland.setMoisture(farmland.getMaximumMoisture());
                soil.setBlockData(farmland, false);
            }
        }

        List<ItemStack> drops = new ArrayList<>();
        List<BlockPos> points = new ArrayList<>(cropsToHarvest.size());
        int exp = 0;

        for (Block crop : cropsToHarvest) {
            Material mat = crop.getType();
            String customId = checkCustomCrops ? CustomBlockRegistry.identify(crop) : null;
            if (customId != null) {
                drops.addAll(RegionJobSupport.breakBlockAndCollectDrops(crop, customId, handTool, true));
            } else {
                if (mat == Material.SWEET_BERRY_BUSH) {
                    int minBerries = Math.max(1, behavior.sweetBerryMin());
                    int maxBerries = Math.max(minBerries, behavior.sweetBerryMax());
                    int berryCount = minBerries == maxBerries
                        ? minBerries
                        : ThreadLocalRandom.current().nextInt(minBerries, maxBerries + 1);
                    drops.add(ItemStack.of(Material.SWEET_BERRIES, berryCount));
                } else {
                    drops.addAll(crop.getDrops(handTool));
                }
                resetOrClearCrop(crop, mat, behavior);
            }
            if (points.size() < 24) {
                points.add(new BlockPos(origin.world(), crop.getX(), crop.getY(), crop.getZ()));
            }
            if (ThreadLocalRandom.current().nextDouble(100.0) < level.dropExpChance()) {
                exp += job.expFor(customId != null ? customId : mat.name(), mat.name());
            }
        }

        RegionJobSupport.ProcessedDrops processed = RegionJobSupport.processProducedDrops(
            services, world, snapshot, job, level, owner, drops
        );
        actor.submitWorkOutcome(WorkOutcome.processed(cropsToHarvest.size(), processed, exp, points, !cropsToHarvest.isEmpty()));
    }

    private static boolean isHarvestableCrop(Block block, Material mat) {
        if (mat == Material.MELON || mat == Material.PUMPKIN || mat == Material.TORCHFLOWER) {
            return true;
        }
        if (block.getBlockData() instanceof Ageable ageable) {
            if (mat == Material.MELON_STEM || mat == Material.PUMPKIN_STEM
                || mat == Material.ATTACHED_MELON_STEM || mat == Material.ATTACHED_PUMPKIN_STEM) {
                return false;
            }
            if (mat == Material.SWEET_BERRY_BUSH) {
                return ageable.getAge() >= 2;
            }
            return ageable.getAge() >= ageable.getMaximumAge();
        }
        return false;
    }

    private static void resetOrClearCrop(Block crop, Material mat, JobBehaviorSpec.FarmerBehavior behavior) {
        if (behavior.tallCrops().contains(mat) || mat == Material.MELON || mat == Material.PUMPKIN || mat == Material.TORCHFLOWER) {
            crop.setType(Material.AIR, true);
            return;
        }
        if (mat == Material.PITCHER_CROP) {
            Block up = crop.getRelative(BlockFace.UP);
            if (up.getType() == Material.PITCHER_CROP) {
                up.setType(Material.AIR, false);
            }
        }
        if (behavior.replantCrops() && crop.getBlockData() instanceof Ageable ageable) {
            ageable.setAge(mat == Material.SWEET_BERRY_BUSH ? 1 : 0);
            crop.setBlockData(ageable, true);
        } else {
            crop.setType(Material.AIR, true);
        }
    }
}
