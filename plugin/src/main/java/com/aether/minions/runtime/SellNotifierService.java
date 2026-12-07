package com.aether.minions.runtime;

import com.aether.config.paper.MessageBundle;
import com.aether.minions.config.PluginConfig;
import com.aether.runtime.notify.BatchedPlayerNotifier;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.UUID;

/**
 * Periodically summarizes auto-sell earnings per owner via AetherLib's {@link BatchedPlayerNotifier}.
 */
public final class SellNotifierService {

    private final PluginConfig config;
    private final BatchedPlayerNotifier<SaleAccumulator> delegate;

    public SellNotifierService(Plugin plugin, PluginConfig config) {
        this.config = config;
        this.delegate = new BatchedPlayerNotifier<>(
            plugin,
            SaleAccumulator::new,
            SaleAccumulator::hasSales,
            this::deliverSummary
        );
    }

    public synchronized void start() {
        delegate.start(config.main().gameplay().sellNotifyIntervalTicks());
    }

    public synchronized void stop() {
        delegate.stop();
    }

    public void recordSale(UUID ownerId, int itemsSold, double netMoney) {
        if (ownerId == null || itemsSold <= 0) {
            return;
        }
        delegate.accumulate(ownerId, acc -> acc.add(itemsSold, netMoney));
    }

    public void flushOnlinePlayers() {
        delegate.flushOnlinePlayers();
    }

    private void deliverSummary(Player player, SaleAccumulator summary) {
        long eventCount;
        long itemCount;
        double revenue;
        synchronized (summary) {
            eventCount = summary.events;
            itemCount = summary.items;
            revenue = summary.revenue;
        }
        String moneyText = config.formatMoney(revenue);
        String itemsText = config.formatCompactLong(itemCount);
        config.messages().send(
            player,
            "storage.seller-summary",
            MessageBundle.unparsed("count", String.valueOf(eventCount)),
            MessageBundle.unparsed("amount", itemsText),
            MessageBundle.unparsed("money", moneyText)
        );
    }

    private static final class SaleAccumulator {
        long events;
        long items;
        double revenue;

        synchronized void add(int itemCount, double money) {
            events++;
            items += itemCount;
            revenue += money;
        }

        synchronized boolean hasSales() {
            return events > 0L || items > 0L;
        }
    }
}
