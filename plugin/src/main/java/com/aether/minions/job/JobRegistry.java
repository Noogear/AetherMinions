package com.aether.minions.job;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Registry mapping configured job strategy IDs to stateless {@link JobStrategy} implementations.
 */
public final class JobRegistry {

    private final ConcurrentHashMap<String, JobStrategy> strategies = new ConcurrentHashMap<>();

    public JobRegistry() {
        register(new MinerJob());
        register(new LumberjackJob());
        register(new FarmerJob());
        register(new FisherJob());
        register(new SlayerJob());
        register(new FeederJob());
        register(new CollectorJob());
        register(new SellerJob());
        register(new BlockGeneratorJob());
        register(new SpawnerJob());
        register(new HealerJob());
    }

    public void register(JobStrategy strategy) {
        strategies.put(strategy.id().toLowerCase(Locale.ROOT), strategy);
    }

    public @Nullable JobStrategy find(@Nullable String strategyId) {
        if (strategyId == null || strategyId.isBlank()) {
            return null;
        }
        return strategies.get(strategyId.trim().toLowerCase(Locale.ROOT));
    }

    public JobStrategy findOrDefault(@Nullable String strategyId) {
        JobStrategy found = find(strategyId);
        return found != null ? found : strategies.get("miner");
    }

    public Map<String, JobStrategy> all() {
        return Map.copyOf(strategies);
    }
}
