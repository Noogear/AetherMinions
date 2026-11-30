package com.aether.minions.runtime;

import com.aether.minions.config.MessageService;
import com.aether.minions.config.PluginConfig;
import com.aether.common.format.NumberFormatUtil;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Periodically summarizes auto-sell earnings per owner on Folia's GlobalRegionScheduler
 * without sending chat spam on every minion sale cycle, ported from AetherChests.
 */
public final class SellNotifierService {

    private final Plugin plugin;
    private final PluginConfig config;
    private final ConcurrentHashMap<UUID, PendingSummary> pending = new ConcurrentHashMap<>();
    private @Nullable ScheduledTask task;

    public SellNotifierService(Plugin plugin, PluginConfig config) {
        this.plugin = plugin;
        this.config = config;
    }

    public synchronized void start() {
        stop();
        long interval = config.main().gameplay().salesSummaryIntervalTicks();
        if (interval <= 0L) {
            return;
        }
        this.task = Bukkit.getGlobalRegionScheduler().runAtFixedRate(
            plugin,
            t -> flushOnlinePlayers(),
            interval,
            interval
        );
    }

    public synchronized void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        pending.clear();
    }

    public void recordSale(UUID ownerId, int itemsSold, double netMoney) {
        if (ownerId == null || itemsSold <= 0 || !Double.isFinite(netMoney) || netMoney <= 0.0) {
            return;
        }
        long scaled = Math.round(netMoney * 100.0);
        PendingSummary bucket = pending.computeIfAbsent(ownerId, k -> new PendingSummary());
        bucket.items.addAndGet(itemsSold);
        bucket.cents.addAndGet(scaled);
        bucket.transactions.incrementAndGet();
    }

    public void flushOnlinePlayers() {
        if (pending.isEmpty()) {
            return;
        }
        boolean compact = config.main().gameplay().compactNumberFormat();
        for (Map.Entry<UUID, PendingSummary> entry : pending.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null || !player.isOnline()) {
                continue;
            }
            PendingSummary summary = pending.remove(entry.getKey());
            if (summary == null) {
                continue;
            }
            int items = summary.items.get();
            double money = summary.cents.get() / 100.0;
            int txCount = summary.transactions.get();
            if (items <= 0 || money <= 0.0) {
                continue;
            }
            String moneyText = compact
                ? NumberFormatUtil.formatCompact(money)
                : NumberFormatUtil.formatStandard(money, config.main().gameplay().numberFormat());
            String itemsText = compact ? NumberFormatUtil.formatCompact(items) : String.valueOf(items);
            player.getScheduler().run(plugin, t -> {
                if (player.isOnline()) {
                    config.messages().send(
                        player,
                        "seller-summary",
                        MessageService.unparsed("count", String.valueOf(txCount)),
                        MessageService.unparsed("amount", itemsText),
                        MessageService.unparsed("money", moneyText)
                    );
                }
            }, null);
        }
    }

    private static final class PendingSummary {
        final AtomicInteger items = new AtomicInteger();
        final AtomicLong cents = new AtomicLong();
        final AtomicInteger transactions = new AtomicInteger();
    }
}
