package com.aether.minions.job;

import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.logging.Level;

/**
 * Feeder strategy: executes 100% asynchronously on worker shards without touching Bukkit regions,
 * locating owner/trusted minions within range and dispatching shard-safe hunger pulses.
 * <p>
 * Tracks per-reason skip counters and emits throttled diagnostic logs when no target is fed so
 * misconfigurations (filter, range, trust, disable-hunger) are never silently opaque.
 */
public final class FeederJob implements JobStrategy {

    private static final long DIAGNOSTIC_THROTTLE_MS = 60_000L;
    private final ConcurrentHashMap<UUID, Long> lastDiagnosticLogMs = new ConcurrentHashMap<>();

    public record FeedDiagnostics(
        int candidatesScanned,
        int fedTargets,
        int skippedOtherFeeder,
        int skippedFiltered,
        int skippedFull,
        int skippedUnauthorized,
        int skippedOutOfRange,
        boolean hungerDisabled
    ) {
    }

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
        FeedDiagnostics diag = executeAndDiagnose(actor, job, level, snapshot, services);
        if (diag.fedTargets() > 0) {
            lastDiagnosticLogMs.remove(snapshot.id());
        } else {
            logThrottledDiagnostic(snapshot, diag, services);
        }
    }

    public FeedDiagnostics executeAndDiagnose(
        MinionActor actor,
        JobSpec job,
        JobSpec.JobLevelSpec level,
        MinionSnapshot snapshot,
        JobServices services
    ) {
        if (services.config().main().gameplay().disableHunger()) {
            return new FeedDiagnostics(0, 0, 0, 0, 0, 0, 0, true);
        }

        BlockPos origin = snapshot.position();
        int effectiveRange = level.range() + UpgradeModuleService.extraRange(snapshot);
        double rangeSq = (double) effectiveRange * (double) effectiveRange;
        JobSpec.JobExtras extras = job.extras();
        boolean fullMode = "FULL".equalsIgnoreCase(extras.feederMode());
        int fixedFeedAmount = extras.feederFixedAmount() > 0
            ? extras.feederFixedAmount()
            : Math.max(10, level.level() * 10);

        List<BlockPos> points = new ArrayList<>();
        int candidatesScanned = 0;
        int fedTargets = 0;
        int skippedOtherFeeder = 0;
        int skippedFiltered = 0;
        int skippedFull = 0;
        int skippedUnauthorized = 0;
        int skippedOutOfRange = 0;

        Collection<MinionActor> worldMinions = services.worldMinions(origin.world());
        for (MinionActor candidate : worldMinions) {
            if (candidate.id().equals(snapshot.id())) {
                continue;
            }
            candidatesScanned++;
            if (!extras.feederFeedOtherFeeders() && "feeder".equalsIgnoreCase(candidate.strategy().id())) {
                skippedOtherFeeder++;
                continue;
            }
            MinionSnapshot targetSnap = candidate.snapshot();
            if (!job.isTargetAllowed(targetSnap.jobId())) {
                skippedFiltered++;
                continue;
            }
            if (targetSnap.hunger() >= targetSnap.maxHunger()) {
                skippedFull++;
                continue;
            }
            boolean authorized = targetSnap.ownerId().equals(snapshot.ownerId())
                || targetSnap.trustedPlayers().contains(snapshot.ownerId());
            if (!authorized) {
                skippedUnauthorized++;
                continue;
            }
            if (origin.distanceSquared(targetSnap.position()) > rangeSq) {
                skippedOutOfRange++;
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
        return new FeedDiagnostics(
            candidatesScanned,
            fedTargets,
            skippedOtherFeeder,
            skippedFiltered,
            skippedFull,
            skippedUnauthorized,
            skippedOutOfRange,
            false
        );
    }

    private void logThrottledDiagnostic(MinionSnapshot snapshot, FeedDiagnostics diag, JobServices services) {
        Plugin plugin = services.plugin();
        if (plugin == null) {
            return;
        }
        long now = System.currentTimeMillis();
        Long last = lastDiagnosticLogMs.get(snapshot.id());
        if (last != null && (now - last) < DIAGNOSTIC_THROTTLE_MS) {
            return;
        }
        if (lastDiagnosticLogMs.size() > 2048) {
            lastDiagnosticLogMs.clear();
        }
        lastDiagnosticLogMs.put(snapshot.id(), now);

        if (diag.hungerDisabled()) {
            plugin.getLogger().log(Level.FINE,
                "[feeder] skipped {0} ({1}): gameplay.disable-hunger is true",
                new Object[]{snapshot.displayName(), snapshot.id()});
            return;
        }
        plugin.getLogger().log(Level.FINE,
            "[feeder] no targets fed for {0} at {1} ({2},{3},{4}): scanned={5}, full={6}, outOfRange={7}, unauthorized={8}, otherFeeder={9}, filtered={10}",
            new Object[]{
                snapshot.displayName(),
                snapshot.position().world(),
                snapshot.position().x(),
                snapshot.position().y(),
                snapshot.position().z(),
                diag.candidatesScanned(),
                diag.skippedFull(),
                diag.skippedOutOfRange(),
                diag.skippedUnauthorized(),
                diag.skippedOtherFeeder(),
                diag.skippedFiltered()
            });
    }
}
