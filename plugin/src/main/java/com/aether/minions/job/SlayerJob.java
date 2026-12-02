package com.aether.minions.job;

import com.aether.minions.actor.MinionActor;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Slayer strategy: damages nearby allowed mobs on the region thread and safely captures
 * loot from lethal hits into minion storage or a linked chest without losing custom drops.
 */
public final class SlayerJob implements JobStrategy {

    private static final ThreadLocal<DeathCapture> ACTIVE_CAPTURE = new ThreadLocal<>();

    public static final class DeathCapture {
        final UUID targetEntityId;
        final boolean captureToStorage;
        final List<ItemStack> drops = new ArrayList<>();
        boolean died;
        int droppedExp;

        DeathCapture(UUID targetEntityId, boolean captureToStorage) {
            this.targetEntityId = targetEntityId;
            this.captureToStorage = captureToStorage;
        }
    }

    public static void handleEntityDeathEvent(EntityDeathEvent event) {
        DeathCapture capture = ACTIVE_CAPTURE.get();
        if (capture == null || !capture.targetEntityId.equals(event.getEntity().getUniqueId())) {
            return;
        }
        capture.died = true;
        if (capture.captureToStorage && !event.getDrops().isEmpty()) {
            for (ItemStack drop : event.getDrops()) {
                if (drop != null && !drop.getType().isAir() && drop.getAmount() > 0) {
                    capture.drops.add(drop.clone());
                }
            }
            event.getDrops().clear();
        }
        if (capture.captureToStorage && event.getDroppedExp() > 0) {
            capture.droppedExp += event.getDroppedExp();
            event.setDroppedExp(0);
        }
    }

    @Override
    public String id() {
        return "slayer";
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

        JobSpec.JobExtras extras = job.extras();
        int maxTargets = extras.slayerMaxTargetsPerTick();
        double range = level.range();
        Location center = origin.toCenterLocation();
        Collection<Entity> nearby = world.getNearbyEntities(center, range, range, range);
        List<LivingEntity> targets = new ArrayList<>();

        for (Entity entity : nearby) {
            if (!(entity instanceof LivingEntity living)) {
                continue;
            }
            if (living instanceof Player || living instanceof ArmorStand) {
                continue;
            }
            if (living.isDead() || living.getHealth() <= 0.0) {
                continue;
            }
            if (!job.isTargetAllowed(living.getType().name())) {
                continue;
            }
            targets.add(living);
            if (maxTargets > 0 && targets.size() >= maxTargets) {
                break;
            }
        }

        if (targets.isEmpty() || !RegionJobSupport.firePreWorkEvent(snapshot, List.of(), targets, List.of())) {
            return;
        }

        Player onlineOwner = Bukkit.getPlayer(snapshot.ownerId());
        boolean collectLoot = snapshot.linkedChest() != null
            || level.autoSell()
            || !snapshot.settings().storageEnabled()
            || snapshot.totalStoredItems() < snapshot.maxStorageItems()
            || services.config().main().gameplay().overflowPolicy() == com.aether.minions.config.MainConfig.OverflowPolicy.DROP;

        ItemStack customWeapon = services.config().main().gameplay().tools().enabled() && snapshot.hasCustomTool()
            ? ToolSupport.deserializeTool(snapshot.customToolBytes())
            : null;
        double effectiveDamage = computeWeaponDamage(level, extras);
        int fireAspect = customWeapon != null
            ? customWeapon.getEnchantmentLevel(org.bukkit.enchantments.Enchantment.FIRE_ASPECT)
            : (extras.slayerScaleWithTool() && level.handTool() != null
                ? level.handTool().enchantments().getOrDefault(org.bukkit.NamespacedKey.minecraft("fire_aspect"), 0)
                : 0);
        int looting = customWeapon != null
            ? customWeapon.getEnchantmentLevel(org.bukkit.enchantments.Enchantment.LOOTING)
            : (extras.slayerScaleWithTool() && level.handTool() != null
                ? level.handTool().enchantments().getOrDefault(org.bukkit.NamespacedKey.minecraft("looting"), 0)
                : 0);

        List<ItemStack> allDrops = new ArrayList<>();
        List<BlockPos> points = new ArrayList<>(targets.size());
        int kills = 0;
        int exp = 0;

        for (LivingEntity target : targets) {
            if (fireAspect > 0) {
                target.setFireTicks(Math.max(target.getFireTicks(), fireAspect * 80));
            }
            DeathCapture capture = new DeathCapture(target.getUniqueId(), collectLoot);
            ACTIVE_CAPTURE.set(capture);
            try {
                double targetDamage = effectiveDamage
                    + (customWeapon != null ? ToolSupport.slayerBonusDamage(customWeapon, target.getType().name()) : 0.0);
                if (extras.actLikePlayer() && onlineOwner != null) {
                    target.damage(targetDamage, onlineOwner);
                } else {
                    target.damage(targetDamage);
                }
            } finally {
                ACTIVE_CAPTURE.remove();
            }

            BlockPos pos = BlockPos.of(target.getLocation());
            points.add(pos);

            if (capture.died || target.isDead()) {
                kills++;
                if (looting > 0 && !capture.drops.isEmpty()) {
                    for (ItemStack drop : capture.drops) {
                        int bonus = java.util.concurrent.ThreadLocalRandom.current().nextInt(looting + 1);
                        if (bonus > 0) {
                            drop.setAmount(Math.min(drop.getMaxStackSize(), drop.getAmount() + bonus));
                        }
                    }
                }
                allDrops.addAll(capture.drops);
                exp += capture.droppedExp > 0 ? capture.droppedExp : job.expFor(target.getType().name());
            }
        }

        RegionJobSupport.ProcessedDrops processed = RegionJobSupport.processProducedDrops(
            services, world, snapshot, job, level, onlineOwner, allDrops
        );
        int workCount = kills > 0 ? kills : targets.size();
        actor.submitWorkOutcome(WorkOutcome.processed(workCount, processed, exp, points, true));
    }

    private static double computeWeaponDamage(JobSpec.JobLevelSpec level, JobSpec.JobExtras extras) {
        double base = extras.slayerDamage();
        if (!extras.slayerScaleWithTool() || level.handTool() == null) {
            return base;
        }
        double toolBonus = switch (com.aether.gui.item.GuiItems.resolveMaterial(level.handTool().material(), org.bukkit.Material.AIR)) {
            case WOODEN_SWORD, GOLDEN_SWORD -> 4.0;
            case STONE_SWORD -> 5.0;
            case IRON_SWORD -> 6.0;
            case DIAMOND_SWORD -> 7.0;
            case NETHERITE_SWORD -> 8.0;
            default -> 0.0;
        };
        int sharp = level.handTool().enchantments().getOrDefault("minecraft:sharpness", level.handTool().enchantments().getOrDefault("sharpness", 0));
        double enchBonus = sharp > 0 ? 0.5 * sharp + 0.5 : 0.0;
        return Math.max(base, base + enchBonus + Math.max(0.0, toolBonus - 4.0));
    }
}
