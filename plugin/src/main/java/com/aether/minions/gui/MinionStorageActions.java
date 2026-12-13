package com.aether.minions.gui;

import com.aether.config.paper.MessageBundle;
import com.aether.action.ActionResult;
import com.aether.gui.menu.MenuRegistry;
import com.aether.item.InventoryDrops;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.config.JobSpec;
import com.aether.minions.job.UpgradeModuleService;
import com.aether.minions.runtime.MinionRuntime;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * Minion storage menu action handlers: take single/stack/all, sell single/all, smelt all, and drop all.
 */
final class MinionStorageActions {

    private final MinionRuntime runtime;
    private final MinionSubMenus subMenus;

    MinionStorageActions(MinionRuntime runtime, MinionSubMenus subMenus) {
        this.runtime = runtime;
        this.subMenus = subMenus;
    }

    void register(MenuRegistry registry) {
        registry.registerAction("take-item", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            MinionStorageEntry entry = ctx.require(MenuSupport.STORAGE_ENTRY);
            String mode = ctx.arg(0, "").toLowerCase(Locale.ROOT);
            int stackSize = Math.min(entry.amount(), Math.max(1, entry.prototype().getMaxStackSize()));
            switch (mode) {
                case "1", "one" -> subMenus.takeStorageEntry(ctx.player(), actor, entry, 1);
                case "stack" -> subMenus.takeStorageEntry(ctx.player(), actor, entry, stackSize);
                case "all" -> subMenus.takeStorageEntry(ctx.player(), actor, entry, entry.amount());
                case "sell" -> subMenus.sellOrTakeStorageEntry(ctx.player(), actor, entry);
                default -> {
                    if (!ctx.hasClick() || ctx.clickType() == null) return ActionResult.SKIPPED;
                    switch (ctx.clickType()) {
                        case SHIFT_LEFT -> subMenus.sellOrTakeStorageEntry(ctx.player(), actor, entry);
                        case SHIFT_RIGHT -> subMenus.takeStorageEntry(ctx.player(), actor, entry, entry.amount());
                        case RIGHT -> subMenus.takeStorageEntry(ctx.player(), actor, entry, stackSize);
                        case LEFT -> subMenus.takeStorageEntry(ctx.player(), actor, entry, 1);
                        default -> {}
                    }
                }
            }
            return ActionResult.CONTINUE;
        }, MenuSupport.MINION_ACTOR, MenuSupport.STORAGE_ENTRY);

        registry.registerAction("take-item-one", ctx -> {
            subMenus.takeStorageEntry(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), ctx.require(MenuSupport.STORAGE_ENTRY), 1);
        }, MenuSupport.MINION_ACTOR, MenuSupport.STORAGE_ENTRY);
        registry.registerAction("take-item-stack", ctx -> {
            MinionStorageEntry e = ctx.require(MenuSupport.STORAGE_ENTRY);
            subMenus.takeStorageEntry(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), e, Math.min(e.amount(), Math.max(1, e.prototype().getMaxStackSize())));
        }, MenuSupport.MINION_ACTOR, MenuSupport.STORAGE_ENTRY);
        registry.registerAction("take-item-all", ctx -> {
            MinionStorageEntry e = ctx.require(MenuSupport.STORAGE_ENTRY);
            subMenus.takeStorageEntry(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), e, e.amount());
        }, MenuSupport.MINION_ACTOR, MenuSupport.STORAGE_ENTRY);
        registry.registerAction("sell-item", ctx -> {
            subMenus.sellOrTakeStorageEntry(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), ctx.require(MenuSupport.STORAGE_ENTRY));
        }, MenuSupport.MINION_ACTOR, MenuSupport.STORAGE_ENTRY);

        registry.registerAction("smelt-all", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            MinionSnapshot cur = actor.snapshot();
            JobSpec job = runtime.config().job(cur.jobId());
            boolean canSmelt = job != null && (job.levelConfig(cur.level()).smeltAbility()
                || UpgradeModuleService.hasAutoSmelt(cur));
            if (!canSmelt) {
                runtime.config().messages().send(player, "upgrade.requires-higher");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            actor.shard().execute(() -> {
                int count = actor.smeltStorage();
                runtime.scheduler().runForEntity(player, () -> {
                    if (count > 0) {
                        runtime.config().messages().send(player, "storage.smelted", MessageBundle.unparsed("count", String.valueOf(count)));
                        runtime.config().playSound(player, "storage-smelted");
                    } else {
                        runtime.config().messages().send(player, "storage.no-smeltable");
                    }
                }, null);
            });
            return ActionResult.CONTINUE;
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("sell-all", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            MinionSnapshot cur = actor.snapshot();
            JobSpec job = runtime.config().job(cur.jobId());
            if (!JobSpec.hasSellAbility(job, cur)) {
                runtime.config().messages().send(player, "upgrade.requires-higher");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            if (cur.totalStoredItems() <= 0) {
                runtime.config().messages().send(player, "storage.empty");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            ctx.runSlotGuarded(null, () -> {
                CompletableFuture<MinionActor.SellSummary> fut = new CompletableFuture<>();
                actor.shard().execute(() -> {
                    actor.sellAllStorage(player.getUniqueId(), player.getName(), player)
                        .whenComplete((summary, err) -> {
                            if (err != null) {
                                fut.completeExceptionally(err);
                                return;
                            }
                            runtime.scheduler().runForEntity(player, () -> {
                                if (summary.itemsSold() > 0) {
                                    runtime.config().messages().send(
                                        player,
                                        "storage.sold",
                                        MessageBundle.unparsed("count", String.valueOf(summary.itemsSold())),
                                        MessageBundle.unparsed("money", runtime.config().formatMoney(summary.netMoney())),
                                        MessageBundle.unparsed("tax", String.valueOf(summary.taxPercent()))
                                    );
                                    runtime.config().playSound(player, "storage-sold");
                                    ctx.playSuccessRipple();
                                } else {
                                    runtime.config().messages().send(player, "storage.no-sellable");
                                }
                                fut.complete(summary);
                            }, () -> fut.complete(summary));
                        });
                });
                return fut;
            });
            return ActionResult.CONTINUE;
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("drop-all", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            if (actor.snapshot().totalStoredItems() <= 0) {
                runtime.config().messages().send(player, "storage.empty");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            actor.shard().execute(() -> {
                int dropped = actor.dropAllStorage(player.getUniqueId(), player.getName());
                runtime.scheduler().runForEntity(player, () -> {
                    if (dropped > 0) {
                        runtime.config().messages().send(player, "storage.dropped");
                        runtime.config().playSound(player, "minion-picked-up");
                    } else {
                        runtime.config().messages().send(player, "storage.empty");
                    }
                }, null);
            });
            return ActionResult.CONTINUE;
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("take-all", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> {
                List<ItemStack> all = actor.takeAllStorage();
                if (all.isEmpty()) {
                    runtime.scheduler().runForEntity(player, () -> runtime.config().messages().send(player, "storage.empty"), null);
                    return;
                }
                runtime.scheduler().runForEntity(player, () -> {
                    List<ItemStack> leftover = InventoryDrops.giveOrKeepRemainder(player, all);
                    if (!leftover.isEmpty()) {
                        actor.shard().execute(() -> actor.refundUnplacedItems(leftover));
                        runtime.config().messages().send(player, "storage.player-full");
                    } else {
                        runtime.config().messages().send(player, "storage.took-all");
                    }
                    runtime.config().playSound(player, "storage-took");
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);
    }
}
