package com.aether.minions.job;

import com.aether.hook.stacker.RoseStackerBridge;
import com.aether.minions.actor.MinionActor;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobBehaviorSpec;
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

    private static final ScopedValue<DeathCapture> ACTIVE_CAPTURE = ScopedValue.newInstance();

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
        DeathCapture capture = ACTIVE_CAPTURE.isBound() ? ACTIVE_CAPTURE.get() : null;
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
    public com.aether.minions.config.JobBehaviorSpec defaultBehavior() {
        return com.aether.minions.config.JobBehaviorSpec.SlayerBehavior.DEFAULT;
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec parseBehavior(@org.jetbrains.annotations.Nullable com.aether.config.view.ConfigSection sec) {
        return sec == null || sec.isEmpty() ? defaultBehavior() : com.aether.minions.config.JobBehaviorSpec.parseSlayer(sec);
    }

    @Override
    public @org.jetbrains.annotations.Nullable org.bukkit.Material offlineSampleMaterial(JobSpec job) {
        return org.bukkit.Material.ROTTEN_FLESH;
    }

    @Override
    public List<com.aether.registry.SchemaDescriptor.FieldDescriptor> behaviorFields() {
        return List.of(
                com.aether.registry.SchemaDescriptor.FieldDescriptor.number("damage", false, 20.0, 1.0, null),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("act-like-player", false, true),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("scale-with-tool", false, true),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("max-targets-per-tick", false, 6, 1.0, 32.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("protect-named", false, false),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("protect-tamed", false, false),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("protect-villagers", false, false)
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

        JobBehaviorSpec.SlayerBehavior behavior = job.behaviorAs(
            JobBehaviorSpec.SlayerBehavior.class, JobBehaviorSpec.SlayerBehavior.DEFAULT);
        int maxTargets = behavior.maxTargetsPerTick();
        double range = level.range() + UpgradeModuleService.extraRange(snapshot);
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
            if (behavior.protectNamed() && living.customName() != null) {
                continue;
            }
            if (behavior.protectTamed() && living instanceof org.bukkit.entity.Tameable tame && tame.isTamed()) {
                continue;
            }
            if (behavior.protectVillagers()
                && (living instanceof org.bukkit.entity.Villager || living instanceof org.bukkit.entity.WanderingTrader)) {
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
            || UpgradeModuleService.hasAutoSell(snapshot)
            || !snapshot.settings().storageEnabled()
            || snapshot.totalStoredItems() < snapshot.maxStorageItems()
            || services.config().main().gameplay().overflowPolicy() == com.aether.minions.config.MainConfig.OverflowPolicy.DROP;

        var toolsCfg = services.config().main().gameplay().tools();
        ItemStack customWeapon = toolsCfg.enabled() && snapshot.hasCustomTool()
            ? ToolSupport.deserializeTool(snapshot.customToolBytes())
            : null;
        double effectiveDamage = computeWeaponDamage(level, behavior, toolsCfg);
        int fireAspect = customWeapon != null
            ? customWeapon.getEnchantmentLevel(org.bukkit.enchantments.Enchantment.FIRE_ASPECT)
            : (behavior.scaleWithTool() && level.handTool() != null
                ? enchantLevel(level.handTool().enchantments(), "fire_aspect")
                : 0);
        int looting = customWeapon != null
            ? customWeapon.getEnchantmentLevel(org.bukkit.enchantments.Enchantment.LOOTING)
            : (behavior.scaleWithTool() && level.handTool() != null
                ? enchantLevel(level.handTool().enchantments(), "looting")
                : 0);

        boolean useRoseStacker = services.config().main().hooks().roseStackerEnabled();
        List<ItemStack> allDrops = new ArrayList<>();
        List<BlockPos> points = new ArrayList<>(targets.size());
        int kills = 0;
        int exp = 0;

        for (LivingEntity target : targets) {
            int stackBefore = useRoseStacker ? RoseStackerBridge.getEntityStackSize(target) : 1;
            if (fireAspect > 0) {
                target.setFireTicks(Math.max(target.getFireTicks(), fireAspect * 80));
            }
            DeathCapture capture = new DeathCapture(target.getUniqueId(), collectLoot);
            ScopedValue.where(ACTIVE_CAPTURE, capture).run(() -> {
                double targetDamage = effectiveDamage
                    + (customWeapon != null ? ToolSupport.slayerBonusDamage(customWeapon, target.getType().name(), toolsCfg) : 0.0);
                if (behavior.actLikePlayer() && onlineOwner != null) {
                    target.damage(targetDamage, onlineOwner);
                } else {
                    target.damage(targetDamage);
                }
            });

            BlockPos pos = BlockPos.of(target.getLocation());
            points.add(pos);

            int stackAfter = target.isDead() ? 0 : (useRoseStacker ? RoseStackerBridge.getEntityStackSize(target) : 1);
            boolean stackDecremented = useRoseStacker && stackBefore > 1 && stackAfter < stackBefore;
            if (capture.died || target.isDead() || stackDecremented) {
                int killedCount = (useRoseStacker && stackBefore > 1)
                    ? Math.max(1, stackBefore - Math.max(0, stackAfter))
                    : 1;
                kills += killedCount;
                if (looting > 0 && !capture.drops.isEmpty()) {
                    for (ItemStack drop : capture.drops) {
                        int bonus = java.util.concurrent.ThreadLocalRandom.current().nextInt(looting + 1);
                        if (bonus > 0) {
                            int cap = Math.max(drop.getAmount(), drop.getMaxStackSize());
                            drop.setAmount(Math.min(cap, drop.getAmount() + bonus));
                        }
                    }
                }
                allDrops.addAll(capture.drops);
                if (java.util.concurrent.ThreadLocalRandom.current().nextDouble(100.0) < level.dropExpChance()) {
                    exp += capture.droppedExp > 0
                        ? capture.droppedExp
                        : job.expFor(target.getType().name()) * killedCount;
                }
            }
        }

        RegionJobSupport.ProcessedDrops processed = RegionJobSupport.processProducedDrops(
            services, world, snapshot, job, level, onlineOwner, allDrops
        );
        int workCount = kills > 0 ? kills : targets.size();
        actor.submitWorkOutcome(WorkOutcome.processed(workCount, processed, exp, points, true));
    }

    private static double computeWeaponDamage(
        JobSpec.JobLevelSpec level,
        JobBehaviorSpec.SlayerBehavior behavior,
        com.aether.minions.config.MainConfig.ToolSettings toolsCfg
    ) {
        double base = behavior.damage();
        if (!behavior.scaleWithTool() || level.handTool() == null) {
            return base;
        }
        double toolBonus = switch (com.aether.item.GuiItems.resolveMaterial(level.handTool().material(), org.bukkit.Material.AIR)) {
            case WOODEN_SWORD, GOLDEN_SWORD -> 4.0;
            case STONE_SWORD -> 5.0;
            case IRON_SWORD -> 6.0;
            case DIAMOND_SWORD -> 7.0;
            case NETHERITE_SWORD -> 8.0;
            default -> 0.0;
        };
        int sharp = enchantLevel(level.handTool().enchantments(), "sharpness");
        double enchBonus = sharp > 0 ? toolsCfg.sharpnessBaseDamage() + toolsCfg.sharpnessDamagePerLevel() * sharp : 0.0;
        return Math.max(base, base + enchBonus + Math.max(0.0, toolBonus - 4.0));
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
}
