package com.aether.minions.job;

import com.aether.registry.RegistrationHandle;
import com.aether.registry.TypeRegistry;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Objects;

/**
 * {@link TypeRegistry}-backed registry mapping configured job strategy IDs and aliases to
 * self-describing {@link JobStrategy} implementations.
 */
public final class JobRegistry {

    private static final JobRegistry DEFAULTS = new JobRegistry();

    private final TypeRegistry<JobStrategy> strategies = new TypeRegistry<>();

    public JobRegistry() {
        registerBuiltins();
    }

    public static JobRegistry defaults() {
        return DEFAULTS;
    }

    private void registerBuiltins() {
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

    public RegistrationHandle register(JobStrategy strategy) {
        return register(strategy, "aetherminions", TypeRegistry.DEFAULT_PRIORITY);
    }

    public RegistrationHandle register(JobStrategy strategy, String owner, int priority) {
        Objects.requireNonNull(strategy, "strategy");
        return strategies.register(strategy.id(), strategy, owner, priority, strategy.aliases());
    }

    public int unregisterOwner(@Nullable String owner) {
        return strategies.unregisterOwner(owner);
    }

    public TypeRegistry<JobStrategy> typeRegistry() {
        return strategies;
    }

    public @Nullable JobStrategy find(@Nullable String strategyId) {
        return strategies.find(strategyId).orElse(null);
    }

    public JobStrategy findOrDefault(@Nullable String strategyId) {
        JobStrategy found = find(strategyId);
        return found != null ? found : strategies.find("miner").orElseThrow();
    }

    public Map<String, JobStrategy> all() {
        return strategies.asMap();
    }
}
