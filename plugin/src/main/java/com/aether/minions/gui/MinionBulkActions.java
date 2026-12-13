package com.aether.minions.gui;

import com.aether.config.paper.MessageBundle;
import com.aether.economy.ledger.TxChannel;
import com.aether.action.ActionResult;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MutableAetherSignal;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import com.aether.minions.hook.MachineDeposits;
import com.aether.minions.runtime.MinionRuntime;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Hub bulk operation handlers: filter cycling, batch feed, batch exp collect, and batch pause/resume.
 */
final class MinionBulkActions {

    private final MinionRuntime runtime;

    MinionBulkActions(MinionRuntime runtime) {
        this.runtime = runtime;
    }

    void register(MenuRegistry registry) {
        registry.registerAction("cycle-filter", ctx -> {
            MutableAetherSignal<MenuSupport.HubFilter> filterSig = ctx.get(MenuSupport.HUB_FILTER_SIGNAL);
            MutableAetherSignal<Integer> refreshSig = ctx.get(MenuSupport.HUB_REFRESH_SIGNAL);
            if (filterSig != null) filterSig.set(filterSig.get().next());
            if (refreshSig != null) refreshSig.set(refreshSig.get() + 1);
        });

        registry.registerAction("batch-feed-all", ctx -> {
            Player player = ctx.player();
            var fp = runtime.config().main().featurePermissions();
            if (!fp.hasFeature(player, fp.batchFeed())) {
                runtime.config().messages().send(player, "common.feature-no-permission");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            if (runtime.config().main().gameplay().disableHunger()) {
                runtime.config().messages().send(player, "feed.not-hungry");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            List<MinionActor> hungryActors = new ArrayList<>();
            double totalCost = 0.0;
            for (MinionSnapshot snap : runtime.snapshotsByOwner(player.getUniqueId())) {
                if (snap.hunger() >= snap.maxHunger()) continue;
                MinionActor actor = runtime.actor(snap.id());
                JobSpec job = runtime.config().job(snap.jobId());
                if (actor == null || job == null) continue;
                hungryActors.add(actor);
                totalCost += job.feedMoneyPrice();
            }
            if (hungryActors.isEmpty()) {
                runtime.config().messages().send(player, "batch.none-hungry");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            if (totalCost > 0.0 && !MachineDeposits.chargePlayer(
                runtime.ledger(), player, null, totalCost, TxChannel.MANUAL_GUI, "minion_batch_feed")) {
                runtime.config().messages().send(player, "feed.no-money", MessageBundle.unparsed("price", runtime.config().formatMoney(totalCost)));
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            MutableAetherSignal<Integer> refreshSig = ctx.get(MenuSupport.HUB_REFRESH_SIGNAL);
            List<CompletableFuture<Void>> futures = new ArrayList<>(hungryActors.size());
            for (MinionActor actor : hungryActors) {
                CompletableFuture<Void> done = new CompletableFuture<>();
                futures.add(done);
                actor.shard().execute(() -> {
                    try {
                        MinionSnapshot cur = actor.snapshot();
                        actor.updateHunger(cur.maxHunger(), true, player.getUniqueId());
                    } finally {
                        done.complete(null);
                    }
                });
            }
            double finalCost = totalCost;
            int fedCount = hungryActors.size();
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).whenComplete((_, _) ->
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(
                        player,
                        "batch.fed-all",
                        MessageBundle.unparsed("count", String.valueOf(fedCount)),
                        MessageBundle.unparsed("price", runtime.config().formatMoney(finalCost))
                    );
                    runtime.config().playSound(player, "batch-action");
                    if (refreshSig != null) refreshSig.set(refreshSig.get() + 1);
                }, null)
            );
            return ActionResult.CONTINUE;
        });

        registry.registerAction("batch-collect-exp", ctx -> {
            Player player = ctx.player();
            var fp = runtime.config().main().featurePermissions();
            if (!fp.hasFeature(player, fp.batchExp())) {
                runtime.config().messages().send(player, "common.feature-no-permission");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            List<MinionActor> expActors = new ArrayList<>();
            for (MinionSnapshot snap : runtime.snapshotsByOwner(player.getUniqueId())) {
                if (snap.exp() <= 0) continue;
                MinionActor actor = runtime.actor(snap.id());
                if (actor != null) expActors.add(actor);
            }
            if (expActors.isEmpty()) {
                runtime.config().messages().send(player, "batch.no-exp");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            MutableAetherSignal<Integer> refreshSig = ctx.get(MenuSupport.HUB_REFRESH_SIGNAL);
            AtomicInteger totalExp = new AtomicInteger(0);
            AtomicInteger drainedMinions = new AtomicInteger(0);
            List<CompletableFuture<Void>> futures = new ArrayList<>(expActors.size());
            for (MinionActor actor : expActors) {
                CompletableFuture<Void> done = new CompletableFuture<>();
                futures.add(done);
                actor.shard().execute(() -> {
                    try {
                        int drained = actor.drainCollectedExp();
                        if (drained > 0) {
                            totalExp.addAndGet(drained);
                            drainedMinions.incrementAndGet();
                        }
                    } finally {
                        done.complete(null);
                    }
                });
            }
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).whenComplete((_, _) ->
                runtime.scheduler().runForEntity(player, () -> {
                    int exp = totalExp.get();
                    if (exp <= 0) {
                        runtime.config().messages().send(player, "batch.no-exp");
                        runtime.config().playSound(player, "error");
                    } else {
                        player.giveExp(exp);
                        runtime.config().messages().send(
                            player,
                            "batch.collected-exp",
                            MessageBundle.unparsed("count", String.valueOf(drainedMinions.get())),
                            MessageBundle.unparsed("exp", String.valueOf(exp))
                        );
                        runtime.config().playSound(player, "exp-collected");
                    }
                    if (refreshSig != null) refreshSig.set(refreshSig.get() + 1);
                }, null)
            );
            return ActionResult.CONTINUE;
        });

        registry.registerAction("batch-toggle-working", ctx -> {
            Player player = ctx.player();
            var fp = runtime.config().main().featurePermissions();
            if (!fp.hasFeature(player, fp.batchToggle())) {
                runtime.config().messages().send(player, "common.feature-no-permission");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            List<MinionSnapshot> owned = runtime.snapshotsByOwner(player.getUniqueId());
            if (owned.isEmpty()) {
                runtime.config().messages().send(player, "batch.no-minions");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            boolean targetWorking = owned.stream().noneMatch(s -> s.settings().working());
            MutableAetherSignal<Integer> refreshSig = ctx.get(MenuSupport.HUB_REFRESH_SIGNAL);
            List<CompletableFuture<Void>> futures = new ArrayList<>(owned.size());
            AtomicInteger changed = new AtomicInteger(0);
            for (MinionSnapshot snap : owned) {
                MinionActor actor = runtime.actor(snap.id());
                if (actor == null) continue;
                CompletableFuture<Void> done = new CompletableFuture<>();
                futures.add(done);
                actor.shard().execute(() -> {
                    try {
                        actor.setWorking(player.getUniqueId(), player.getName(), targetWorking);
                        changed.incrementAndGet();
                    } finally {
                        done.complete(null);
                    }
                });
            }
            CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new)).whenComplete((_, _) ->
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(
                        player,
                        targetWorking ? "batch.resumed-all" : "batch.paused-all",
                        MessageBundle.unparsed("count", String.valueOf(changed.get()))
                    );
                    runtime.config().playSound(player, "batch-action");
                    if (refreshSig != null) refreshSig.set(refreshSig.get() + 1);
                }, null)
            );
            return ActionResult.CONTINUE;
        });
    }
}
