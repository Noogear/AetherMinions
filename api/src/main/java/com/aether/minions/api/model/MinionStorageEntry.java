package com.aether.minions.api.model;

import com.aether.item.CachedItemBlob;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * Immutable view of a compressed stack entry inside a minion's internal storage,
 * with optional cached serialized NBT bytes to avoid repeated serialization during batch SQL flushes.
 */
public final class MinionStorageEntry {

    private final UUID entryId;
    private final CachedItemBlob prototype;
    private final int amount;

    public MinionStorageEntry(UUID entryId, ItemStack prototype, int amount) {
        this(entryId, prototype, amount, null);
    }

    public MinionStorageEntry(UUID entryId, ItemStack prototype, int amount, @Nullable byte[] serializedBytes) {
        this(entryId, CachedItemBlob.of(prototype, serializedBytes), amount);
    }

    private MinionStorageEntry(UUID entryId, CachedItemBlob prototype, int amount) {
        this.entryId = Objects.requireNonNull(entryId, "entryId");
        if (amount < 0) {
            throw new IllegalArgumentException("amount must be >= 0");
        }
        this.prototype = prototype;
        this.amount = amount;
    }

    public UUID entryId() {
        return entryId;
    }

    public ItemStack prototype() {
        return prototype.prototypeCopy();
    }

    /** Fast read-only material lookup without cloning the underlying ItemStack. */
    public Material material() {
        return prototype.material();
    }

    /** Fast check whether the underlying prototype overrides its default components. */
    public boolean hasComponentOverrides() {
        return prototype.hasComponentOverrides();
    }

    /** Fast similarity comparison against the internal immutable prototype without cloning. */
    public boolean isSimilarTo(@Nullable ItemStack other) {
        return prototype.isSimilarTo(other);
    }

    public int amount() {
        return amount;
    }

    /** For persistence callers that only read the bytes. */
    public byte[] serializedBytesReadOnly() {
        return prototype.serializedBytesReadOnly();
    }

    public MinionStorageEntry withAmount(int nextAmount) {
        return new MinionStorageEntry(entryId, prototype, nextAmount);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof MinionStorageEntry other)) return false;
        return amount == other.amount
            && entryId.equals(other.entryId)
            && prototype.equals(other.prototype);
    }

    @Override
    public int hashCode() {
        return Objects.hash(entryId, prototype, amount);
    }

    @Override
    public String toString() {
        return "MinionStorageEntry[entryId=" + entryId + ", material=" + prototype.material() + ", amount=" + amount + "]";
    }
}
