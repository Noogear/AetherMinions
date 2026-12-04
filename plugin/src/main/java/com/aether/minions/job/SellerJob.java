package com.aether.minions.job;

import com.aether.config.paper.MessageBundle;

import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.util.List;

/**
 * Seller strategy: periodically sells internal storage items asynchronously on the shard and,
 * if a linked container is bound, schedules a brief region pass to sell matching container contents.
 */
public final class SellerJob implements JobStrategy {

    @Override
    public String id() {
        return "seller";
    }

    @Override
    public boolean requiresAvailableStorage() {
        return false;
    }

    @Override
    public void executeAsyncTick(
        MinionActor actor,
        JobSpec job,
        JobSpec.JobLevelSpec level,
        MinionSnapshot snapshot,
        JobServices services
    ) {
        if (!services.economy().isAvailable() || Bukkit.getServer() == null) {
            return;
        }

        OfflinePlayer seller = Bukkit.getOfflinePlayer(snapshot.ownerId());
        MinionActor.SellSummary internalSummary = actor.totalStoredItems() > 0
            ? actor.sellAllStorage(snapshot.id(), snapshot.displayName(), seller)
            : MinionActor.SellSummary.EMPTY;

        if (snapshot.linkedChest() == null || services.regionDispatcher() == null) {
            if (internalSummary.itemsSold() > 0) {
                int exp = rollSellExp(job, level);
                actor.completeWorkCycle(new WorkOutcome(internalSummary.itemsSold(), List.of(), exp, List.of(snapshot.position()), true));
                notifyCombinedSale(job, snapshot, services, internalSummary.itemsSold(), internalSummary.netMoney(), internalSummary.taxPercent());
            }
            return;
        }

        if (!actor.tryBeginRegionJob()) {
            if (internalSummary.itemsSold() > 0) {
                int exp = rollSellExp(job, level);
                actor.completeWorkCycle(new WorkOutcome(internalSummary.itemsSold(), List.of(), exp, List.of(snapshot.position()), true));
                notifyCombinedSale(job, snapshot, services, internalSummary.itemsSold(), internalSummary.netMoney(), internalSummary.taxPercent());
            }
            return;
        }

        boolean submitted = services.regionDispatcher().submitChunkTask(snapshot.linkedChest(), () -> {
            try {
                World world = RegionJobSupport.resolveLoadedWorld(snapshot.linkedChest());
                RegionJobSupport.ChestSellResult chestResult = RegionJobSupport.ChestSellResult.EMPTY;
                if (world != null) {
                    Player onlineOwner = Bukkit.getPlayer(snapshot.ownerId());
                    OfflinePlayer offlineSeller = onlineOwner != null ? onlineOwner : seller;
                    chestResult = RegionJobSupport.sellLinkedChestContents(
                        services,
                        world,
                        snapshot.linkedChest(),
                        onlineOwner,
                        job,
                        offlineSeller
                    );
                }
                final RegionJobSupport.ChestSellResult finalChest = chestResult;
                actor.shard().execute(() -> {
                    int totalItems = internalSummary.itemsSold();
                    double totalNet = internalSummary.netMoney();
                    double taxPct = level.taxPercent();
                    if (finalChest.itemsSold() > 0) {
                        MinionActor.SellSummary ext = actor.recordExternalSaleQuiet(finalChest.itemsSold(), finalChest.grossMoney());
                        totalItems += ext.itemsSold();
                        totalNet += ext.netMoney();
                        taxPct = ext.taxPercent();
                    }
                    boolean chestBroken = finalChest.chestInvalidated();
                    if (totalItems > 0 || chestBroken) {
                        int exp = totalItems > 0 ? rollSellExp(job, level) : 0;
                        actor.completeWorkCycle(new WorkOutcome(
                            totalItems,
                            List.of(),
                            exp,
                            totalItems > 0 ? List.of(snapshot.linkedChest()) : List.of(),
                            totalItems > 0,
                            totalItems > 0 ? snapshot.linkedChest() : null,
                            chestBroken,
                            0,
                            0.0,
                            true
                        ));
                    }
                    if (totalItems > 0) {
                        notifyCombinedSale(job, snapshot, services, totalItems, totalNet, taxPct);
                    }
                });
            } finally {
                actor.finishRegionJob();
            }
        });
        if (!submitted) {
            actor.finishRegionJob();
        }
    }

    private static int rollSellExp(JobSpec job, JobSpec.JobLevelSpec level) {
        return java.util.concurrent.ThreadLocalRandom.current().nextDouble(100.0) < level.dropExpChance()
            ? job.expFor("SELL")
            : 0;
    }

    private static void notifyCombinedSale(
        JobSpec job,
        MinionSnapshot snapshot,
        JobServices services,
        int totalItems,
        double netMoney,
        double taxPercent
    ) {
        if (job.extras().sellerNotify() && netMoney >= job.extras().sellerMinNotifyMoney()) {
            services.notifyOwner(
                snapshot.ownerId(),
                "storage.seller-auto-sold",
                com.aether.config.paper.MessageBundle.unparsed("name", snapshot.displayName()),
                com.aether.config.paper.MessageBundle.unparsed("amount", String.valueOf(totalItems)),
                com.aether.config.paper.MessageBundle.unparsed("money", services.config().main().gameplay().formatMoney(netMoney)),
                com.aether.config.paper.MessageBundle.unparsed("tax", String.valueOf(taxPercent))
            );
        }
    }
}
