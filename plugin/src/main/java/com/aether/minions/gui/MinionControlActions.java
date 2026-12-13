package com.aether.minions.gui;

import com.aether.config.paper.MessageBundle;
import com.aether.economy.ledger.TxChannel;
import com.aether.gui.inventory.GuiVirtualInventory;
import com.aether.action.ActionResult;
import com.aether.gui.menu.GuiWindow;
import com.aether.gui.menu.MenuRegistry;
import com.aether.item.InventoryDrops;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.event.MinionPickupEvent;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.hook.MachineDeposits;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Minion control panel action handlers: feeding, rotation, exp collection, chest linking,
 * teleportation, and pickup.
 */
final class MinionControlActions {

    private final SparrowMenuEngine engine;
    private final MinionRuntime runtime;
    private final MinionServiceImpl service;
    private final MinionSubMenus subMenus;

    MinionControlActions(
        SparrowMenuEngine engine,
        MinionRuntime runtime,
        MinionServiceImpl service,
        MinionSubMenus subMenus
    ) {
        this.engine = engine;
        this.runtime = runtime;
        this.service = service;
        this.subMenus = subMenus;
    }

    void register(MenuRegistry registry) {
        registry.registerAction("info", _ -> {});
        registry.registerAction("feed-money", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            MinionSnapshot snap = actor.snapshot();
            JobSpec job = runtime.config().job(snap.jobId());
            if (job == null) return ActionResult.FAIL;
            if (snap.hunger() >= snap.maxHunger()) {
                runtime.config().messages().send(player, "feed.not-hungry");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            double price = job.feedMoneyPrice();
            if (price > 0.0 && !MachineDeposits.chargePlayer(
                runtime.ledger(), player, snap.position(), price, TxChannel.MANUAL_GUI, "minion_feed")) {
                runtime.config().messages().send(player, "feed.no-money", MessageBundle.unparsed("price", runtime.config().formatMoney(price)));
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            actor.shard().execute(() -> actor.updateHunger(snap.maxHunger(), true, player.getUniqueId()));
            runtime.config().messages().send(player, "feed.money", MessageBundle.unparsed("price", runtime.config().formatMoney(price)));
            runtime.config().playSound(player, "minion-fed");
            return ActionResult.CONTINUE;
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("rotate", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> {
                actor.rotateClockwise(player.getUniqueId(), player.getName());
                MinionSnapshot after = actor.snapshot();
                runtime.scheduler().runForEntity(player, () -> {
                    String facingLbl = MenuSupport.localizeFacing(runtime.config().messages(), player.locale(), after.facing());
                    runtime.config().messages().send(player, "minion.rotated", MessageBundle.unparsed("facing", facingLbl));
                    runtime.config().playSound(player, "minion-rotated");
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("collect-exp", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> {
                int drained = actor.drainCollectedExp();
                runtime.scheduler().runForEntity(player, () -> {
                    if (drained <= 0) {
                        runtime.config().messages().send(player, "minion.exp-empty");
                        runtime.config().playSound(player, "error");
                    } else {
                        player.giveExp(drained);
                        runtime.config().messages().send(player, "minion.exp-collected", MessageBundle.unparsed("exp", String.valueOf(drained)));
                        runtime.config().playSound(player, "exp-collected");
                    }
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("link-chest", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            if (ctx.isShiftClick()) {
                handleUnlinkChest(player, actor);
                return;
            }
            runtime.startChestLink(player.getUniqueId(), actor.id());
            if (ctx.window() != null) ctx.window().close();
            runtime.config().messages().send(player, "chest.linking-prompt");
            runtime.config().playSound(player, "ui-click");
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("unlink-chest", ctx -> { handleUnlinkChest(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR)); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("pickup", ctx -> { handlePickupFromGui(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("teleport", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            if (ctx.window() != null) ctx.window().close();
            runtime.teleportPlayerToMinion(ctx.player(), actor.id());
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("confirm-feed", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            GuiVirtualInventory feedTray = ctx.require(MenuSupport.FEED_TRAY);
            Player player = ctx.player();
            MinionSnapshot snap = actor.snapshot();
            int missing = Math.max(0, snap.maxHunger() - snap.hunger());
            if (missing <= 0) {
                runtime.config().messages().send(player, "feed.not-hungry");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            int totalGained = 0;
            ItemStack[] contents = feedTray.snapshot();
            for (int i = 0; i < contents.length && totalGained < missing; i++) {
                ItemStack stack = contents[i];
                if (stack == null || stack.getType() == Material.AIR) continue;
                int perItem = subMenus.resolveFoodRestore(stack);
                if (perItem <= 0) continue;
                int unitsNeeded = (int) Math.ceil((double) (missing - totalGained) / perItem);
                int consume = Math.min(stack.getAmount(), unitsNeeded);
                if (consume <= 0) continue;
                totalGained += consume * perItem;
                if (consume >= stack.getAmount()) {
                    feedTray.setItem(i, null);
                } else {
                    ItemStack rem = stack.clone();
                    rem.setAmount(stack.getAmount() - consume);
                    feedTray.setItem(i, rem);
                }
            }
            if (totalGained <= 0) {
                runtime.config().messages().send(player, "feed.no-food");
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
            }
            int applied = Math.min(missing, totalGained);
            int nextHunger = Math.min(snap.maxHunger(), snap.hunger() + applied);
            actor.shard().execute(() -> actor.updateHunger(nextHunger, false, player.getUniqueId()));
            runtime.config().messages().send(
                player,
                "feed.food",
                MessageBundle.unparsed("restored", String.valueOf(applied)),
                MessageBundle.unparsed("hunger", String.valueOf(nextHunger))
            );
            runtime.config().playSound(player, "minion-fed");
            return ActionResult.CONTINUE;
        }, MenuSupport.MINION_ACTOR, MenuSupport.FEED_TRAY);
    }

    private void handleUnlinkChest(Player player, MinionActor actor) {
        MinionSnapshot snap = actor.snapshot();
        if (snap.linkedChest() == null) {
            runtime.config().messages().send(player, "chest.not-linked");
            runtime.config().playSound(player, "error");
            return;
        }
        actor.shard().execute(() -> actor.linkChest(player.getUniqueId(), player.getName(), null));
        runtime.config().messages().send(player, "chest.unlinked");
        runtime.config().playSound(player, "chest-unlinked");
    }

    void handlePickupFromGui(Player player, MinionActor actor, @Nullable GuiWindow window) {
        MinionSnapshot snap = actor.snapshot();
        boolean ownerOrAdmin = snap.ownerId().equals(player.getUniqueId())
            || player.hasPermission("aetherminions.admin.interact")
            || player.hasPermission("aetherminions.admin");
        if (!ownerOrAdmin) {
            runtime.config().messages().send(player, "minion.protection-denied");
            runtime.config().playSound(player, "error");
            return;
        }
        MainConfig.GameplaySettings gp = runtime.config().main().gameplay();
        int itemHunger = gp.keepHungerOnPickup() ? snap.hunger() : -1;
        long itemStats = gp.keepStatsOnPickup() ? snap.stats() : 0L;
        ItemStack placerItem = service.buildMinionItem(
            snap.jobId(), snap.level(), itemHunger, itemStats, snap.exp(),
            snap.displayName(), snap.skinId(), snap.ownerId(), snap.ownerName()
        );
        MinionPickupEvent event = new MinionPickupEvent(player, snap);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) return;

        actor.shard().execute(() -> {
            if (runtime.actor(actor.id()) != actor) return;
            if (actor.saleBlocksPickup()) {
                runtime.scheduler().runForEntity(player, () -> runtime.config().messages().send(player, "storage.sale-pending"), null);
                return;
            }
            List<ItemStack> storedItems = actor.takeAllStorage();
            ItemStack refundedTool = engine.freezeToolForPickup(actor);
            List<ItemStack> refundedUpgrades = actor.drainRefundableUpgradeItems();
            runtime.removeAndDestroyMinion(actor.id(), player.getUniqueId(), player.getName(), MinionLogType.BREAK);
            List<ItemStack> returned = new ArrayList<>(1 + (refundedTool != null ? 1 : 0) + refundedUpgrades.size());
            returned.add(placerItem);
            if (refundedTool != null && !refundedTool.getType().isAir()) returned.add(refundedTool);
            returned.addAll(refundedUpgrades);
            runtime.scheduler().runForEntity(player, () -> {
                if (window != null) window.close();
                InventoryDrops.giveOrDropAtPlayer(player, returned);
                runtime.config().messages().send(player, "minion.picked-up");
                runtime.config().playSound(player, "minion-picked-up");
            }, null);
            if (!storedItems.isEmpty()) {
                Location dropLoc = snap.position().toCenterLocation();
                if (dropLoc != null && dropLoc.getWorld() != null) {
                    World world = dropLoc.getWorld();
                    runtime.scheduler().runAtLocation(dropLoc, () -> {
                        for (ItemStack s : storedItems) {
                            world.dropItemNaturally(dropLoc, s);
                        }
                    });
                }
            }
        });
    }
}
