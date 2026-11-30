package com.aether.minions.api.model;

import com.aether.runtime.spatial.BlockPos;

import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Immutable point-in-time read-only snapshot of a {@code MinionActor}, safe for cross-thread
 * reads by GUIs, PlaceholderAPI, commands, and external API callers.
 */
public record MinionSnapshot(
    UUID id,
    UUID ownerId,
    String ownerName,
    String jobId,
    String displayName,
    BlockPos position,
    MinionFacing facing,
    int level,
    long stats,
    int exp,
    int hunger,
    int maxHunger,
    @Nullable String skinId,
    Set<UUID> trustedPlayers,
    @Nullable BlockPos linkedChest,
    MinionSettings settings,
    List<MinionStorageEntry> storage,
    int maxStorageItems,
    int totalStoredItems,
    long revision,
    @Nullable byte[] customToolBytes,
    long lastWorkAt,
    List<MinionUpgradeEntry> upgrades
) {

    public MinionSnapshot(
        UUID id,
        UUID ownerId,
        String ownerName,
        String jobId,
        String displayName,
        BlockPos position,
        MinionFacing facing,
        int level,
        long stats,
        int exp,
        int hunger,
        int maxHunger,
        @Nullable String skinId,
        Set<UUID> trustedPlayers,
        @Nullable BlockPos linkedChest,
        MinionSettings settings,
        List<MinionStorageEntry> storage,
        int maxStorageItems,
        int totalStoredItems,
        long revision
    ) {
        this(
            id, ownerId, ownerName, jobId, displayName, position, facing, level, stats, exp,
            hunger, maxHunger, skinId, trustedPlayers, linkedChest, settings, storage,
            maxStorageItems, totalStoredItems, revision, null, 0L, List.of()
        );
    }

    public MinionSnapshot {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(ownerName, "ownerName");
        Objects.requireNonNull(jobId, "jobId");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(position, "position");
        Objects.requireNonNull(facing, "facing");
        Objects.requireNonNull(settings, "settings");
        trustedPlayers = Set.copyOf(trustedPlayers);
        storage = List.copyOf(storage);
        customToolBytes = customToolBytes == null || customToolBytes.length == 0
            ? null
            : Arrays.copyOf(customToolBytes, customToolBytes.length);
        upgrades = upgrades == null ? List.of() : List.copyOf(upgrades);
    }

    @Override
    public @Nullable byte[] customToolBytes() {
        return customToolBytes == null ? null : Arrays.copyOf(customToolBytes, customToolBytes.length);
    }

    public boolean hasCustomTool() {
        return customToolBytes != null && customToolBytes.length > 0;
    }

    public boolean isTrustedOrOwner(UUID playerId) {
        return ownerId.equals(playerId) || trustedPlayers.contains(playerId);
    }

    public int freeStorageSpace() {
        return Math.max(0, maxStorageItems - totalStoredItems);
    }
}
