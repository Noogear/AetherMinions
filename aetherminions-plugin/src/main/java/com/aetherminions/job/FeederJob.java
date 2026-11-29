package com.aetherminions.job;

import com.aetherminions.actor.MinionActor;
import com.aetherminions.api.model.BlockPos;
import com.aetherminions.api.model.MinionSnapshot;
import com.aetherminions.config.JobSpec;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Feeder strategy: executes 100% asynchronously on worker shards without touching Bukkit regions,
 * locating owner/trusted minions within range and dispatching shard-safe hunger pulses.
 */
public final class FeederJob implements JobStrategy {

    @Override
    public String id() {
        return "feeder";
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
        BlockPos origin = snapshot.position();
        double rangeSq = (double) level.range() * (double) level.range();
        JobSpec.JobExtras extras = job.extras();
        boolean fullMode = "FULL".equalsIgnoreCase(extras.feederMode());
        int fixedFeedAmount = extras.feederFixedAmount() > 0
            ? extras.feederFixedAmount()
            : Math.max(10, level.level() * 10);

        List<BlockPos> points = new ArrayList<>();
        int fedTargets = 0;

        for (MinionActor candidate : services.worldMinions(origin.world())) {
            if (candidate.id().equals(snapshot.id())) {
                continue;
            }
            if (!extras.feederFeedOtherFeeders() && "feeder".equalsIgnoreCase(candidate.strategy().id())) {
                continue;
            }
            MinionSnapshot targetSnap = candidate.snapshot();
            if (targetSnap.hunger() >= targetSnap.maxHunger()) {
                continue;
            }
            boolean authorized = targetSnap.ownerId().equals(snapshot.ownerId())
                || targetSnap.trustedPlayers().contains(snapshot.ownerId());
            if (!authorized) {
                continue;
            }
            if (origin.distanceSquared(targetSnap.position()) > rangeSq) {
                continue;
            }
            int pulse = fullMode ? Math.max(1, targetSnap.maxHunger() - targetSnap.hunger()) : fixedFeedAmount;
            services.deliverFeedPulse(candidate, snapshot.id(), pulse);
            fedTargets++;
            points.add(targetSnap.position());
        }

        if (fedTargets > 0) {
            int exp = ThreadLocalRandom.current().nextDouble(100.0) < level.dropExpChance()
                ? fedTargets * job.expFor("FEED")
                : 0;
            actor.completeWorkCycle(new WorkOutcome(fedTargets, List.of(), exp, points, true));
        }
    }
}
