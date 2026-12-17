package com.aether.minions.job;

import com.aether.config.paper.MessageBundle;

import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobBehaviorSpec;
import com.aether.minions.config.JobSpec;
import com.aether.minions.hook.MachineDeposits;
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
    public String defaultAnimationId() {
        return "inspect";
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec defaultBehavior() {
        return com.aether.minions.config.JobBehaviorSpec.SellerBehavior.DEFAULT;
    }

    @Override
    public com.aether.minions.config.JobBehaviorSpec parseBehavior(@org.jetbrains.annotations.Nullable com.aether.config.view.ConfigSection sec) {
        return sec == null || sec.isEmpty() ? defaultBehavior() : com.aether.minions.config.JobBehaviorSpec.parseSeller(sec);
    }

    @Override
    public java.util.List<com.aether.registry.SchemaDescriptor.FieldDescriptor> behaviorFields() {
        return java.util.List.of(
                com.aether.registry.SchemaDescriptor.FieldDescriptor.bool("notify-owner", false, true),
                com.aether.registry.SchemaDescriptor.FieldDescriptor.number("min-notify-money", false, 50.0, 0.0, null)
        );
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
        if (Bukkit.getServer() == null || actor.isSalePaused()) {
            return;
        }

        if (!actor.tryBeginRegionJob()) return;
        actor.sellAllStorage(snapshot.id(), snapshot.displayName(), snapshot.ownerId()).whenComplete((internal, failure) -> {
            if (failure != null) {
                actor.finishRegionJob();
                return;
            }
            if (actor.isSalePaused() || snapshot.linkedChest() == null || services.regionDispatcher() == null) {
                completeSales(actor, job, level, snapshot, services, internal, MinionActor.SellSummary.EMPTY, false);
                return;
            }
            boolean submitted = services.regionDispatcher().submitChunkTask(snapshot.linkedChest(), () -> {
                try {
                    World world = RegionJobSupport.resolveLoadedWorld(snapshot.linkedChest());
                    org.bukkit.Location chestLoc = world != null ? snapshot.linkedChest().toLocation() : null;
                    long chestRev = chestLoc != null ? com.aether.minions.hook.AetherChestsBridge.readContentRevision(chestLoc) : -1L;
                    long cfgRev = services.worth().priceEpoch();
                    if (chestRev >= 0L && actor.isLinkedChestUnchangedUnsellable(chestRev, cfgRev)) {
                        completeSales(actor, job, level, snapshot, services, internal, MinionActor.SellSummary.EMPTY, false);
                        return;
                    }
                    Player online = Bukkit.getPlayer(snapshot.ownerId());
                    var plan = world == null ? RegionJobSupport.ChestSalePlan.EMPTY : RegionJobSupport.quoteLinkedChest(
                            services, world, snapshot.linkedChest(), online, job, snapshot.ownerId());
                    if (plan.entries().isEmpty()) {
                        if (!plan.invalidated() && chestRev >= 0L) {
                            actor.markLinkedChestUnsellable(chestRev, cfgRev);
                        }
                        finish(actor, job, level, snapshot, services, internal,
                                RegionJobSupport.ChestSellResult.EMPTY, null, plan.invalidated());
                        return;
                    }
                    actor.clearLinkedChestUnsellable();
                    RegionJobSupport.ChestSellResult taken = plan.consume();
                    if (taken.itemsSold() == 0) {
                        finish(actor, job, level, snapshot, services, internal, taken, null, taken.chestInvalidated());
                        return;
                    }
                    MachineDeposits.sell(snapshot.ownerId(), snapshot.linkedChest(), taken.toMarginalItems(),
                            level.taxPercent(), services.worth()).whenComplete((receipt, settlementFailure) ->
                            finish(actor, job, level, snapshot, services, internal, taken,
                                    settlementFailure == null ? receipt : new MachineDeposits.Result(false, "settlement-unknown", 0, 0),
                                    taken.chestInvalidated()));
                } catch (RuntimeException ex) {
                    actor.finishRegionJob();
                    throw ex;
                }
            });
            if (!submitted) {
                completeSales(actor, job, level, snapshot, services, internal, MinionActor.SellSummary.EMPTY, false);
            }
        });
    }

    private static void finish(MinionActor actor, JobSpec job, JobSpec.JobLevelSpec level, MinionSnapshot snapshot,
                               JobServices services, MinionActor.SellSummary internal,
                               RegionJobSupport.ChestSellResult taken, MachineDeposits.Result receipt, boolean invalidated) {
        actor.shard().execute(() -> {
            MinionActor.SellSummary external = MinionActor.SellSummary.EMPTY;
            if (receipt != null) {
                actor.recordSaleRoute(receipt.error(), receipt.islandId());
                if (receipt.success()) {
                    external = actor.recordExternalSale(taken.itemsSold(), taken.grossMoney(), level, receipt);
                } else {
                    actor.recoverUnsoldItems(taken.toRecoveryStacks(), "settlement-unknown".equals(receipt.error()));
                }
            }
            completeSales(actor, job, level, snapshot, services, internal, external, invalidated);
        });
    }

    private static void completeSales(MinionActor actor, JobSpec job, JobSpec.JobLevelSpec level, MinionSnapshot snapshot,
                                      JobServices services, MinionActor.SellSummary internal, MinionActor.SellSummary external,
                                      boolean chestBroken) {
        try {
            int count = internal.itemsSold() + external.itemsSold();
            if (count > 0 || chestBroken) {
                var location = external.itemsSold() > 0 ? snapshot.linkedChest() : snapshot.position();
                actor.completeWorkCycle(new WorkOutcome(count, List.of(), count > 0 ? rollSellExp(job, level) : 0,
                        count > 0 ? List.of(location) : List.of(), count > 0, count > 0 ? location : null,
                        chestBroken, 0, 0, true));
            }
            if (count > 0) notifyCombinedSale(job, snapshot, services, count, internal.netMoney() + external.netMoney(),
                    external.itemsSold() > 0 ? external.taxPercent() : internal.taxPercent());
        } finally {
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
        JobBehaviorSpec.SellerBehavior behavior = job.behaviorAs(
            JobBehaviorSpec.SellerBehavior.class, JobBehaviorSpec.SellerBehavior.DEFAULT);
        if (behavior.notifyOwner() && netMoney >= behavior.minNotifyMoney()) {
            services.notifyOwner(
                snapshot.ownerId(),
                "storage.seller-auto-sold",
                com.aether.config.paper.MessageBundle.unparsed("name", snapshot.displayName()),
                com.aether.config.paper.MessageBundle.unparsed("amount", String.valueOf(totalItems)),
                com.aether.config.paper.MessageBundle.unparsed("money", services.config().formatMoney(netMoney)),
                com.aether.config.paper.MessageBundle.unparsed("tax", String.valueOf(taxPercent))
            );
        }
    }
}
