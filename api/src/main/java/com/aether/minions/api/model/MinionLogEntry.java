package com.aether.minions.api.model;

import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * Immutable audit record emitted on minion lifecycle or configuration mutations.
 */
public record MinionLogEntry(
    UUID minionId,
    UUID ownerId,
    UUID actorId,
    String actorName,
    MinionLogType logType,
    @Nullable String detail,
    long timestampMs
) {

    public MinionLogEntry {
        Objects.requireNonNull(minionId, "minionId");
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(actorName, "actorName");
        Objects.requireNonNull(logType, "logType");
    }
}
