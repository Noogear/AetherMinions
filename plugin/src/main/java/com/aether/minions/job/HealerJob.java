package com.aether.minions.job;

import com.aether.minions.actor.MinionActor;
import com.aether.runtime.spatial.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobBehaviorSpec;
import com.aether.minions.config.JobSpec;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Healer / Support minion strategy: periodically restores health and food level to the owner
 * and trusted players within range, plus grants gentle Regeneration/Haste utility buffs.
 */
public final class HealerJob implements JobStrategy {

    @Override
    public String id() {
        return "healer";
    }

    @Override
    public String defaultAnimationId() {
        return "feed";
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec defaultBehavior() {
        return com.aether.minions.config.JobBehaviorSpec.HealerBehavior.DEFAULT;
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec parseBehavior(@org.jetbrains.annotations.Nullable com.aether.config.view.ConfigSection sec) {
        return sec == null || sec.isEmpty() ? defaultBehavior() : com.aether.minions.config.JobBehaviorSpec.parseHealer(sec);
    }

    @Override
    public java.util.List<com.aether.registry.SchemaDescriptor.FieldDescriptor> behaviorFields() {
        return java.util.List.of(
                com.aether.registry.SchemaDescriptor.FieldDescriptor.number("min-range", false, 2.0, 1.0, 32.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.number("base-amount", false, 2.0, 0.5, null),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.number("level-step", false, 1.0, 0.0, null),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.integer("food-restore", false, 2, 0.0, 20.0),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.choice("target-mode", false, java.util.List.of("OWNER_TRUSTED", "OWNER_ONLY", "ALL_PLAYERS"), "OWNER_TRUSTED")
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
        Location center = origin.toCenterLocation();
        if (center == null) {
            return;
        }
        JobBehaviorSpec.HealerBehavior behavior = job.behaviorAs(
            JobBehaviorSpec.HealerBehavior.class, JobBehaviorSpec.HealerBehavior.DEFAULT);
        double range = Math.max(behavior.minRange(), level.range() + UpgradeModuleService.extraRange(snapshot));
        double healAmount = behavior.baseAmount() + (behavior.levelStep() * Math.max(0, level.level() - 1));

        int healedCount = 0;
        boolean allPlayers = "ALL_PLAYERS".equalsIgnoreCase(behavior.targetMode());
        List<BlockPos> points = new ArrayList<>();
        for (Entity entity : world.getNearbyEntities(center, range, range, range)) {
            if (!(entity instanceof Player player) || !player.isValid() || player.isDead()) {
                continue;
            }
            if (!allPlayers && !snapshot.isTrustedOrOwner(player.getUniqueId())) {
                continue;
            }
            var maxAttr = player.getAttribute(Attribute.MAX_HEALTH);
            double maxHealth = maxAttr != null ? maxAttr.getValue() : 20.0;
            boolean acted = false;
            if (healAmount > 0.0 && player.getHealth() < maxHealth) {
                player.setHealth(Math.min(maxHealth, player.getHealth() + healAmount));
                acted = true;
            }
            int foodGain = behavior.foodRestore();
            if (foodGain > 0 && player.getFoodLevel() < 20) {
                player.setFoodLevel(Math.min(20, player.getFoodLevel() + foodGain));
                acted = true;
            }
            List<JobBehaviorSpec.HealerEffectSpec> customEffects = behavior.effects();
            for (JobBehaviorSpec.HealerEffectSpec eff : customEffects) {
                if (level.level() >= eff.minLevel() && eff.durationTicks() > 0) {
                    PotionEffectType type = resolvePotionEffect(eff.potionEffect());
                    if (type != null) {
                        player.addPotionEffect(new PotionEffect(
                            type,
                            eff.durationTicks(),
                            eff.amplifier(),
                            true,
                            false
                        ));
                        acted = true;
                    }
                }
            }
            if (acted) {
                healedCount++;
                points.add(BlockPos.of(player.getLocation()));
            }
        }
        if (healedCount > 0) {
            actor.submitWorkOutcome(new WorkOutcome(healedCount, List.of(), 0, points, true));
        }
    }

    private static @Nullable PotionEffectType resolvePotionEffect(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String norm = raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
        var reg = RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT);
        if (reg == null) {
            return null;
        }
        NamespacedKey exact = NamespacedKey.fromString(norm);
        PotionEffectType matched = exact != null ? reg.get(exact) : null;
        if (matched != null) {
            return matched;
        }
        String bare = norm.startsWith("minecraft:") ? norm.substring("minecraft:".length()) : norm;
        return reg.get(NamespacedKey.minecraft(bare));
    }
}
