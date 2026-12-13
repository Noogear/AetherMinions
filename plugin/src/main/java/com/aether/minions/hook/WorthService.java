package com.aether.minions.hook;

import com.aether.economy.MoneyMath128;
import com.aether.economy.ledger.CurrencySpec;
import com.aether.economy.ledger.EconomyLedgerService;
import com.aether.economy.ledger.TxChannel;
import com.aether.economy.pricing.PricingEngineSPI;
import com.aether.economy.pricing.PricingEngineSPI.TradeSide;
import com.aether.item.CustomItemRegistry;
import com.aether.minions.config.PluginConfig;
import com.aether.runtime.hub.AetherServices;
import org.bukkit.OfflinePlayer;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Item worth resolver backed primarily by ABI-v3 {@link PricingEngineSPI} (AetherShop / AetherSky)
 * with clean fallback to AetherMinions' local {@code settings/economy.yml} worth table.
 */
public final class WorthService {
    private final @Nullable PluginConfig config;

    public WorthService(@Nullable PluginConfig config) {
        this.config = config;
    }

    public boolean available() {
        return MachineDeposits.prices() != null
                || (config != null && config.worthTable().enabled() && !config.worthTable().prices().isEmpty());
    }

    /** Event-driven epoch: updates immediately when dynamic prices, custom items, or local config change. */
    public long priceEpoch() {
        PricingEngineSPI prices = MachineDeposits.prices();
        long spiEpoch = prices != null ? prices.priceEpoch() : 0L;
        long cfgEpoch = config != null ? config.revision() : 0L;
        return spiEpoch + cfgEpoch + CustomItemRegistry.epoch();
    }

    public double unitPrice(@Nullable ItemStack item, @Nullable OfflinePlayer seller) {
        return unitPrice(item, seller != null ? seller.getUniqueId() : null);
    }

    public double unitPrice(@Nullable ItemStack item, @Nullable UUID sellerId) {
        if (item == null || item.isEmpty()) {
            return 0.0;
        }
        PricingEngineSPI prices = MachineDeposits.prices();
        EconomyLedgerService ledger = AetherServices.find(EconomyLedgerService.class);
        if (prices != null && ledger != null) {
            var quote = prices.quoteSingle(TradeSide.SELL, TxChannel.MINION_AUTO, sellerId, item.asOne(), 1).orElse(null);
            if (quote != null && quote.netMinor() > 0L) {
                CurrencySpec currency = ledger.currencies().require(quote.currency());
                return (double) quote.netMinor() / (double) MoneyMath128.pow10(currency.scale());
            }
            return 0.0;
        }
        if (config != null && config.worthTable().enabled()) {
            return config.worthTable().prices().unitPriceDouble(item);
        }
        return 0.0;
    }
}
