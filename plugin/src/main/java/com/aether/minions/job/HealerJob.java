package com.aether.minions.job;

import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

import java.util.ArrayList;
import java.util.List;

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
        double range = Math.max(2.0, level.range() + UpgradeModuleService.extraRange(snapshot));
        double healAmount = 2.0 + Math.max(0, level.level() - 1);

        int healedCount = 0;
        List<BlockPos> points = new ArrayList<>();
        for (Entity entity : world.getNearbyEntities(center, range, range, range)) {
            if (!(entity instanceof Player player) || !player.isValid() || player.isDead()) {
                continue;
            }
            if (!snapshot.isTrustedOrOwner(player.getUniqueId())) {
                continue;
            }
            var maxAttr = player.getAttribute(Attribute.MAX_HEALTH);
            double maxHealth = maxAttr != null ? maxAttr.getValue() : 20.0;
            boolean acted = false;
            if (player.getHealth() < maxHealth) {
                player.setHealth(Math.min(maxHealth, player.getHealth() + healAmount));
                acted = true;
            }
            if (player.getFoodLevel() < 20) {
                player.setFoodLevel(Math.min(20, player.getFoodLevel() + 2));
                acted = true;
            }
            if (level.level() >= 3) {
                player.addPotionEffect(new PotionEffect(PotionEffectType.REGENERATION, 100, 0, true, false));
                acted = true;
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
}
