package com.aether.minions.job;

import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;

import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Spawner minion strategy: periodically spawns configured mob types in safe open spots
 * within radius, guarded by a nearby mob density cap to prevent farm lag.
 */
public final class SpawnerJob implements JobStrategy {

    private static final int MAX_NEARBY_MOBS = 12;

    @Override
    public String id() {
        return "spawner";
    }

    @Override
    public boolean requiresAvailableStorage() {
        return false;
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
        boolean submitted = dispatcher.submitChunkTask(snapshot.position(), () -> {
            try {
                runRegionStep(actor, job, level, snapshot, services);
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
        JobServices services
    ) {
        BlockPos origin = snapshot.position();
        World world = RegionJobSupport.resolveLoadedWorld(origin);
        if (world == null) {
            return;
        }
        int range = Math.max(1, Math.min(6, level.range() + UpgradeModuleService.extraRange(snapshot)));
        Location center = origin.toCenterLocation();
        if (center == null) {
            return;
        }

        int nearbyLiving = 0;
        for (Entity e : world.getNearbyEntities(center, range + 2.0, 4.0, range + 2.0)) {
            if (e instanceof LivingEntity && !(e instanceof org.bukkit.entity.Player)) {
                nearbyLiving++;
                if (nearbyLiving >= MAX_NEARBY_MOBS) {
                    return;
                }
            }
        }

        EntityType type = pickEntityType(job);
        Location spawnLoc = findSafeSpawnLocation(world, origin, range);
        if (spawnLoc == null) {
            return;
        }
        if (!RegionJobSupport.firePreWorkEvent(snapshot, List.of(), List.of(), List.of())) {
            return;
        }
        try {
            world.spawnEntity(spawnLoc, type);
            actor.submitWorkOutcome(new WorkOutcome(1, List.of(), 0, List.of(BlockPos.of(spawnLoc)), true));
        } catch (Throwable ignored) {
        }
    }

    private static EntityType pickEntityType(JobSpec job) {
        List<String> entries = new java.util.ArrayList<>(job.filterTargets());
        if (entries != null && !entries.isEmpty()) {
            String raw = entries.get(ThreadLocalRandom.current().nextInt(entries.size()));
            try {
                EntityType parsed = EntityType.valueOf(raw.trim().toUpperCase());
                if (parsed.isSpawnable() && parsed.isAlive()) {
                    return parsed;
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        return EntityType.ZOMBIE;
    }

    private static Location findSafeSpawnLocation(World world, BlockPos origin, int range) {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        for (int attempt = 0; attempt < 8; attempt++) {
            int dx = rnd.nextInt(-range, range + 1);
            int dz = rnd.nextInt(-range, range + 1);
            if (dx == 0 && dz == 0) {
                continue;
            }
            int tx = origin.x() + dx;
            int tz = origin.z() + dz;
            if (!RegionJobSupport.isBlockLoaded(world, tx, tz)) {
                continue;
            }
            Block floor = world.getBlockAt(tx, origin.y() - 1, tz);
            Block feet = world.getBlockAt(tx, origin.y(), tz);
            Block head = world.getBlockAt(tx, origin.y() + 1, tz);
            if (floor.getType().isSolid() && feet.getType().isAir() && head.getType().isAir()) {
                return new Location(world, tx + 0.5, origin.y(), tz + 0.5);
            }
        }
        return null;
    }
}
