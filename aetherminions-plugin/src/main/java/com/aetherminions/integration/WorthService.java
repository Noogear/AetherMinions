package com.aetherminions.integration;

import com.aetherminions.api.port.PriceValuationProvider;
import com.aetherminions.config.PluginConfig;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Unified valuation service querying external {@link PriceValuationProvider} SPIs first
 * and falling back to built-in {@code worth.yml}.
 */
public final class WorthService {

    private final PluginConfig config;
    private final CopyOnWriteArrayList<PriceValuationProvider> providers = new CopyOnWriteArrayList<>();

    public WorthService(PluginConfig config) {
        this.config = config;
    }

    public void registerProvider(PriceValuationProvider provider) {
        if (provider != null) {
            providers.add(provider);
        }
    }

    public double unitPrice(@Nullable ItemStack item, @Nullable OfflinePlayer seller) {
        if (item == null || item.getType() == Material.AIR) {
            return 0.0;
        }
        for (PriceValuationProvider provider : providers) {
            try {
                double p = provider.unitSellPrice(item, seller);
                if (p > 0.0) {
                    return p;
                }
            } catch (Throwable ignored) {
            }
        }
        if (config.main().gameplay().useAetherChestsPriceProvider()) {
            double chestPrice = AetherChestsBridge.quoteUnitPrice(item, seller);
            if (chestPrice > 0.0) {
                return chestPrice;
            }
        }
        Map<Material, Double> worth = config.worthMap();
        return worth.getOrDefault(item.getType(), 0.0);
    }
}
