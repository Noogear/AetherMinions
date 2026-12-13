package com.aether.minions.gui;

import com.aether.gui.menu.GuiWindow;
import com.aether.gui.menu.MenuModule;
import com.aether.gui.menu.MenuRegistry;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Declarative {@link MenuModule} coordinator wiring all AetherMinions v2 sub-menu action handlers
 * (hub/shop, bulk ops, control panel, upgrades, storage, and settings/cosmetics).
 */
final class MinionMenuActions implements MenuModule {

    static final List<String> ACTION_IDS = List.of(
        "open:hub", "open:minion", "open:storage", "open:loadout", "open:customize", "open:manage",
        "open:my-minions", "open:shop", "open:logs", "open:admin-minions",
        "open:settings", "open:manage-users", "open:skins", "open:particles",
        "open:feed-food", "open:upgrades",
        "cycle-filter", "batch-feed-all", "batch-collect-exp", "batch-toggle-working",
        "teleport-minion", "buy-minion", "take-item", "take-item-one", "take-item-stack",
        "take-item-all", "sell-item", "remove-trusted-user",
        "select-skin", "reset-skin", "select-particle", "preview-particle",
        "info", "feed-money", "upgrade", "rotate", "collect-exp", "link-chest", "unlink-chest",
        "pickup", "teleport",
        "install-upgrade", "remove-upgrade",
        "install-upgrade-0", "install-upgrade-1", "install-upgrade-2",
        "install-upgrade-3", "install-upgrade-4", "install-upgrade-5",
        "remove-upgrade-0", "remove-upgrade-1", "remove-upgrade-2",
        "remove-upgrade-3", "remove-upgrade-4", "remove-upgrade-5",
        "toggle-working", "toggle-hologram", "toggle-particle", "toggle-storage",
        "rename", "reset-name", "smelt-all", "sell-all", "drop-all", "take-all",
        "add-user", "confirm-feed"
    );

    private final MinionHubAndShopActions hubAndShopActions;
    private final MinionBulkActions bulkActions;
    private final MinionControlActions controlActions;
    private final MinionUpgradeActions upgradeActions;
    private final MinionStorageActions storageActions;
    private final MinionSettingsAndCosmeticsActions settingsAndCosmeticsActions;

    MinionMenuActions(
        SparrowMenuEngine engine,
        MinionRuntime runtime,
        MinionServiceImpl service,
        MinionSubMenus subMenus
    ) {
        this.hubAndShopActions = new MinionHubAndShopActions(engine, runtime, service, subMenus);
        this.bulkActions = new MinionBulkActions(runtime);
        this.controlActions = new MinionControlActions(engine, runtime, service, subMenus);
        this.upgradeActions = new MinionUpgradeActions(runtime);
        this.storageActions = new MinionStorageActions(runtime, subMenus);
        this.settingsAndCosmeticsActions = new MinionSettingsAndCosmeticsActions(engine, runtime);
    }

    @Override
    public void register(MenuRegistry registry) {
        hubAndShopActions.register(registry);
        bulkActions.register(registry);
        controlActions.register(registry);
        upgradeActions.register(registry);
        storageActions.register(registry);
        settingsAndCosmeticsActions.register(registry);
    }

    void handlePickupFromGui(Player player, MinionActor actor, @Nullable GuiWindow window) {
        controlActions.handlePickupFromGui(player, actor, window);
    }
}
