package com.aether.minions.gui;

import com.aether.config.paper.MessageBundle;
import com.aether.economy.ledger.TxChannel;
import com.aether.action.ActionResult;
import com.aether.gui.menu.MenuRegistry;
import com.aether.item.InventoryDrops;
import com.aether.minions.config.JobSpec;
import com.aether.minions.hook.MachineDeposits;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Hub navigation and minion shop purchase action handlers.
 */
final class MinionHubAndShopActions {

    private final SparrowMenuEngine engine;
    private final MinionRuntime runtime;
    private final MinionServiceImpl service;
    private final MinionSubMenus subMenus;

    MinionHubAndShopActions(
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
        registry.registerAction("open:hub", ctx -> {
            String tab = ctx.arg(0, "mine").toLowerCase(Locale.ROOT);
            if ("admin".equals(tab) && !ctx.player().hasPermission("aetherminions.admin")
                && !ctx.player().hasPermission("aetherminions.admin.list")) {
                runtime.config().messages().send(ctx.player(), "common.no-permission");
                runtime.config().playSound(ctx.player(), "error");
                return ActionResult.FAIL;
            }
            engine.openHubMenu(ctx.player(), tab, "admin".equals(tab), null, null, ctx.window());
            return ActionResult.CONTINUE;
        });
        registry.registerAction("open:my-minions", ctx -> { engine.openMyMinionsMenu(ctx.player(), ctx.window()); });
        registry.registerAction("open:shop", ctx -> { engine.openShopMenu(ctx.player(), ctx.window()); });
        registry.registerAction("open:logs", ctx -> { engine.openLogsMenu(ctx.player(), false, ctx.window()); });
        registry.registerAction("open:admin-minions", ctx -> {
            Player viewer = ctx.player();
            if (!viewer.hasPermission("aetherminions.admin") && !viewer.hasPermission("aetherminions.admin.list")) {
                runtime.config().messages().send(viewer, "common.no-permission");
                runtime.config().playSound(viewer, "error");
                return ActionResult.FAIL;
            }
            engine.openAdminMinionsMenu(viewer, ctx.window());
            return ActionResult.CONTINUE;
        });

        registry.registerAction("open:storage", ctx -> { engine.openStorageMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:loadout", ctx -> { subMenus.openLoadoutMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:customize", ctx -> {
            String tab = ctx.arg(0, "skins");
            engine.openCustomizeMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), tab, ctx.window());
        }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:manage", ctx -> {
            String tab = ctx.arg(0, "settings");
            engine.openManageMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), tab, ctx.window());
        }, MenuSupport.MINION_ACTOR);

        // Aliases kept so custom server-owner YAML overrides remain ergonomic
        registry.registerAction("open:settings", ctx -> { engine.openManageMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), "settings", ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:manage-users", ctx -> { engine.openManageMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), "trusted", ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:skins", ctx -> { engine.openCustomizeMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), "skins", ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:particles", ctx -> { engine.openCustomizeMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), "particles", ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:feed-food", ctx -> { subMenus.openLoadoutMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), ctx.window()); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("open:upgrades", ctx -> { subMenus.openLoadoutMenu(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR).id(), ctx.window()); }, MenuSupport.MINION_ACTOR);

        registry.registerAction("open:minion", ctx -> {
            Player viewer = ctx.player();
            var fp = runtime.config().main().featurePermissions();
            if (!fp.hasFeature(viewer, fp.remoteManage())) {
                runtime.config().messages().send(viewer, "common.feature-no-permission");
                runtime.config().playSound(viewer, "error");
                return ActionResult.FAIL;
            }
            engine.openMinionMenu(viewer, ctx.require(MenuSupport.MINION_ID), ctx.window());
            return ActionResult.CONTINUE;
        }, MenuSupport.MINION_ID);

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
            if (price > 0.0 && !MachineDeposits.chargePlayer(
                runtime.ledger(), player, null, price, TxChannel.MANUAL_GUI, "minion_buy:" + job.id())) {
                runtime.config().messages().send(player, "shop.no-money", MessageBundle.unparsed("price", runtime.config().formatMoney(price)));
                runtime.config().playSound(player, "error");
                return ActionResult.FAIL;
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
            runtime.config().playSound(player, "purchased");
            return ActionResult.CONTINUE;
        }, MenuSupport.SHOP_JOB);
    }
}
