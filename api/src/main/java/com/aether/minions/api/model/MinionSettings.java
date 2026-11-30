package com.aether.minions.api.model;

import org.jetbrains.annotations.Nullable;

/**
 * Immutable per-minion behavior & rendering toggle configuration.
 */
public record MinionSettings(
    boolean working,
    boolean hologramEnabled,
    boolean particleEnabled,
    @Nullable String selectedParticle,
    boolean storageEnabled
) {

    public static final MinionSettings DEFAULTS = new MinionSettings(true, true, true, null, true);

    public MinionSettings withWorking(boolean value) {
        return new MinionSettings(value, hologramEnabled, particleEnabled, selectedParticle, storageEnabled);
    }

    public MinionSettings withHologramEnabled(boolean value) {
        return new MinionSettings(working, value, particleEnabled, selectedParticle, storageEnabled);
    }

    public MinionSettings withParticleEnabled(boolean value) {
        return new MinionSettings(working, hologramEnabled, value, selectedParticle, storageEnabled);
    }

    public MinionSettings withSelectedParticle(@Nullable String value) {
        return new MinionSettings(working, hologramEnabled, particleEnabled, value, storageEnabled);
    }

    public MinionSettings withStorageEnabled(boolean value) {
        return new MinionSettings(working, hologramEnabled, particleEnabled, selectedParticle, value);
    }
}
