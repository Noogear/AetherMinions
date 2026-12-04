package com.aether.minions.gui;

import com.aether.common.format.NumberFormatUtil;
import com.aether.config.paper.MessageBundle;
import com.aether.gui.menu.ActionResult;
import com.aether.gui.menu.MenuModule;
import com.aether.gui.menu.MenuRegistry;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.event.MinionPickupEvent;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.api.model.MinionUpgradeEntry;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.SkinsConfig;
import com.aether.minions.job.ToolSupport;
import com.aether.minions.job.UpgradeModuleService;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import com.aether.item.InventoryDrops;
import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Declarative {@link MenuModule} registering all AetherMinions typed {@code call:} actions and
 * housing their corresponding domain handlers.
 */
final class MinionMenuActions implements MenuModule {

    static final List<String> ACTION_IDS = List.of(
        "open:my-minions", "open:shop", "open:logs", "open:admin-minions",
        "open:storage", "open:settings", "open:manage-users", "open:skins",
        "open:particles", "open:feed-food", "open:upgrades", "open:minion",
        "teleport-minion", "buy-minion", "take-item", "take-item-one", "take-item-stack",
        "take-item-all", "sell-item", "remove-trusted-user", "select-skin", "select-particle",
        "info", "feed-money", "upgrade", "rotate", "collect-exp", "link-chest", "unlink-chest",
        "equip-tool", "unequip-tool", "pickup", "teleport",
        "install-upgrade", "remove-upgrade",
        "install-upgrade-0", "install-upgrade-1", "install-upgrade-2",
        "install-upgrade-3", "install-upgrade-4", "install-upgrade-5",
        "remove-upgrade-0", "remove-upgrade-1", "remove-upgrade-2",
        "remove-upgrade-3", "remove-upgrade-4", "remove-upgrade-5",
        "toggle-working", "toggle-hologram", "toggle-particle", "toggle-storage",
        "rename", "reset-name", "smelt-all", "sell-all", "drop-all", "take-all",
        "add-user", "confirm-feed", "reset-skin", "confirm-yes"
    );

    private final SparrowMenuEngine engine;
    private final MinionRuntime runtime;
    private final MinionServiceImpl service;
    private final MinionSubMenus subMenus;

    MinionMenuActions(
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

    @Override
    public void register(MenuRegistry registry) {
        registerNavigationActions(registry);
        registerMinionOpsActions(registry);
        registerStorageActions(registry);
        registerSettingsAndSocialActions(registry);
    }

    private void registerNavigationActions(MenuRegistry registry) {
        registry.registerAction("open:my-minions", ctx -> { engine.openMyMinionsMenu(ctx.player(), ctx.window()); });
        registry.registerAction("open:shop", ctx -> { engine.openShopMenu(ctx.player(), ctx.window()); });
        registry.registerAction("open:logs", ctx -> { engine.openLogsMenu(ctx.player(), false, ctx.window()); });
        registry.registerAction("open:admin-minions", ctx -> {
            Player viewer = ctx.player();
            if (!viewer.hasPermission("aetherminions.admin")) {
                runtime.config().messages().send(viewer, "common.no-permission");
                runtime.config().sounds().play(viewer, "error");
                return ActionResult.FAIL;
            }
            engine.openAdminMinionsMenu(viewer, ctx.window());
            return ActionResult.OK;
        });

        registry.registerAction("open:storage", ctx -> { engine.openStorageMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:settings", ctx -> { engine.openSettingsMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:manage-users", ctx -> { engine.openManageUsersMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:skins", ctx -> { engine.openSkinsMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:particles", ctx -> { engine.openParticlesMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:feed-food", ctx -> { subMenus.openFeedFoodMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:upgrades", ctx -> { engine.openUpgradesMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:minion", ctx -> { engine.openMinionMenu(ctx.player(), ctx.require(MenuSupport.MINION_ID), ctx.window()); }, MenuSupport.MINION_ID);

        registry.registerAction("teleport-minion", ctx -> {
            UUID minionId = ctx.require(MenuSupport.MINION_ID);
            if (ctx.window() != null) ctx.window().close();
            runtime.teleportPlayerToMinion(ctx.player(), minionId);
        }, MenuSupport.MINION_ID);

        registry.registerAction("buy-minion", ctx -> {
            JobSpec job = ctx.require(MenuSupport.SHOP_JOB);
            Player player = ctx.player();
            if (!job.showOnShop()) {
                runtime.config().messages().send(player, "shop.disabled");
                return ActionResult.FAIL;
            }
            double price = job.shopPrice();
            Runnable executeBuy = () -> {
                if (price > 0.0 && (!runtime.economy().isAvailable() || !runtime.economy().withdraw(player, price))) {
                    runtime.config().messages().send(player, "shop.no-money", MessageBundle.unparsed("price", runtime.config().formatMoney(price)));
                    runtime.config().sounds().play(player, "error");
                    return;
                }
                ItemStack minionItem = service.createMinionItem(job.id(), 1, -1);
                if (minionItem != null) {
                    InventoryDrops.giveOrDropAtPlayer(player, List.of(minionItem));
                }
                runtime.config().messages().send(
                    player,
                    "shop.purchased",
                    MessageBundle.unparsed("job", job.translatedName()),
                    MessageBundle.unparsed("price", runtime.config().formatMoney(price))
                );
                runtime.config().sounds().play(player, "purchased");
            };
            if (engine.shouldConfirm("buy", price)) {
                engine.openConfirm(
                    ctx.window(),
                    player,
                    "ui-menus.confirm.buy-title",
                    "ui-menus.confirm.buy-body",
                    executeBuy,
                    MessageBundle.unparsed("job", job.translatedName()),
                    MessageBundle.unparsed("price", runtime.config().formatMoney(price))
                );
            } else {
                executeBuy.run();
            }
            return ActionResult.OK;
        }, MenuSupport.SHOP_JOB);
    }

    private void registerMinionOpsActions(MenuRegistry registry) {
        registry.registerAction("info", ctx -> {});
        registry.registerAction("feed-money", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            MinionSnapshot snap = actor.snapshot();
            JobSpec job = runtime.config().job(snap.jobId());
            if (job == null) return ActionResult.FAIL;
            if (snap.hunger() >= snap.maxHunger()) {
                runtime.config().messages().send(player, "feed.not-hungry");
                runtime.config().sounds().play(player, "error");
                return ActionResult.FAIL;
            }
            double price = job.feedMoneyPrice();
            if (price > 0.0 && (!runtime.economy().isAvailable() || !runtime.economy().withdraw(player, price))) {
                runtime.config().messages().send(player, "feed.no-money", MessageBundle.unparsed("price", runtime.config().formatMoney(price)));
                runtime.config().sounds().play(player, "error");
                return ActionResult.FAIL;
            }
            actor.shard().execute(() -> actor.updateHunger(snap.maxHunger(), true, player.getUniqueId()));
            runtime.config().messages().send(player, "feed.money", MessageBundle.unparsed("price", runtime.config().formatMoney(price)));
            runtime.config().sounds().play(player, "minion-fed");
            return ActionResult.OK;
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("upgrade", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            MinionSnapshot snap = actor.snapshot();
            JobSpec job = runtime.config().job(snap.jobId());
            JobSpec.JobLevelSpec nextLv = job != null ? job.nextLevelConfig(snap.level()) : null;
            double price = nextLv != null ? nextLv.upgradePrice() : 0.0;
            Runnable executeUpgrade = () -> actor.shard().execute(() -> {
                MinionActor.UpgradeResult res = actor.upgrade(player);
                runtime.scheduler().runForEntity(player, () -> {
                    if (res.success()) {
                        runtime.config().messages().send(player, "upgrade.upgraded", MessageBundle.unparsed("level", String.valueOf(res.newLevel())));
                        runtime.config().sounds().play(player, "minion-upgraded");
                    } else {
                        runtime.config().messages().send(player, res.messageKey(), MessageBundle.unparsed("price", runtime.config().formatMoney(res.paid())));
                        runtime.config().sounds().play(player, "error");
                    }
                }, null);
            });
            if (nextLv != null && engine.shouldConfirm("upgrade", price)) {
                engine.openConfirm(
                    ctx.window(),
                    player,
                    "ui-menus.confirm.upgrade-title",
                    "ui-menus.confirm.upgrade-body",
                    executeUpgrade,
                    MessageBundle.unparsed("name", snap.displayName()),
                    MessageBundle.unparsed("level", String.valueOf(nextLv.level())),
                    MessageBundle.unparsed("price", runtime.config().formatMoney(price))
                );
            } else {
                executeUpgrade.run();
            }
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
                    runtime.config().sounds().play(player, "minion-rotated");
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
                        runtime.config().sounds().play(player, "error");
                    } else {
                        player.giveExp(drained);
                        runtime.config().messages().send(player, "minion.exp-collected", MessageBundle.unparsed("exp", String.valueOf(drained)));
                        runtime.config().sounds().play(player, "exp-collected");
                    }
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("link-chest", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            if (ctx.click() != null && ctx.click().clickType().isShiftClick()) {
                handleUnlinkChest(player, actor);
                return;
            }
            runtime.startChestLink(player.getUniqueId(), actor.id());
            if (ctx.window() != null) ctx.window().close();
            runtime.config().messages().send(player, "chest.linking-prompt");
            runtime.config().sounds().play(player, "ui-click");
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("unlink-chest", ctx -> { handleUnlinkChest(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR)); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("equip-tool", ctx -> { handleManageToolClick(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), false); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("unequip-tool", ctx -> { handleManageToolClick(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), true); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("pickup", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            String name = actor.snapshot().displayName();
            if (engine.shouldConfirm("pickup", 0.0)) {
                engine.openConfirm(
                    ctx.window(),
                    player,
                    "ui-menus.confirm.pickup-title",
                    "ui-menus.confirm.pickup-body",
                    () -> handlePickupFromGui(player, actor, null),
                    MessageBundle.unparsed("name", name)
                );
            } else {
                handlePickupFromGui(player, actor, ctx.window());
            }
        }, MenuSupport.MINION_ACTOR);
        registry.registerAction("confirm-yes", ctx -> {
            Runnable callback = ctx.require(MenuSupport.CONFIRM_CALLBACK);
            if (ctx.window() != null) {
                ctx.window().close();
            }
            callback.run();
        }, MenuSupport.CONFIRM_CALLBACK);
        registry.registerAction("teleport", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            if (ctx.window() != null) ctx.window().close();
            runtime.teleportPlayerToMinion(ctx.player(), actor.id());
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("install-upgrade", ctx -> { handleUpgradeSlotClick(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), ctx.argInt(0, 0), false); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("remove-upgrade", ctx -> { handleUpgradeSlotClick(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), ctx.argInt(0, 0), true); }, MenuSupport.MINION_ACTOR);
        for (int idx = 0; idx < 6; idx++) {
            final int slotIndex = idx;
            registry.registerAction("install-upgrade-" + idx, ctx -> { handleUpgradeSlotClick(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), slotIndex, false); }, MenuSupport.MINION_ACTOR);
            registry.registerAction("remove-upgrade-" + idx, ctx -> { handleUpgradeSlotClick(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), slotIndex, true); }, MenuSupport.MINION_ACTOR);
        }

        registry.registerAction("confirm-feed", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            VirtualInventory feedTray = ctx.require(MenuSupport.FEED_TRAY);
            Player player = ctx.player();
            MinionSnapshot snap = actor.snapshot();
            int missing = Math.max(0, snap.maxHunger() - snap.hunger());
            if (missing <= 0) {
                runtime.config().messages().send(player, "feed.not-hungry");
                runtime.config().sounds().play(player, "error");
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
                runtime.config().sounds().play(player, "error");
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
            runtime.config().sounds().play(player, "minion-fed");
            return ActionResult.OK;
        }, MenuSupport.MINION_ACTOR, MenuSupport.FEED_TRAY);
    }

    private void registerStorageActions(MenuRegistry registry) {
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
                    if (ctx.click() == null) return ActionResult.SKIPPED;
                    switch (ctx.click().clickType()) {
                        case SHIFT_LEFT -> subMenus.sellOrTakeStorageEntry(ctx.player(), actor, entry);
                        case SHIFT_RIGHT -> subMenus.takeStorageEntry(ctx.player(), actor, entry, entry.amount());
                        case RIGHT -> subMenus.takeStorageEntry(ctx.player(), actor, entry, stackSize);
                        case LEFT -> subMenus.takeStorageEntry(ctx.player(), actor, entry, 1);
                        default -> {}
                    }
                }
            }
            return ActionResult.OK;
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
                || UpgradeModuleService.hasActiveModule(cur, UpgradeModuleService.ModuleType.AUTO_SMELTER));
            if (!canSmelt) {
                runtime.config().messages().send(player, "upgrade.requires-higher");
                runtime.config().sounds().play(player, "error");
                return ActionResult.FAIL;
            }
            actor.shard().execute(() -> {
                int count = actor.smeltStorage();
                runtime.scheduler().runForEntity(player, () -> {
                    if (count > 0) {
                        runtime.config().messages().send(player, "storage.smelted", MessageBundle.unparsed("count", String.valueOf(count)));
                        runtime.config().sounds().play(player, "storage-smelted");
                    } else {
                        runtime.config().messages().send(player, "storage.no-smeltable");
                    }
                }, null);
            });
            return ActionResult.OK;
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("sell-all", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            MinionSnapshot cur = actor.snapshot();
            JobSpec job = runtime.config().job(cur.jobId());
            boolean canSell = job != null && (job.levelConfig(cur.level()).sellAbility()
                || UpgradeModuleService.hasActiveModule(cur, UpgradeModuleService.ModuleType.AUTO_SELLER));
            if (!canSell) {
                runtime.config().messages().send(player, "upgrade.requires-higher");
                runtime.config().sounds().play(player, "error");
                return ActionResult.FAIL;
            }
            if (cur.totalStoredItems() <= 0) {
                runtime.config().messages().send(player, "storage.empty");
                runtime.config().sounds().play(player, "error");
                return ActionResult.FAIL;
            }
            Runnable doSellAll = () -> actor.shard().execute(() -> {
                MinionActor.SellSummary summary = actor.sellAllStorage(player.getUniqueId(), player.getName(), player);
                runtime.scheduler().runForEntity(player, () -> {
                    if (summary.itemsSold() > 0) {
                        runtime.config().messages().send(
                            player,
                            "storage.sold",
                            MessageBundle.unparsed("count", String.valueOf(summary.itemsSold())),
                            MessageBundle.unparsed("money", runtime.config().formatMoney(summary.netMoney())),
                            MessageBundle.unparsed("tax", String.valueOf(summary.taxPercent()))
                        );
                        runtime.config().sounds().play(player, "storage-sold");
                    } else {
                        runtime.config().messages().send(player, "storage.no-sellable");
                    }
                }, null);
            });
            if (engine.shouldConfirm("sell-all", 0.0)) {
                engine.openConfirm(
                    ctx.window(),
                    player,
                    "ui-menus.confirm.sell-all-title",
                    "ui-menus.confirm.sell-all-body",
                    doSellAll,
                    MessageBundle.unparsed("items", String.valueOf(cur.totalStoredItems()))
                );
            } else {
                doSellAll.run();
            }
            return ActionResult.OK;
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("drop-all", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            MinionSnapshot cur = actor.snapshot();
            if (cur.totalStoredItems() <= 0) {
                runtime.config().messages().send(player, "storage.empty");
                runtime.config().sounds().play(player, "error");
                return ActionResult.FAIL;
            }
            Runnable doDropAll = () -> actor.shard().execute(() -> {
                int dropped = actor.dropAllStorage(player.getUniqueId(), player.getName());
                runtime.scheduler().runForEntity(player, () -> {
                    if (dropped > 0) {
                        runtime.config().messages().send(player, "storage.dropped");
                        runtime.config().sounds().play(player, "minion-picked-up");
                    } else {
                        runtime.config().messages().send(player, "storage.empty");
                    }
                }, null);
            });
            if (engine.shouldConfirm("drop-all", 0.0)) {
                engine.openConfirm(
                    ctx.window(),
                    player,
                    "ui-menus.confirm.drop-all-title",
                    "ui-menus.confirm.drop-all-body",
                    doDropAll,
                    MessageBundle.unparsed("items", String.valueOf(cur.totalStoredItems()))
                );
            } else {
                doDropAll.run();
            }
            return ActionResult.OK;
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
                    runtime.config().sounds().play(player, "storage-took");
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);
    }

    private void registerSettingsAndSocialActions(MenuRegistry registry) {
        registry.registerAction("toggle-working", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> {
                actor.toggleWorking(player.getUniqueId(), player.getName());
                boolean working = actor.snapshot().settings().working();
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(player, working ? "setting.working" : "setting.paused");
                    runtime.config().sounds().play(player, "toggle-working");
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("toggle-hologram", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> {
                actor.toggleHologram(player.getUniqueId(), player.getName());
                boolean enabled = actor.snapshot().settings().hologramEnabled();
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(player, enabled ? "setting.hologram-enabled" : "setting.hologram-disabled");
                    runtime.config().sounds().play(player, "toggle-hologram");
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("toggle-particle", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> {
                actor.toggleParticle();
                boolean enabled = actor.snapshot().settings().particleEnabled();
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(player, enabled ? "setting.particle-enabled" : "setting.particle-disabled");
                    runtime.config().sounds().play(player, "toggle-particle");
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("toggle-storage", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> {
                actor.toggleStorage();
                boolean enabled = actor.snapshot().settings().storageEnabled();
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(player, enabled ? "setting.storage-enabled" : "setting.storage-disabled");
                    runtime.config().sounds().play(player, "toggle-storage");
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("rename", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            MessageBundle msgs = runtime.config().messages();
            engine.openTextPrompt(
                ctx.window(),
                player,
                msgs.render(player.locale(), "ui-labels.anvil-rename-title"),
                actor.snapshot().displayName(),
                typed -> {
                    int maxLen = runtime.config().main().gameplay().maxNameLength();
                    if (typed.length() > maxLen) {
                        msgs.send(player, "minion.name-too-long", MessageBundle.unparsed("max", String.valueOf(maxLen)));
                        return false;
                    }
                    actor.shard().execute(() -> actor.rename(player.getUniqueId(), player.getName(), typed));
                    msgs.send(player, "minion.renamed", MessageBundle.unparsed("name", typed));
                    runtime.config().sounds().play(player, "renamed");
                    return true;
                }
            );
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("reset-name", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> {
                actor.resetName(player.getUniqueId(), player.getName());
                String reset = actor.snapshot().displayName();
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(player, "minion.renamed", MessageBundle.unparsed("name", reset));
                    runtime.config().sounds().play(player, "renamed");
                }, null);
            });
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("remove-trusted-user", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            UUID targetId = ctx.require(MenuSupport.TRUSTED_ID);
            String targetName = ctx.require(MenuSupport.TRUSTED_NAME);
            Player player = ctx.player();
            if (!actor.snapshot().ownerId().equals(player.getUniqueId()) && !player.hasPermission("aetherminions.admin")) {
                runtime.config().messages().send(player, "common.no-permission");
                return ActionResult.FAIL;
            }
            Runnable doRemove = () -> {
                actor.shard().execute(() -> actor.removeTrusted(player.getUniqueId(), player.getName(), targetId, targetName));
                runtime.config().messages().send(player, "trust.removed", MessageBundle.unparsed("target", targetName));
                runtime.config().sounds().play(player, "trust-removed");
            };
            if (engine.shouldConfirm("remove-trust", 0.0)) {
                engine.openConfirm(
                    ctx.window(),
                    player,
                    "ui-menus.confirm.remove-trust-title",
                    "ui-menus.confirm.remove-trust-body",
                    doRemove,
                    MessageBundle.unparsed("target", targetName)
                );
            } else {
                doRemove.run();
            }
            return ActionResult.OK;
        }, MenuSupport.MINION_ACTOR, MenuSupport.TRUSTED_ID, MenuSupport.TRUSTED_NAME);

        registry.registerAction("add-user", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            MessageBundle msgs = runtime.config().messages();
            Locale loc = player.locale();
            engine.openTextPrompt(
                ctx.window(),
                player,
                msgs.render(loc, "ui-labels.anvil-trust-title"),
                msgs.raw(loc, "ui-labels.anvil-trust-initial-text"),
                targetName -> {
                    Player onlineTarget = Bukkit.getPlayerExact(targetName);
                    OfflinePlayer target = onlineTarget != null
                        ? onlineTarget
                        : (runtime.config().main().gameplay().allowOfflineTrust() ? Bukkit.getOfflinePlayerIfCached(targetName) : null);
                    if (target == null) {
                        msgs.send(player, "common.player-not-found", MessageBundle.unparsed("player", targetName));
                        runtime.config().sounds().play(player, "error");
                        return false;
                    }
                    String resolvedName = target.getName() != null ? target.getName() : targetName;
                    MinionSnapshot cur = actor.snapshot();
                    if (target.getUniqueId().equals(cur.ownerId()) || cur.trustedPlayers().contains(target.getUniqueId())) {
                        msgs.send(player, "trust.already");
                        runtime.config().sounds().play(player, "error");
                        return false;
                    }
                    actor.shard().execute(() -> actor.addTrusted(player.getUniqueId(), player.getName(), target.getUniqueId(), resolvedName));
                    msgs.send(player, "trust.added", MessageBundle.unparsed("target", resolvedName));
                    runtime.config().sounds().play(player, "trust-added");
                    return true;
                }
            );
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("select-skin", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            String skinId = ctx.require(MenuSupport.SKIN_ID);
            SkinsConfig.SkinEntry skin = ctx.require(MenuSupport.SKIN_ENTRY);
            Boolean unlocked = ctx.get(MenuSupport.SKIN_UNLOCKED);
            Player player = ctx.player();
            if (!Boolean.TRUE.equals(unlocked)) {
                runtime.config().messages().send(player, "setting.skin-invalid");
                runtime.config().sounds().play(player, "error");
                return ActionResult.FAIL;
            }
            actor.shard().execute(() -> actor.applySkin(player.getUniqueId(), player.getName(), skinId));
            runtime.config().messages().send(player, "setting.skin-changed", MessageBundle.unparsed("skin", skin.displayName()));
            runtime.config().sounds().play(player, "skin-changed");
            return ActionResult.OK;
        }, MenuSupport.MINION_ACTOR, MenuSupport.SKIN_ID, MenuSupport.SKIN_ENTRY);

        registry.registerAction("reset-skin", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            actor.shard().execute(() -> actor.applySkin(player.getUniqueId(), player.getName(), null));
            String defaultLbl = runtime.config().messages().raw(player.locale(), "ui-labels.state-default");
            runtime.config().messages().send(player, "setting.skin-changed", MessageBundle.unparsed("skin", defaultLbl));
            runtime.config().sounds().play(player, "skin-changed");
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("select-particle", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            String particleName = ctx.require(MenuSupport.PARTICLE_NAME);
            Player player = ctx.player();
            Boolean unlocked = ctx.get(MenuSupport.PARTICLE_UNLOCKED);
            if (Boolean.FALSE.equals(unlocked)) {
                runtime.config().messages().send(player, "common.no-permission");
                runtime.config().sounds().play(player, "error");
                return ActionResult.FAIL;
            }
            var pEntry = ctx.get(MenuSupport.PARTICLE_ENTRY);
            double price = pEntry != null ? pEntry.price() : 0.0;
            if (price > 0.0 && (!runtime.economy().isAvailable() || !runtime.economy().withdraw(player, price))) {
                runtime.config().messages().send(player, "shop.no-money", MessageBundle.unparsed("price", runtime.config().formatMoney(price)));
                runtime.config().sounds().play(player, "error");
                return ActionResult.FAIL;
            }
            actor.shard().execute(() -> actor.setParticle(particleName));
            String display = pEntry != null && !pEntry.displayName().isBlank() ? pEntry.displayName() : particleName;
            runtime.config().messages().send(player, "setting.particle-changed", MessageBundle.unparsed("particle", display));
            runtime.config().sounds().play(player, "particle-changed");
            return ActionResult.OK;
        }, MenuSupport.MINION_ACTOR, MenuSupport.PARTICLE_NAME);
    }

    private void handleUnlinkChest(Player player, MinionActor actor) {
        MinionSnapshot snap = actor.snapshot();
        if (snap.linkedChest() == null) {
            runtime.config().messages().send(player, "chest.not-linked");
            runtime.config().sounds().play(player, "error");
            return;
        }
        actor.shard().execute(() -> actor.linkChest(player.getUniqueId(), player.getName(), null));
        runtime.config().messages().send(player, "chest.unlinked");
        runtime.config().sounds().play(player, "chest-unlinked");
    }

    private void handleUpgradeSlotClick(Player player, MinionActor actor, int slotIndex, boolean remove) {
        if (slotIndex < 0 || slotIndex >= UpgradeModuleService.maxSlots()) {
            return;
        }
        MinionSnapshot snap = actor.snapshot();
        int unlocked = UpgradeModuleService.unlockedSlotCount(snap.level());
        if (slotIndex >= unlocked) {
            runtime.config().messages().send(player, "upgrade.slot-locked");
            runtime.config().sounds().play(player, "error");
            return;
        }
        if (remove) {
            actor.shard().execute(() -> {
                var removed = actor.removeUpgrade(player.getUniqueId(), player.getName(), slotIndex);
                runtime.scheduler().runForEntity(player, () -> {
                    if (removed == null) {
                        runtime.config().sounds().play(player, "error");
                        return;
                    }
                    if (!removed.isTimed() && !removed.isExpired(System.currentTimeMillis())) {
                        ItemStack back = ToolSupport.deserializeTool(removed.itemBytes());
                        if (back != null && !back.getType().isAir()) {
                            InventoryDrops.giveOrDropAtPlayer(player, List.of(back));
                        }
                    }
                    runtime.config().messages().send(player, "upgrade.unequipped",
                        MessageBundle.unparsed("slot", String.valueOf(slotIndex + 1)));
                    runtime.config().sounds().play(player, "upgrade-removed");
                }, null);
            });
            return;
        }
        ItemStack inHand = player.getInventory().getItemInMainHand();
        var spec = UpgradeModuleService.resolveFromItem(
            inHand, runtime.config().main().gameplay().allowVanillaFuels());
        if (spec == null) {
            runtime.config().messages().send(player, "upgrade.invalid");
            runtime.config().sounds().play(player, "error");
            return;
        }
        ItemStack single = inHand.clone();
        single.setAmount(1);
        byte[] bytes = ToolSupport.serializeTool(single);
        if (inHand.getAmount() <= 1) {
            player.getInventory().setItemInMainHand(null);
        } else {
            ItemStack rem = inHand.clone();
            rem.setAmount(inHand.getAmount() - 1);
            player.getInventory().setItemInMainHand(rem);
        }
        long expireAt = spec.isTimed() ? System.currentTimeMillis() + spec.durationMillis() : 0L;
        var entry = new MinionUpgradeEntry(slotIndex, spec.id(), bytes != null ? bytes : new byte[0], expireAt);
        actor.shard().execute(() -> {
            var prev = actor.installUpgrade(player.getUniqueId(), player.getName(), entry);
            runtime.scheduler().runForEntity(player, () -> {
                if (prev != null && !prev.isTimed() && !prev.isExpired(System.currentTimeMillis())) {
                    ItemStack back = ToolSupport.deserializeTool(prev.itemBytes());
                    if (back != null && !back.getType().isAir()) {
                        InventoryDrops.giveOrDropAtPlayer(player, List.of(back));
                    }
                }
                runtime.config().messages().send(player, "upgrade.equipped",
                    MessageBundle.unparsed("module", spec.displayName()),
                    MessageBundle.unparsed("slot", String.valueOf(slotIndex + 1)));
                runtime.config().sounds().play(player, "upgrade-equipped");
            }, null);
        });
    }

    private void handleManageToolClick(Player player, MinionActor actor, boolean unequip) {
        JobSpec job = runtime.config().job(actor.snapshot().jobId());
        if (!runtime.config().main().gameplay().tools().enabled()
            || !ToolSupport.supportsTool(job)) {
            runtime.config().messages().send(player, "tool.unsupported");
            runtime.config().sounds().play(player, "error");
            return;
        }
        if (unequip) {
            actor.shard().execute(() -> {
                ItemStack prev = actor.unequipCustomTool(player.getUniqueId(), player.getName());
                runtime.scheduler().runForEntity(player, () -> {
                    if (prev != null && !prev.getType().isAir()) {
                        InventoryDrops.giveOrDropAtPlayer(player, List.of(prev));
                        runtime.config().messages().send(player, "tool.unequipped");
                        runtime.config().sounds().play(player, "tool-unequipped");
                    } else {
                        runtime.config().sounds().play(player, "error");
                    }
                }, null);
            });
            return;
        }
        ItemStack inHand = player.getInventory().getItemInMainHand();
        if (!ToolSupport.isValidToolForJob(job, inHand)) {
            runtime.config().messages().send(player, "tool.invalid");
            runtime.config().sounds().play(player, "error");
            return;
        }
        ItemStack toEquip = inHand.clone();
        toEquip.setAmount(1);
        if (inHand.getAmount() <= 1) {
            player.getInventory().setItemInMainHand(null);
        } else {
            ItemStack rem = inHand.clone();
            rem.setAmount(inHand.getAmount() - 1);
            player.getInventory().setItemInMainHand(rem);
        }
        actor.shard().execute(() -> {
            ItemStack prev = actor.equipCustomTool(player.getUniqueId(), player.getName(), toEquip);
            runtime.scheduler().runForEntity(player, () -> {
                if (prev != null && !prev.getType().isAir()) {
                    InventoryDrops.giveOrDropAtPlayer(player, List.of(prev));
                }
                runtime.config().messages().send(
                    player,
                    "tool.equipped",
                    net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.component(
                        "tool",
                        net.kyori.adventure.text.Component.translatable(toEquip)
                    )
                );
                runtime.config().sounds().play(player, "tool-equipped");
            }, null);
        });
    }

    void handlePickupFromGui(Player player, MinionActor actor, @Nullable Window window) {
        MinionSnapshot snap = actor.snapshot();
        boolean ownerOrAdmin = snap.ownerId().equals(player.getUniqueId())
            || player.hasPermission("aetherminions.admin.interact")
            || player.hasPermission("aetherminions.admin");
        if (!ownerOrAdmin) {
            runtime.config().messages().send(player, "minion.protection-denied");
            runtime.config().sounds().play(player, "error");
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
        if (event.isCancelled()) {
            return;
        }
        if (window != null) {
            window.close();
        }
        actor.shard().execute(() -> {
            List<ItemStack> storedItems = actor.takeAllStorage();
            ItemStack refundedTool = actor.customTool();
            List<ItemStack> refundedUpgrades = actor.drainRefundableUpgradeItems();
            runtime.removeAndDestroyMinion(actor.id(), player.getUniqueId(), player.getName(), MinionLogType.BREAK);
            List<ItemStack> returned = new ArrayList<>(1 + (refundedTool != null ? 1 : 0) + refundedUpgrades.size());
            returned.add(placerItem);
            if (refundedTool != null && !refundedTool.getType().isAir()) {
                returned.add(refundedTool);
            }
            returned.addAll(refundedUpgrades);
            runtime.scheduler().runForEntity(player, () -> {
                InventoryDrops.giveOrDropAtPlayer(player, returned);
                runtime.config().messages().send(player, "minion.picked-up");
                runtime.config().sounds().play(player, "minion-picked-up");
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
