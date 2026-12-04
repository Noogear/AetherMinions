package com.aether.minions.hook;

import com.aether.minions.api.port.PriceValuationProvider;
import com.aether.minions.config.PluginConfig;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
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
        List<String> priority = config.main().hooks().worthPriority();
        for (String source : priority) {
            if (source == null || source.isBlank()) {
                continue;
            }
            switch (source.trim().toUpperCase(Locale.ROOT)) {
                case "EXTERNAL" -> {
                    for (PriceValuationProvider provider : providers) {
                        try {
                            double p = provider.unitSellPrice(item, seller);
                            if (p > 0.0) {
                                return p;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
                case "AETHER_CHESTS" -> {
                    if (config.main().gameplay().useAetherChestsPriceProvider()) {
                        double chestPrice = AetherChestsBridge.quoteUnitPrice(item, seller);
                        if (chestPrice > 0.0) {
                            return chestPrice;
                        }
                    }
                }
                case "LOCAL" -> {
                    Map<Material, Double> worth = config.worthMap();
                    double localPrice = worth.getOrDefault(item.getType(), 0.0);
                    if (localPrice > 0.0) {
                        return localPrice;
                    }
                }
                default -> {}
            }
        }
        return 0.0;
    }
}
