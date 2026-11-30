package com.aether.minions.api.model;

import org.bukkit.inventory.ItemStack;

import java.util.Objects;
import java.util.UUID;

/**
 * Immutable view of a compressed stack entry inside a minion's internal storage.
 */
public record MinionStorageEntry(UUID entryId, ItemStack prototype, int amount) {

    public MinionStorageEntry {
        Objects.requireNonNull(entryId, "entryId");
        Objects.requireNonNull(prototype, "prototype");
        ItemStack copy = prototype.clone();
        copy.setAmount(1);
        prototype = copy;
        if (amount < 0) {
            throw new IllegalArgumentException("amount must be >= 0");
        }
    }

    @Override
    public ItemStack prototype() {
        return prototype.clone();
    }
}
