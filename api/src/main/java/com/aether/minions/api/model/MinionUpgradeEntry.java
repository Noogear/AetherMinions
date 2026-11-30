package com.aether.minions.api.model;

import java.util.Arrays;
import java.util.Objects;

/**
 * Immutable representation of an installed upgrade module or timed fuel in a minion plugin slot.
 */
public record MinionUpgradeEntry(
    int slotIndex,
    String moduleId,
    byte[] itemBytes,
    long expireAt
) {

    public MinionUpgradeEntry {
        Objects.requireNonNull(moduleId, "moduleId");
        itemBytes = itemBytes == null ? new byte[0] : Arrays.copyOf(itemBytes, itemBytes.length);
    }

    @Override
    public byte[] itemBytes() {
        return Arrays.copyOf(itemBytes, itemBytes.length);
    }

    public boolean isTimed() {
        return expireAt > 0L;
    }

    public boolean isExpired(long nowMillis) {
        return expireAt > 0L && nowMillis >= expireAt;
    }
}
