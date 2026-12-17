package com.aether.minions.job;

import com.aether.minions.actor.MinionActor;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobBehaviorSpec;
import com.aether.minions.config.JobSpec;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Spawner minion strategy: periodically spawns configured mob types in safe open spots
 * within radius, guarded by a nearby mob density cap to prevent farm lag.
 */
public final class SpawnerJob implements JobStrategy {

    @Override
    public String id() {
        return "spawner";
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec defaultBehavior() {
        return com.aether.minions.config.JobBehaviorSpec.SpawnerBehavior.DEFAULT;
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec parseBehavior(@org.jetbrains.annotations.Nullable com.aether.config.view.ConfigSection sec) {
        return sec == null || sec.isEmpty() ? defaultBehavior() : com.aether.minions.config.JobBehaviorSpec.parseSpawner(sec);
    }

    @Override
    public java.util.List<com.aether.registry.SchemaDescriptor.FieldDescriptor> behaviorFields() {
        return java.util.List.of(
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("max-nearby-mobs", false, 12, 1.0, 128.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("max-range", false, 6, 1.0, 16.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("spawn-count", false, 1, 1.0, 16.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("baby", false, false),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("no-ai", false, false),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("require-darkness", false, false),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("max-light-level", false, 7, 0.0, 15.0)
        );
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
        JobBehaviorSpec.SpawnerBehavior behavior = job.behaviorAs(
            JobBehaviorSpec.SpawnerBehavior.class, JobBehaviorSpec.SpawnerBehavior.DEFAULT);
        int range = Math.max(1, Math.min(behavior.maxRange(), level.range() + UpgradeModuleService.extraRange(snapshot)));
        Location center = origin.toCenterLocation();
        if (center == null) {
            return;
        }

        int maxNearby = behavior.maxNearbyMobs();
        int nearbyLiving = 0;
        for (Entity e : world.getNearbyEntities(center, range + 2.0, 4.0, range + 2.0)) {
            if (e instanceof LivingEntity && !(e instanceof org.bukkit.entity.Player)) {
                nearbyLiving++;
                if (nearbyLiving >= maxNearby) {
                    return;
                }
            }
        }

        SpawnSelection selection = pickMobSelection(job, behavior);
        int remainingCapacity = Math.max(0, maxNearby - nearbyLiving);
        int toSpawn = Math.min(selection.count(), remainingCapacity);
        if (toSpawn <= 0) {
            return;
        }
        List<Location> locations = new ArrayList<>(toSpawn);
        for (int i = 0; i < toSpawn; i++) {
            Location loc = findSafeSpawnLocation(world, origin, range, behavior);
            if (loc != null) {
                locations.add(loc);
            }
        }
        if (locations.isEmpty()) {
            return;
        }
        if (!RegionJobSupport.firePreWorkEvent(snapshot, List.of(), List.of(), List.of())) {
            return;
        }
        List<BlockPos> points = new ArrayList<>(locations.size());
        int spawnedCount = 0;
        for (Location spawnLoc : locations) {
            try {
                Entity spawned = world.spawnEntity(spawnLoc, selection.entityType());
                if (behavior.baby() && spawned instanceof Ageable ageable) {
                    ageable.setBaby();
                }
                if (behavior.noAi() && spawned instanceof LivingEntity living) {
                    living.setAI(false);
                }
                points.add(BlockPos.of(spawnLoc));
                spawnedCount++;
            } catch (Throwable ignored) {
            }
        }
        if (spawnedCount > 0) {
            actor.submitWorkOutcome(new WorkOutcome(spawnedCount, List.of(), 0, points, true));
        }
    }

    private record SpawnSelection(EntityType entityType, int count) {
    }

    private static SpawnSelection pickMobSelection(JobSpec job, JobBehaviorSpec.SpawnerBehavior behavior) {
        List<JobBehaviorSpec.SpawnerMobSpec> mobs = behavior.mobs();
        if (!mobs.isEmpty()) {
            record ResolvedMob(EntityType entityType, double weight, int count) {
            }
            List<ResolvedMob> resolved = new ArrayList<>(mobs.size());
            double totalWeight = 0.0;
            for (JobBehaviorSpec.SpawnerMobSpec spec : mobs) {
                EntityType et = parseSpawnableEntityType(spec.entityType());
                if (et != null) {
                    double w = Math.max(0.0, spec.weight());
                    resolved.add(new ResolvedMob(et, w, Math.max(1, spec.count())));
                    totalWeight += w;
                }
            }
            if (!resolved.isEmpty() && totalWeight > 0.0) {
                double r = ThreadLocalRandom.current().nextDouble(totalWeight);
                double acc = 0.0;
                for (ResolvedMob candidate : resolved) {
                    acc += candidate.weight();
                    if (r <= acc) {
                        return new SpawnSelection(candidate.entityType(), candidate.count());
                    }
                }
                ResolvedMob last = resolved.getLast();
                return new SpawnSelection(last.entityType(), last.count());
            }
        }
        return new SpawnSelection(pickEntityType(job), Math.max(1, behavior.spawnCount()));
    }

    private static @org.jetbrains.annotations.Nullable EntityType parseSpawnableEntityType(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        EntityType parsed = null;
        if (Bukkit.getServer() != null) {
            NamespacedKey key = NamespacedKey.fromString(trimmed.toLowerCase(java.util.Locale.ROOT));
            if (key != null) {
                parsed = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENTITY_TYPE).get(key);
            }
        } else {
            try {
                parsed = EntityType.valueOf(trimmed.toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return (parsed != null && parsed.isSpawnable() && parsed.isAlive()) ? parsed : null;
    }

    private static EntityType pickEntityType(JobSpec job) {
        List<String> entries = new java.util.ArrayList<>(job.filterTargets());
        if (!entries.isEmpty()) {
            String raw = entries.get(ThreadLocalRandom.current().nextInt(entries.size()));
            EntityType parsed = parseSpawnableEntityType(raw);
            if (parsed != null) {
                return parsed;
            }
        }
        return EntityType.ZOMBIE;
    }

    private static Location findSafeSpawnLocation(
        World world,
        BlockPos origin,
        int range,
        JobBehaviorSpec.SpawnerBehavior behavior
    ) {
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        boolean requireDarkness = behavior.requireDarkness();
        int maxLight = behavior.maxLightLevel();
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
                if (requireDarkness && feet.getLightLevel() > maxLight) {
                    continue;
                }
                return new Location(world, tx + 0.5, origin.y(), tz + 0.5);
            }
        }
        return null;
    }
}
