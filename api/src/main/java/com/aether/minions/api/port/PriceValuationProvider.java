package com.aether.minions.api.port;

import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

/**
 * SPI hook for computing item sell valuations (stack quantity = 1 unit price).
 */
@FunctionalInterface
public interface PriceValuationProvider {

    /**
     * Returns the unit price for a single unit of {@code item}, or {@code <= 0} if unpriced.
     */
    double unitSellPrice(ItemStack item, @Nullable OfflinePlayer seller);
}
