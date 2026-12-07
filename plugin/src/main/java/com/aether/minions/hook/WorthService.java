package com.aether.minions.hook;

import com.aether.economy.AetherPricingService;
import com.aether.minions.api.port.PriceValuationProvider;
import com.aether.minions.config.PluginConfig;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Unified valuation service respecting server-owner-configured {@code hooks.worth-priority}
 * across {@code AETHER_SKY}, {@code EXTERNAL} providers, and {@code LOCAL} ({@code settings/economy.yml}).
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
                case "AETHER_SKY" -> {
                    if (Bukkit.getServer() != null && Bukkit.getPluginManager().getPlugin("AetherSky") != null) {
                        var pricing = Bukkit.getServicesManager().load(AetherPricingService.class);
                        if (pricing != null) {
                            double skyPrice = pricing.baseUnitPriceScaled(item, seller) / 100.0;
                            if (skyPrice > 0.0) {
                                return skyPrice;
                            }
                        }
                    }
                }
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
                case "LOCAL" -> {
                    double localPrice = config.worthTable().priceOf(item);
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
