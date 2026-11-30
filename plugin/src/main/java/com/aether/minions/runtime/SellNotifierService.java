package com.aether.minions.runtime;

import com.aether.common.format.NumberFormatUtil;
import com.aether.common.notify.BatchedNotifierService;
import com.aether.config.paper.MessageBundle;
import com.aether.minions.config.PluginConfig;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.UUID;

/**
 * Periodically summarizes auto-sell earnings per owner via AetherLib's {@link BatchedNotifierService}.
 */
public final class SellNotifierService {

    private final PluginConfig config;
    private final BatchedNotifierService delegate;

    public SellNotifierService(Plugin plugin, PluginConfig config) {
        this.config = config;
        this.delegate = new BatchedNotifierService(plugin, this::deliverSummary);
    }

    public synchronized void start() {
        delegate.start(config.main().gameplay().salesSummaryIntervalTicks());
    }

    public synchronized void stop() {
        delegate.stop();
    }

    public void recordSale(UUID ownerId, int itemsSold, double netMoney) {
        delegate.record(ownerId, itemsSold, netMoney);
    }

    public void flushOnlinePlayers() {
        delegate.flushOnlinePlayers();
    }

    private void deliverSummary(Player player, BatchedNotifierService.Summary summary) {
        boolean compact = config.main().gameplay().compactNumberFormat();
        String moneyText = compact
            ? NumberFormatUtil.formatCompact(summary.revenue())
            : NumberFormatUtil.formatStandard(summary.revenue(), config.main().gameplay().numberFormat());
        String itemsText = compact
            ? NumberFormatUtil.formatCompact(summary.itemCount())
            : String.valueOf(summary.itemCount());
        config.messages().send(
            player,
            "seller-summary",
            MessageBundle.unparsed("count", String.valueOf(summary.eventCount())),
            MessageBundle.unparsed("amount", itemsText),
            MessageBundle.unparsed("money", moneyText)
        );
    }
}
