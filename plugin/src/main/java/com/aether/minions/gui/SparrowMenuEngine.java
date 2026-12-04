package com.aether.minions.gui;

import com.aether.common.format.NumberFormatUtil;
import com.aether.config.paper.MessageBundle;
import com.aether.gui.menu.DeclarativeMenuHost;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuSession;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import com.aether.item.InventoryDrops;
import net.kyori.adventure.text.Component;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Declarative GUI facade powering all 14 AetherMinions menus via {@link DeclarativeMenuHost},
 * {@link MinionMenuDataSources}, and {@link MinionMenuActions}.
 */
public final class SparrowMenuEngine {

    private final MinionRuntime runtime;
    final MinionServiceImpl service;
    private final MinionSubMenus subMenus;
    private final MinionMenuActions actions;
    private final DeclarativeMenuHost menuHost;
    final MenuRegistry menuRegistry;
    private volatile long syncedConfigRevision = -1L;

    public SparrowMenuEngine(MinionRuntime runtime, MinionServiceImpl service) {
        this.runtime = runtime;
        this.service = service;
        this.subMenus = new MinionSubMenus(this, runtime);
        this.actions = new MinionMenuActions(this, runtime, service, this.subMenus);
        this.menuHost = DeclarativeMenuHost.builder(runtime.plugin())
            .enableDialogPrompts()
            .messages(runtime.config().messages())
            .install(new MinionMenuDataSources(runtime), this.actions)
            .build();
        this.menuRegistry = this.menuHost.registry();
        this.menuRegistry.setSoundPresetPlayer((player, key) -> {
            var sounds = runtime.config().sounds();
            if (sounds != null && sounds.sounds().containsKey(key)) {
                sounds.play(player, key);
                return true;
            }
            return false;
        });
        syncMenusIfNeeded();
    }

    /**
     * Headless helper registering all AetherMinions data sources and actions onto a test
     * {@link MenuRegistry} for static menu YAML validation.
     */
    public static void registerForValidation(MenuRegistry registry) {
        registry.registerValidationStubs(MinionMenuDataSources.SOURCE_IDS, MinionMenuActions.ACTION_IDS);
    }

    void syncMenusIfNeeded() {
        long rev = runtime.config().revision();
        if (rev == syncedConfigRevision) {
            return;
        }
        synchronized (this) {
            if (rev == syncedConfigRevision) {
                return;
            }
            menuHost.compileSpecs(runtime.config().menus().values(), runtime.config().messages());
            this.syncedConfigRevision = rev;
        }
    }

    public boolean canAccessMinion(Player player, MinionSnapshot snap) {
        return snap.isTrustedOrOwner(player.getUniqueId())
            || player.hasPermission("aetherminions.admin.interact")
            || player.hasPermission("aetherminions.admin");
    }

    public void handleMinionWorldClick(
        Player player,
        UUID minionId,
        boolean sneak,
        com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity.InteractAction action
    ) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) {
            runtime.config().messages().send(player, "minion.not-found");
            return;
        }
        MinionSnapshot snap = actor.snapshot();
        boolean adminBypass = player.hasPermission("aetherminions.admin.interact")
            || player.hasPermission("aetherminions.admin");
        if (!canAccessMinion(player, snap)) {
            runtime.config().messages().send(player, "minion.protection-denied");
            runtime.config().sounds().play(player, "error");
            return;
        }
        if (!adminBypass) {
            Location loc = snap.position().toCenterLocation();
            if (loc != null && !runtime.protection().canInteractAt(player, loc)) {
                runtime.config().messages().send(player, "minion.protection-denied");
                runtime.config().sounds().play(player, "error");
                return;
            }
        }

        MainConfig.ClickBindings bindings = runtime.config().main().gameplay().clickActions();
        boolean isLeft = action == com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity.InteractAction.ATTACK;
        MainConfig.ClickAction chosen = isLeft
            ? (sneak ? bindings.sneakLeftClick() : bindings.leftClick())
            : (sneak ? bindings.sneakRightClick() : bindings.rightClick());

        switch (chosen) {
            case NONE -> {}
            case OPEN_MENU -> openMinionMenu(player, minionId);
            case ROTATE -> actor.shard().execute(() -> {
                actor.rotateClockwise(player.getUniqueId(), player.getName());
                MinionSnapshot after = actor.snapshot();
                runtime.scheduler().runForEntity(player, () -> {
                    String facingLbl = MenuSupport.localizeFacing(runtime.config().messages(), player.locale(), after.facing());
                    runtime.config().messages().send(player, "minion.rotated", MessageBundle.unparsed("facing", facingLbl));
                    runtime.config().sounds().play(player, "minion-rotated");
                }, null);
            });
            case TOGGLE_PAUSE -> actor.shard().execute(() -> {
                actor.toggleWorking(player.getUniqueId(), player.getName());
                boolean working = actor.snapshot().settings().working();
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(player, working ? "setting.working" : "setting.paused");
                    runtime.config().sounds().play(player, "ui-click");
                }, null);
            });
            case QUICK_COLLECT_ALL -> actor.shard().execute(() -> {
                int drainedExp = actor.drainCollectedExp();
                List<ItemStack> items = actor.takeAllStorage();
                runtime.scheduler().runForEntity(player, () -> {
                    if (drainedExp > 0) {
                        player.giveExp(drainedExp);
                        runtime.config().messages().send(player, "minion.exp-collected", MessageBundle.unparsed("exp", String.valueOf(drainedExp)));
                    }
                    if (!items.isEmpty()) {
                        List<ItemStack> leftover = InventoryDrops.giveOrKeepRemainder(player, items);
                        if (!leftover.isEmpty()) {
                            actor.shard().execute(() -> actor.refundUnplacedItems(leftover));
                            runtime.config().messages().send(player, "storage.player-full");
                        } else {
                            runtime.config().messages().send(player, "storage.took-all");
                        }
                        runtime.config().sounds().play(player, "storage-took");
                    } else if (drainedExp <= 0) {
                        runtime.config().messages().send(player, "storage.empty");
                    } else {
                        runtime.config().sounds().play(player, "exp-collected");
                    }
                }, null);
            });
            case QUICK_SELL -> {
                JobSpec job = runtime.config().job(snap.jobId());
                if (!JobSpec.hasSellAbility(job, snap)) {
                    runtime.config().messages().send(player, "upgrade.requires-higher");
                    runtime.config().sounds().play(player, "error");
                    return;
                }
                actor.shard().execute(() -> {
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
            }
            case PICKUP -> actions.handlePickupFromGui(player, actor, null);
        }
    }

    public void openStorageDirect(Player player, UUID minionId) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) {
            runtime.config().messages().send(player, "minion.not-found");
            return;
        }
        if (!canAccessMinion(player, actor.snapshot())) {
            runtime.config().messages().send(player, "minion.protection-denied");
            runtime.config().sounds().play(player, "error");
            return;
        }
        openStorageMenu(player, minionId, null);
    }

    void openTextPrompt(
        @Nullable Window parent,
        Player player,
        Component title,
        String initialText,
        Predicate<String> onSubmit
    ) {
        MessageBundle msgs = runtime.config().messages();
        Locale loc = player.locale();
        boolean preferDialog = runtime.config().main().gameplay().preferDialog();
        menuHost.openAnvilOrDialog(
            parent,
            player,
            preferDialog,
            title,
            Component.empty(),
            initialText,
            msgs.render(loc, "ui-labels.prompt-submit"),
            msgs.render(loc, "ui-labels.prompt-cancel"),
            List.of(msgs.render(loc, "ui-labels.prompt-anvil-lore")),
            () -> runtime.config().sounds().play(player, "ui-click"),
            onSubmit
        );
    }

    boolean shouldConfirm(String action, double cost) {
        var confirm = runtime.config().main().gameplay().confirm();
        if (confirm.highCostThreshold() > 0.0 && cost >= confirm.highCostThreshold()) {
            return true;
        }
        return switch (action) {
            case "pickup" -> confirm.pickup();
            case "sell-all" -> confirm.sellAll();
            case "drop-all" -> confirm.dropAll();
            case "remove-trust" -> confirm.removeTrust();
            case "buy" -> confirm.buyMinion();
            case "upgrade" -> confirm.upgrade();
            default -> false;
        };
    }

    private void openDeclarative(String menuId, @Nullable Window parent, Player player, MenuSession session) {
        syncMenusIfNeeded();
        menuHost.openOrNavigate(menuId, parent, player, session);
    }

    void openConfirm(
        @Nullable Window parent,
        Player player,
        String titleKey,
        String bodyKey,
        Runnable onConfirm,
        net.kyori.adventure.text.minimessage.tag.resolver.TagResolver... resolvers
    ) {
        MessageBundle msgs = runtime.config().messages();
        Locale loc = player.locale();
        MenuSession session = MenuSession.builder()
            .contextTag("confirm")
            .attr(MenuSupport.CONFIRM_CALLBACK, onConfirm)
            .componentVar("title", msgs.render(loc, titleKey, resolvers))
            .componentVar("body", msgs.render(loc, bodyKey, resolvers))
            .build();
        openDeclarative("confirm", parent, player, session);
    }

    public void openMainMenu(Player player) {
        openDeclarative("main", null, player, MenuSession.EMPTY);
    }

    public void openMyMinionsMenu(Player player) {
        openMyMinionsMenu(player, null);
    }

    void openMyMinionsMenu(Player player, @Nullable Window parent) {
        int count = runtime.snapshotsByOwner(player.getUniqueId()).size();
        MenuSession session = MenuSession.builder()
            .contextTag("my-minions")
            .var("count", count)
            .build();
        openDeclarative("my-minions", parent, player, session);
    }

    public void openShopMenu(Player player) {
        openShopMenu(player, null);
    }

    void openShopMenu(Player player, @Nullable Window parent) {
        openDeclarative("shop", parent, player, MenuSession.builder().contextTag("shop").build());
    }

    public void openMinionMenu(Player player, UUID minionId) {
        openMinionMenu(player, minionId, null);
    }

    void openMinionMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) {
            runtime.config().messages().send(player, "minion.not-found");
            return;
        }
        if (!canAccessMinion(player, actor.snapshot())) {
            runtime.config().messages().send(player, "minion.protection-denied");
            runtime.config().sounds().play(player, "error");
            return;
        }
        openDeclarative("minion", parent, player, MenuSupport.buildReactiveMinionSession(runtime, player, actor, "minion"));
    }

    public void openUpgradesMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) {
            runtime.config().messages().send(player, "minion.not-found");
            return;
        }
        openDeclarative("upgrades", parent, player, MenuSupport.buildReactiveMinionSession(runtime, player, actor, "upgrades"));
    }

    void openStorageMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        openDeclarative("storage", parent, player, MenuSupport.buildReactiveMinionSession(runtime, player, actor, "storage"));
    }

    void openSettingsMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        openDeclarative("settings", parent, player, MenuSupport.buildReactiveMinionSession(runtime, player, actor, "settings"));
    }

    void openManageUsersMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        openDeclarative("manage-users", parent, player, MenuSupport.buildReactiveMinionSession(runtime, player, actor, "manage-users"));
    }

    void openSkinsMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MenuSession session = MenuSession.builder()
            .contextTag("skins")
            .attr(MenuSupport.MINION_ACTOR, actor)
            .build();
        openDeclarative("skins", parent, player, session);
    }

    void openParticlesMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        openDeclarative("particles", parent, player, MenuSupport.buildReactiveMinionSession(runtime, player, actor, "particles"));
    }

    public void openLogsMenu(Player player, boolean allServer) {
        openLogsMenu(player, allServer, null);
    }

    void openLogsMenu(Player player, boolean allServer, @Nullable Window parent) {
        MenuSession session = MenuSession.builder()
            .contextTag("logs")
            .attr(MenuSupport.LOGS_ALL_SERVER, allServer)
            .build();
        openDeclarative("logs", parent, player, session);
    }

    public void openAdminMinionsMenu(Player player) {
        openFilteredAdminMenu(player, null, null, null);
    }

    void openAdminMinionsMenu(Player player, @Nullable Window parent) {
        openFilteredAdminMenu(player, null, null, parent);
    }

    public void openAdminPlayerMinionsMenu(Player viewer, UUID targetOwnerId, String targetName) {
        openFilteredAdminMenu(viewer, targetOwnerId, targetName, null);
    }

    private void openFilteredAdminMenu(
        Player player,
        @Nullable UUID targetOwnerId,
        @Nullable String targetName,
        @Nullable Window parent
    ) {
        int count = (targetOwnerId != null ? runtime.snapshotsByOwner(targetOwnerId) : runtime.allSnapshots()).size();
        MessageBundle msgs = runtime.config().messages();
        Locale loc = player.locale();
        String titleKey = targetName != null ? "ui-menus.admin-minions.title-filtered" : "ui-menus.admin-minions.title";
        String renderedTitle = msgs.raw(loc, titleKey)
            .replace("{count}", String.valueOf(count))
            .replace("{target_name}", targetName != null ? targetName : "");

        MenuSession.Builder sb = MenuSession.builder()
            .contextTag("admin-minions")
            .var("count", count)
            .parsedVar("admin_title", renderedTitle);
        if (targetOwnerId != null) sb.attr(MenuSupport.ADMIN_TARGET_ID, targetOwnerId);
        if (targetName != null) {
            sb.attr(MenuSupport.ADMIN_TARGET_NAME, targetName);
            sb.var("target_name", targetName);
        }
        openDeclarative("admin-minions", parent, player, sb.build());
    }
}
