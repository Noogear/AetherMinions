package com.aether.minions.gui;

import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.appearance.ItemTemplateSpec;
import com.aether.minions.api.appearance.SkinSource;
import com.aether.minions.api.event.MinionPickupEvent;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.config.MenuLayoutSpec;
import com.aether.minions.config.MessageService;
import com.aether.minions.config.SkinsConfig;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import net.kyori.adventure.text.Component;
import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.pane.Element;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.state.MutableSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.window.WindowSession;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * SparrowUI declarative menu orchestrator powering all 12 AetherMinions menus with
 * reactive {@link Signal} bindings, {@link Page#async} IO pagination, {@link VirtualInventory}
 * feeding trays, and {@code AnvilWindow} inputs.
 */
public final class SparrowMenuEngine {

    private static final DateTimeFormatter LOG_TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        .withZone(ZoneId.systemDefault());

    private static final List<String> PRESET_PARTICLES = List.of(
        "HAPPY_VILLAGER", "FLAME", "SOUL_FIRE_FLAME", "HEART", "END_ROD",
        "ENCHANT", "CHERRY_LEAVES", "CLOUD", "WAX_ON", "ELECTRIC_SPARK",
        "TOTEM_OF_UNDYING", "DRAGON_BREATH"
    );

    private final MinionRuntime runtime;
    private final MinionServiceImpl service;
    private volatile @Nullable MenuLayoutSpec cachedMainLayout;
    private volatile @Nullable NormalPane cachedMainPane;

    public SparrowMenuEngine(MinionRuntime runtime, MinionServiceImpl service) {
        this.runtime = runtime;
        this.service = service;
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
                player.getScheduler().run(runtime.plugin(), t -> {
                    runtime.config().messages().send(player, "minion.rotated", MessageService.unparsed("facing", after.facing().name()));
                    runtime.config().sounds().play(player, "minion-rotated");
                }, null);
            });
            case TOGGLE_PAUSE -> actor.shard().execute(() -> {
                actor.toggleWorking(player.getUniqueId(), player.getName());
                boolean working = actor.snapshot().settings().working();
                player.getScheduler().run(runtime.plugin(), t -> {
                    runtime.config().messages().send(player, working ? "setting.working" : "setting.paused");
                    runtime.config().sounds().play(player, "ui-click");
                }, null);
            });
            case QUICK_COLLECT_ALL -> actor.shard().execute(() -> {
                int drainedExp = actor.drainCollectedExp();
                List<ItemStack> items = actor.takeAllStorage();
                player.getScheduler().run(runtime.plugin(), t -> {
                    if (drainedExp > 0) {
                        player.giveExp(drainedExp);
                        runtime.config().messages().send(player, "minion.exp-collected", MessageService.unparsed("exp", String.valueOf(drainedExp)));
                    }
                    if (!items.isEmpty()) {
                        List<ItemStack> leftover = MenuSupport.giveOrKeepRemainder(player, items);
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
                if (job == null || !job.levelConfig(snap.level()).sellAbility()) {
                    runtime.config().messages().send(player, "upgrade.requires-higher");
                    runtime.config().sounds().play(player, "error");
                    return;
                }
                actor.shard().execute(() -> {
                    MinionActor.SellSummary summary = actor.sellAllStorage(player.getUniqueId(), player.getName(), player);
                    player.getScheduler().run(runtime.plugin(), t -> {
                        if (summary.itemsSold() > 0) {
                            runtime.config().messages().send(
                                player,
                                "storage-sold",
                                MessageService.unparsed("count", String.valueOf(summary.itemsSold())),
                                MessageService.unparsed("money", MenuSupport.formatMoney(runtime, summary.netMoney())),
                                MessageService.unparsed("tax", String.valueOf(summary.taxPercent()))
                            );
                            runtime.config().sounds().play(player, "storage-sold");
                        } else {
                            runtime.config().messages().send(player, "storage.no-sellable");
                        }
                    }, null);
                });
            }
            case PICKUP -> handlePickupFromGui(player, actor, null);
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

    public void openMainMenu(Player player) {
        openMainMenu(player, null);
    }

    private void openMainMenu(Player player, @Nullable Window parent) {
        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "main",
            "<#47D4FF>工偶主菜单",
            "#########",
            "#.......#",
            "#.......#",
            "#########"
        );
        NormalPane sharedPane = getOrCompileSharedMainPane(layout);
        MenuSupport.openOrNavigate(
            parent,
            player,
            runtime.config().messages().deserialize(layout.title()),
            sharedPane,
            runtime,
            null,
            null
        );
    }

    /**
     * Compiles a globally shared frozen {@link NormalPane} for {@code main.yml}.
     * Static icons use {@code setItemProviderConstant}, while viewer-dependent icons
     * (such as {@code skin: mirror} or {@code {placeholder}} / {@code %papi%} templates)
     * evaluate dynamically via {@code ctx.player()} so no cross-viewer data ever leaks.
     */
    private NormalPane getOrCompileSharedMainPane(MenuLayoutSpec layout) {
        if (cachedMainLayout == layout && cachedMainPane != null) {
            return cachedMainPane;
        }
        synchronized (this) {
            if (cachedMainLayout == layout && cachedMainPane != null) {
                return cachedMainPane;
            }
            Pane.Builder<NormalPane, ?> pane = Pane.builder(layout.structure());
            if (layout.fillerItem() != null && layout.structure().contains("#") && !layout.buttons().containsKey('#')) {
                pane.addIngredient('#', MenuSupport.resolveFillerItem(layout, runtime, null));
            }
            for (Map.Entry<Character, MenuLayoutSpec.ButtonSpec> entry : layout.buttons().entrySet()) {
                char sym = entry.getKey();
                MenuLayoutSpec.ButtonSpec btn = entry.getValue();
                if (btn.item() == null || !layout.structure().contains(String.valueOf(sym))) {
                    continue;
                }
                String action = btn.action() == null ? "" : btn.action().trim().toLowerCase(Locale.ROOT);
                var itemBuilder = net.momirealms.sparrow.ui.item.Item.builder()
                    .addClickGuard(ItemGuards.throttle(MenuSupport.DEFAULT_CLICK_THROTTLE_MS));
                if (MenuLayoutSpec.isStrictlyStatic(btn.item())) {
                    itemBuilder.setItemProviderConstant(runtime.itemFactory().buildBukkit(btn.item(), null, ""));
                } else {
                    ItemTemplateSpec template = btn.item();
                    itemBuilder.setItemProvider(ctx ->
                        runtime.itemFactory().buildBukkit(template, ctx.player().getUniqueId(), ctx.player().getName())
                    );
                }
                itemBuilder.addClickHandler(click -> {
                    Player viewer = click.player();
                    switch (action) {
                        case "my_minions" -> {
                            runtime.config().sounds().play(viewer, "ui-click");
                            openMyMinionsMenu(viewer, click.window());
                        }
                        case "shop" -> {
                            runtime.config().sounds().play(viewer, "ui-click");
                            openShopMenu(viewer, click.window());
                        }
                        case "logs" -> {
                            runtime.config().sounds().play(viewer, "ui-click");
                            openLogsMenu(viewer, false, click.window());
                        }
                        case "admin_minions" -> {
                            if (!viewer.hasPermission("aetherminions.admin")) {
                                runtime.config().messages().send(viewer, "common.no-permission");
                                runtime.config().sounds().play(viewer, "error");
                                return;
                            }
                            runtime.config().sounds().play(viewer, "ui-click");
                            openAdminMinionsMenu(viewer, click.window());
                        }
                        case "back" -> {
                            runtime.config().sounds().play(viewer, "ui-click");
                            click.window().backOrClose();
                        }
                        case "close" -> {
                            runtime.config().sounds().play(viewer, "ui-click");
                            click.window().close();
                        }
                        default -> runtime.config().sounds().play(viewer, "ui-click");
                    }
                });
                pane.addIngredient(sym, itemBuilder.build());
            }
            NormalPane frozen = pane.setFrozen(true).build();
            this.cachedMainLayout = layout;
            this.cachedMainPane = frozen;
            return frozen;
        }
    }

    public void openMyMinionsMenu(Player player) {
        openMyMinionsMenu(player, null);
    }

    private void openMyMinionsMenu(Player player, @Nullable Window parent) {
        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "my_minions",
            "<#47D4FF>我的工偶",
            "#########",
            "#.......#",
            "#.......#",
            "#.......#",
            "###<#>#B#"
        );
        int pageSize = Math.max(1, MenuSupport.countChar(layout.patternArray(), '.'));
        List<MinionSnapshot> mine = new ArrayList<>(runtime.snapshotsByOwner(player.getUniqueId()));
        mine.sort(Comparator.comparing(MinionSnapshot::jobId).thenComparing(MinionSnapshot::displayName));
        Page<MinionSnapshot> page = Page.of(mine, pageSize);

        ItemTemplateSpec template = layout.templateItem() != null
            ? layout.templateItem()
            : new ItemTemplateSpec(Material.PLAYER_HEAD, 0, null, Map.of(), "<aqua>{name} <gold>Lv.{level}", List.of("<gray>点击管理"), SkinSource.MIRROR);

        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);
        pane.addIngredient('.', page, snap -> Element.item(Item.builder()
            .setItemProviderConstant(runtime.itemFactory().buildBukkit(
                template,
                snap.ownerId(),
                snap.ownerName(),
                MenuSupport.snapshotResolvers(runtime, snap)
            ))
            .addClickHandler(click -> {
                runtime.config().sounds().play(player, "ui-click");
                if (click.clickType().isRightClick()) {
                    click.window().close();
                    runtime.teleportPlayerToMinion(player, snap.id());
                } else {
                    openMinionMenu(player, snap.id(), click.window());
                }
            })
            .build()));

        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, page, btn -> click -> {});
        MenuSupport.openOrNavigate(
            parent,
            player,
            runtime.config().messages().deserialize(
                layout.title(),
                MessageService.unparsed("count", String.valueOf(mine.size()))
            ),
            pane.build(),
            runtime,
            null,
            null
        );
    }

    public void openShopMenu(Player player) {
        openShopMenu(player, null);
    }

    private void openShopMenu(Player player, @Nullable Window parent) {
        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "shop",
            "<#47D4FF>工偶商店",
            "#########",
            "#.......#",
            "#.......#",
            "###<#>#B#"
        );
        int pageSize = Math.max(1, MenuSupport.countChar(layout.patternArray(), '.'));
        List<JobSpec> jobs = runtime.config().jobs().values().stream()
            .filter(JobSpec::showOnShop)
            .toList();
        Page<JobSpec> page = Page.of(jobs, pageSize);

        ItemTemplateSpec template = layout.templateItem() != null
            ? layout.templateItem()
            : new ItemTemplateSpec(Material.PLAYER_HEAD, 0, null, Map.of(), "<#47D4FF>{job_name}", List.of("<gray>价格: <gold>{price}", "<yellow>点击购买"), SkinSource.MIRROR);

        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);
        pane.addIngredient('.', page, job -> {
            ItemTemplateSpec displayTemplate = template;
            if (job.placeItemOverride() != null) {
                displayTemplate = new ItemTemplateSpec(
                    job.placeItemOverride().material(),
                    job.placeItemOverride().customModelData(),
                    job.placeItemOverride().leatherColorRgb(),
                    template.enchantments(),
                    template.displayName(),
                    template.lore(),
                    job.placeItemOverride().skullSkin() != null ? job.placeItemOverride().skullSkin() : template.skullSkin()
                );
            }
            return Element.item(Item.builder()
                .setItemProviderConstant(runtime.itemFactory().buildBukkit(
                    displayTemplate,
                    player.getUniqueId(),
                    player.getName(),
                    MessageService.unparsed("job_id", job.id()),
                    MessageService.unparsed("job_name", job.translatedName()),
                    MessageService.unparsed("price", MenuSupport.formatMoney(runtime, job.shopPrice())),
                    MessageService.unparsed("max_level", String.valueOf(job.maxLevel())),
                    MessageService.unparsed("model_type", job.modelType().name())
                ))
            .addClickHandler(click -> {
                if (!job.showOnShop()) {
                    runtime.config().messages().send(player, "shop.disabled");
                    return;
                }
                double price = job.shopPrice();
                if (price > 0.0 && (!runtime.economy().isAvailable() || !runtime.economy().withdraw(player, price))) {
                    runtime.config().messages().send(player, "shop.no-money", MessageService.unparsed("price", MenuSupport.formatMoney(runtime, price)));
                    runtime.config().sounds().play(player, "error");
                    return;
                }
                ItemStack minionItem = service.createMinionItem(job.id(), 1, -1);
                if (minionItem != null) {
                    MenuSupport.giveOrDropAtPlayer(player, List.of(minionItem));
                }
                runtime.config().messages().send(
                    player,
                    "shop-purchased",
                    MessageService.unparsed("job", job.translatedName()),
                    MessageService.unparsed("price", MenuSupport.formatMoney(runtime, price))
                );
                runtime.config().sounds().play(player, "purchased");
            })
            .build());
        });

        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, page, btn -> click -> {});
        MenuSupport.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.title()), pane.build(), runtime, null, null);
    }

    public void openMinionMenu(Player player, UUID minionId) {
        openMinionMenu(player, minionId, null);
    }

    private void openMinionMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) {
            runtime.config().messages().send(player, "minion.not-found");
            return;
        }
        MinionSnapshot initial = actor.snapshot();
        if (!canAccessMinion(player, initial)) {
            runtime.config().messages().send(player, "minion.protection-denied");
            runtime.config().sounds().play(player, "error");
            return;
        }

        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "minion",
            "<#47D4FF>工偶控制面板 - {name}",
            "#########",
            "#.......#",
            "#.......#",
            "####I####"
        );
        MutableSignal<MinionSnapshot> signal = Signal.of(initial, (a, b) -> a.revision() == b.revision());
        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);

        for (Map.Entry<Character, MenuLayoutSpec.ButtonSpec> entry : layout.buttons().entrySet()) {
            char sym = entry.getKey();
            MenuLayoutSpec.ButtonSpec btn = entry.getValue();
            String action = btn.action() == null ? "" : btn.action().trim().toLowerCase(Locale.ROOT);
            if ("back".equals(action) || "close".equals(action) || btn.item() == null) {
                continue;
            }
            if (!btn.isVisibleFor(player, initial.jobId(), actor.strategy().id())) {
                if (layout.fillerItem() != null) {
                    ItemStack filler = runtime.itemFactory().buildBukkit(layout.fillerItem(), player.getUniqueId(), player.getName());
                    pane.addIngredient(sym, net.momirealms.sparrow.ui.item.Item.simple(filler));
                }
                continue;
            }
            ItemBuilder itemBuilder = MenuSupport.reactiveButton(
                runtime,
                player,
                btn.item(),
                signal,
                snap -> MenuSupport.snapshotResolvers(runtime, snap),
                click -> {
                    if (btn.clickSound() != null) {
                        runtime.config().sounds().play(player, btn.clickSound());
                    }
                    handleMinionMainAction(player, actor, btn.action() == null ? "" : btn.action().trim(), click);
                }
            );
            pane.addIngredient(sym, itemBuilder);
        }

        MenuSupport.bindStandardNavigation(
            pane,
            layout,
            runtime,
            player,
            null,
            btn -> null,
            MenuSupport.snapshotResolvers(runtime, initial)
        );
        Component title = runtime.config().messages().deserialize(layout.title(), MenuSupport.snapshotResolvers(runtime, initial));
        MenuSupport.openOrNavigate(parent, player, title, pane.build(), runtime, actor, signal);
    }


    private static String expandCustomCommand(String raw, Player player, MinionSnapshot snap) {
        return raw.trim()
            .replace("{player}", player.getName())
            .replace("{minion}", snap.displayName())
            .replace("{job}", snap.jobId())
            .replace("{level}", String.valueOf(snap.level()));
    }

    private void handleMinionMainAction(Player player, MinionActor actor, String action, net.momirealms.sparrow.ui.item.click.ItemClick click) {
        MinionSnapshot snap = actor.snapshot();
        switch (action) {
            case "open_storage" -> {
                runtime.config().sounds().play(player, "ui-click");
                openStorageMenu(player, actor.id(), click.window());
            }
            case "open_settings" -> {
                runtime.config().sounds().play(player, "ui-click");
                openSettingsMenu(player, actor.id(), click.window());
            }
            case "open_users" -> {
                runtime.config().sounds().play(player, "ui-click");
                openManageUsersMenu(player, actor.id(), click.window());
            }
            case "open_skins" -> {
                runtime.config().sounds().play(player, "ui-click");
                openSkinsMenu(player, actor.id(), click.window());
            }
            case "open_particles" -> {
                runtime.config().sounds().play(player, "ui-click");
                openParticlesMenu(player, actor.id(), click.window());
            }
            case "open_feed_food" -> {
                runtime.config().sounds().play(player, "ui-click");
                openFeedFoodMenu(player, actor.id(), click.window());
            }
            case "feed_money" -> {
                JobSpec job = runtime.config().job(snap.jobId());
                if (job == null) return;
                if (snap.hunger() >= snap.maxHunger()) {
                    runtime.config().messages().send(player, "feed.not-hungry");
                    runtime.config().sounds().play(player, "error");
                    return;
                }
                double price = job.feedMoneyPrice();
                if (price > 0.0 && (!runtime.economy().isAvailable() || !runtime.economy().withdraw(player, price))) {
                    runtime.config().messages().send(player, "feed.no-money", MessageService.unparsed("price", MenuSupport.formatMoney(runtime, price)));
                    runtime.config().sounds().play(player, "error");
                    return;
                }
                actor.shard().execute(() -> actor.updateHunger(snap.maxHunger(), true, player.getUniqueId()));
                runtime.config().messages().send(player, "feed.money", MessageService.unparsed("price", MenuSupport.formatMoney(runtime, price)));
                runtime.config().sounds().play(player, "minion-fed");
            }
            case "upgrade" -> actor.shard().execute(() -> {
                MinionActor.UpgradeResult res = actor.upgrade(player);
                player.getScheduler().run(runtime.plugin(), t -> {
                    if (res.success()) {
                        runtime.config().messages().send(player, "upgrade.upgraded", MessageService.unparsed("level", String.valueOf(res.newLevel())));
                        runtime.config().sounds().play(player, "minion-upgraded");
                    } else {
                        runtime.config().messages().send(player, res.messageKey(), MessageService.unparsed("price", MenuSupport.formatMoney(runtime, res.paid())));
                        runtime.config().sounds().play(player, "error");
                    }
                }, null);
            });
            case "rotate" -> actor.shard().execute(() -> {
                actor.rotateClockwise(player.getUniqueId(), player.getName());
                MinionSnapshot after = actor.snapshot();
                player.getScheduler().run(runtime.plugin(), t -> {
                    runtime.config().messages().send(player, "minion.rotated", MessageService.unparsed("facing", after.facing().name()));
                    runtime.config().sounds().play(player, "minion-rotated");
                }, null);
            });
            case "collect_exp" -> actor.shard().execute(() -> {
                int drained = actor.drainCollectedExp();
                player.getScheduler().run(runtime.plugin(), t -> {
                    if (drained <= 0) {
                        runtime.config().messages().send(player, "minion.exp-empty");
                        runtime.config().sounds().play(player, "error");
                    } else {
                        player.giveExp(drained);
                        runtime.config().messages().send(player, "minion.exp-collected", MessageService.unparsed("exp", String.valueOf(drained)));
                        runtime.config().sounds().play(player, "exp-collected");
                    }
                }, null);
            });
            case "link_chest" -> {
                if (click.clickType().isShiftClick()) {
                    if (snap.linkedChest() == null) {
                        runtime.config().messages().send(player, "chest.not-linked");
                        runtime.config().sounds().play(player, "error");
                        return;
                    }
                    actor.shard().execute(() -> actor.linkChest(player.getUniqueId(), player.getName(), null));
                    runtime.config().messages().send(player, "chest.unlinked");
                    runtime.config().sounds().play(player, "chest-unlinked");
                    return;
                }
                runtime.startChestLink(player.getUniqueId(), actor.id());
                click.window().close();
                runtime.config().messages().send(player, "chest.linking-prompt");
                runtime.config().sounds().play(player, "ui-click");
            }
            case "equip_tool", "unequip_tool" -> handleManageToolClick(player, actor, click);
            case "open_upgrades" -> {
                runtime.config().sounds().play(player, "ui-click");
                openUpgradesMenu(player, actor.id(), click.window());
            }
            case "pickup" -> handlePickupFromGui(player, actor, click.window());
            case "teleport" -> {
                click.window().close();
                runtime.teleportPlayerToMinion(player, actor.id());
            }
            default -> {
                if (action.startsWith("player_cmd:")) {
                    String cmd = expandCustomCommand(action.substring("player_cmd:".length()), player, snap);
                    if (!cmd.isEmpty()) {
                        player.getScheduler().run(runtime.plugin(), t -> player.performCommand(cmd), null);
                    }
                } else if (action.startsWith("console_cmd:")) {
                    String cmd = expandCustomCommand(action.substring("console_cmd:".length()), player, snap);
                    if (!cmd.isEmpty()) {
                        Bukkit.getGlobalRegionScheduler().execute(runtime.plugin(),
                            () -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd));
                    }
                } else {
                    runtime.config().sounds().play(player, "ui-click");
                }
            }
        }
    }



    public void openUpgradesMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) {
            runtime.config().messages().send(player, "minion.not-found");
            return;
        }
        MinionSnapshot initial = actor.snapshot();
        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "upgrades",
            "<#47D4FF>插件槽管理 - {name}",
            "#########",
            "##1#2#3##",
            "###B#Q###"
        );
        MutableSignal<MinionSnapshot> signal = Signal.of(initial, (a, b) -> a.revision() == b.revision());
        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);

        for (Map.Entry<Character, MenuLayoutSpec.ButtonSpec> entry : layout.buttons().entrySet()) {
            char sym = entry.getKey();
            MenuLayoutSpec.ButtonSpec btn = entry.getValue();
            String action = btn.action() == null ? "" : btn.action().trim().toLowerCase(Locale.ROOT);
            if ("back".equals(action) || "close".equals(action) || (!action.startsWith("upgrade_slot_") && !action.startsWith("install_upgrade_") && !action.startsWith("remove_upgrade_"))) {
                continue;
            }
            int slotIndex = Integer.parseInt(action.substring(action.lastIndexOf('_') + 1));
            ItemBuilder itemBuilder = MenuSupport.reactiveButton(
                runtime,
                player,
                btn.item(),
                signal,
                snap -> MenuSupport.snapshotResolvers(runtime, snap),
                click -> handleUpgradeSlotClick(player, actor, slotIndex, click)
            );
            pane.addIngredient(sym, itemBuilder);
        }

        MenuSupport.bindStandardNavigation(
            pane,
            layout,
            runtime,
            player,
            null,
            btn -> null,
            MenuSupport.snapshotResolvers(runtime, initial)
        );
        Component title = runtime.config().messages().deserialize(layout.title(), MenuSupport.snapshotResolvers(runtime, initial));
        MenuSupport.openOrNavigate(parent, player, title, pane.build(), runtime, actor, signal);
    }

    private void handleUpgradeSlotClick(
        Player player,
        MinionActor actor,
        int slotIndex,
        net.momirealms.sparrow.ui.item.click.ItemClick click
    ) {
        MinionSnapshot snap = actor.snapshot();
        int unlocked = com.aether.minions.job.UpgradeModuleService.unlockedSlotCount(snap.level());
        if (slotIndex >= unlocked) {
            runtime.config().messages().send(player, "upgrade.slot-locked");
            runtime.config().sounds().play(player, "error");
            return;
        }
        if (click.clickType().isRightClick()) {
            actor.shard().execute(() -> {
                var removed = actor.removeUpgrade(player.getUniqueId(), player.getName(), slotIndex);
                player.getScheduler().run(runtime.plugin(), t -> {
                    if (removed == null) {
                        runtime.config().sounds().play(player, "error");
                        return;
                    }
                    if (!removed.isTimed() && !removed.isExpired(System.currentTimeMillis())) {
                        ItemStack back = com.aether.minions.job.ToolSupport.deserializeTool(removed.itemBytes());
                        if (back != null && !back.getType().isAir()) {
                            MenuSupport.giveOrDropAtPlayer(player, List.of(back));
                        }
                    }
                    runtime.config().messages().send(player, "upgrade.unequipped",
                        MessageService.unparsed("slot", String.valueOf(slotIndex + 1)));
                    runtime.config().sounds().play(player, "ui-click");
                }, null);
            });
            return;
        }
        ItemStack inHand = player.getInventory().getItemInMainHand();
        var spec = com.aether.minions.job.UpgradeModuleService.resolveFromItem(inHand);
        if (spec == null) {
            runtime.config().messages().send(player, "upgrade.invalid");
            runtime.config().sounds().play(player, "error");
            return;
        }
        ItemStack single = inHand.clone();
        single.setAmount(1);
        byte[] bytes = com.aether.minions.job.ToolSupport.serializeTool(single);
        if (inHand.getAmount() <= 1) {
            player.getInventory().setItemInMainHand(null);
        } else {
            ItemStack rem = inHand.clone();
            rem.setAmount(inHand.getAmount() - 1);
            player.getInventory().setItemInMainHand(rem);
        }
        long expireAt = spec.isTimed() ? System.currentTimeMillis() + spec.durationMillis() : 0L;
        var entry = new com.aether.minions.api.model.MinionUpgradeEntry(slotIndex, spec.id(), bytes != null ? bytes : new byte[0], expireAt);
        actor.shard().execute(() -> {
            var prev = actor.installUpgrade(player.getUniqueId(), player.getName(), entry);
            player.getScheduler().run(runtime.plugin(), t -> {
                if (prev != null && !prev.isTimed() && !prev.isExpired(System.currentTimeMillis())) {
                    ItemStack back = com.aether.minions.job.ToolSupport.deserializeTool(prev.itemBytes());
                    if (back != null && !back.getType().isAir()) {
                        MenuSupport.giveOrDropAtPlayer(player, List.of(back));
                    }
                }
                runtime.config().messages().send(player, "upgrade.equipped",
                    MessageService.unparsed("module", spec.displayName()),
                    MessageService.unparsed("slot", String.valueOf(slotIndex + 1)));
                runtime.config().sounds().play(player, "minion-upgraded");
            }, null);
        });
    }

    private void handleManageToolClick(
        Player player,
        MinionActor actor,
        net.momirealms.sparrow.ui.item.click.ItemClick click
    ) {
        MinionSnapshot snap = actor.snapshot();
        if (!runtime.config().main().gameplay().tools().enabled()
            || !com.aether.minions.job.ToolSupport.supportsTool(actor.strategy().id())) {
            runtime.config().messages().send(player, "tool.unsupported");
            runtime.config().sounds().play(player, "error");
            return;
        }
        boolean isRight = click.clickType().isRightClick();
        if (isRight) {
            actor.shard().execute(() -> {
                ItemStack prev = actor.unequipCustomTool(player.getUniqueId(), player.getName());
                player.getScheduler().run(runtime.plugin(), t -> {
                    if (prev != null && !prev.getType().isAir()) {
                        MenuSupport.giveOrDropAtPlayer(player, List.of(prev));
                        runtime.config().messages().send(player, "tool.unequipped");
                        runtime.config().sounds().play(player, "ui-click");
                    } else {
                        runtime.config().sounds().play(player, "error");
                    }
                }, null);
            });
            return;
        }
        ItemStack inHand = player.getInventory().getItemInMainHand();
        if (!com.aether.minions.job.ToolSupport.isValidToolForJob(actor.strategy().id(), inHand)) {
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
            player.getScheduler().run(runtime.plugin(), t -> {
                if (prev != null && !prev.getType().isAir()) {
                    MenuSupport.giveOrDropAtPlayer(player, List.of(prev));
                }
                runtime.config().messages().send(player, "tool.equipped",
                    MessageService.unparsed("tool", toEquip.getType().name()));
                runtime.config().sounds().play(player, "minion-upgraded");
            }, null);
        });
    }

    private void handlePickupFromGui(Player player, MinionActor actor, @Nullable Window window) {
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
            snap.jobId(),
            snap.level(),
            itemHunger,
            itemStats,
            snap.exp(),
            snap.displayName(),
            snap.skinId(),
            snap.ownerId(),
            snap.ownerName()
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
            player.getScheduler().run(runtime.plugin(), t -> {
                MenuSupport.giveOrDropAtPlayer(player, returned);
                runtime.config().messages().send(player, "minion.picked-up");
                runtime.config().sounds().play(player, "minion-picked-up");
            }, null);
            if (!storedItems.isEmpty()) {
                Location dropLoc = snap.position().toCenterLocation();
                if (dropLoc != null && dropLoc.getWorld() != null) {
                    World world = dropLoc.getWorld();
                    Bukkit.getRegionScheduler().execute(runtime.plugin(), dropLoc, () -> {
                        for (ItemStack s : storedItems) {
                            world.dropItemNaturally(dropLoc, s);
                        }
                    });
                }
            }
        });
    }

    private void openStorageMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MinionSnapshot initial = actor.snapshot();

        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "storage",
            "<#47D4FF>工偶存储 ({items}/{max_items})",
            "#########",
            "#.......#",
            "#.......#",
            "#.......#",
            "#S#T#E#B#"
        );
        int pageSize = Math.max(1, MenuSupport.countChar(layout.patternArray(), '.'));
        MutableSignal<MinionSnapshot> signal = Signal.of(initial, (a, b) -> a.revision() == b.revision());
        Signal<List<MinionStorageEntry>> entriesSignal = signal.map(MinionSnapshot::storage);
        Page<MinionStorageEntry> page = Page.of(entriesSignal, pageSize);

        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);
        pane.addIngredient('.', page, entry -> Element.item(Item.builder()
            .setItemProviderConstant(renderStorageEntryItem(entry))
            .addClickHandler(click -> {
                var type = click.clickType();
                if (type.isShiftClick() && type.isLeftClick()) {
                    MinionSnapshot cur = actor.snapshot();
                    JobSpec job = runtime.config().job(cur.jobId());
                    if (job != null && job.levelConfig(cur.level()).sellAbility()) {
                        actor.shard().execute(() -> {
                            MinionActor.SellSummary summary = actor.sellSingleEntry(entry.entryId(), player.getUniqueId(), player.getName(), player);
                            player.getScheduler().run(runtime.plugin(), t -> {
                                if (summary.itemsSold() > 0) {
                                    runtime.config().messages().send(
                                        player,
                                        "storage-sold",
                                        MessageService.unparsed("count", String.valueOf(summary.itemsSold())),
                                        MessageService.unparsed("money", MenuSupport.formatMoney(runtime, summary.netMoney())),
                                        MessageService.unparsed("tax", String.valueOf(summary.taxPercent()))
                                    );
                                    runtime.config().sounds().play(player, "storage-sold");
                                } else {
                                    runtime.config().messages().send(player, "storage.no-sellable");
                                    runtime.config().sounds().play(player, "error");
                                }
                            }, null);
                        });
                        return;
                    }
                }
                int wanted;
                if (type.isShiftClick()) {
                    wanted = entry.amount();
                } else if (type.isRightClick()) {
                    wanted = Math.min(entry.amount(), Math.max(1, entry.prototype().getMaxStackSize()));
                } else {
                    wanted = 1;
                }
                actor.shard().execute(() -> {
                    List<ItemStack> withdrawn = actor.takeStorageEntry(entry.entryId(), wanted);
                    if (withdrawn.isEmpty()) {
                        player.getScheduler().run(runtime.plugin(), t -> runtime.config().messages().send(player, "storage.empty"), null);
                        return;
                    }
                    player.getScheduler().run(runtime.plugin(), t -> {
                        List<ItemStack> leftover = MenuSupport.giveOrKeepRemainder(player, withdrawn);
                        int leftoverCount = leftover.stream().mapToInt(ItemStack::getAmount).sum();
                        int took = withdrawn.stream().mapToInt(ItemStack::getAmount).sum() - leftoverCount;
                        if (!leftover.isEmpty()) {
                            actor.shard().execute(() -> actor.refundUnplacedItems(leftover));
                            runtime.config().messages().send(player, "storage.player-full");
                        }
                        if (took > 0) {
                            runtime.config().messages().send(player, "storage.took", MessageService.unparsed("amount", String.valueOf(took)));
                            runtime.config().sounds().play(player, "storage-took");
                        }
                    }, null);
                });
            })
            .build()));

        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, page, btn -> {
            String act = btn.action() == null ? "" : btn.action().trim().toLowerCase(Locale.ROOT);
            return switch (act) {
                case "smelt_all" -> click -> {
                    MinionSnapshot cur = actor.snapshot();
                    JobSpec job = runtime.config().job(cur.jobId());
                    if (job == null || !job.levelConfig(cur.level()).smeltAbility()) {
                        runtime.config().messages().send(player, "upgrade.requires-higher");
                        runtime.config().sounds().play(player, "error");
                        return;
                    }
                    actor.shard().execute(() -> {
                        int count = actor.smeltStorage();
                        player.getScheduler().run(runtime.plugin(), t -> {
                            if (count > 0) {
                                runtime.config().messages().send(player, "storage.smelted", MessageService.unparsed("count", String.valueOf(count)));
                                runtime.config().sounds().play(player, "storage-smelted");
                            } else {
                                runtime.config().messages().send(player, "storage.no-smeltable");
                            }
                        }, null);
                    });
                };
                case "sell_all" -> click -> {
                    MinionSnapshot cur = actor.snapshot();
                    JobSpec job = runtime.config().job(cur.jobId());
                    if (job == null || !job.levelConfig(cur.level()).sellAbility()) {
                        runtime.config().messages().send(player, "upgrade.requires-higher");
                        runtime.config().sounds().play(player, "error");
                        return;
                    }
                    actor.shard().execute(() -> {
                        MinionActor.SellSummary summary = actor.sellAllStorage(player.getUniqueId(), player.getName(), player);
                        player.getScheduler().run(runtime.plugin(), t -> {
                            if (summary.itemsSold() > 0) {
                                runtime.config().messages().send(
                                    player,
                                    "storage-sold",
                                    MessageService.unparsed("count", String.valueOf(summary.itemsSold())),
                                    MessageService.unparsed("money", MenuSupport.formatMoney(runtime, summary.netMoney())),
                                    MessageService.unparsed("tax", String.valueOf(summary.taxPercent()))
                                );
                                runtime.config().sounds().play(player, "storage-sold");
                            } else {
                                runtime.config().messages().send(player, "storage.no-sellable");
                            }
                        }, null);
                    });
                };
                case "drop_all" -> click -> actor.shard().execute(() -> {
                    int dropped = actor.dropAllStorage(player.getUniqueId(), player.getName());
                    player.getScheduler().run(runtime.plugin(), t -> {
                        if (dropped > 0) {
                            runtime.config().messages().send(player, "storage.dropped");
                            runtime.config().sounds().play(player, "minion-picked-up");
                        } else {
                            runtime.config().messages().send(player, "storage.empty");
                        }
                    }, null);
                });
                case "take_all" -> click -> actor.shard().execute(() -> {
                    List<ItemStack> all = actor.takeAllStorage();
                    if (all.isEmpty()) {
                        player.getScheduler().run(runtime.plugin(), t -> runtime.config().messages().send(player, "storage.empty"), null);
                        return;
                    }
                    player.getScheduler().run(runtime.plugin(), t -> {
                        List<ItemStack> leftover = MenuSupport.giveOrKeepRemainder(player, all);
                        if (!leftover.isEmpty()) {
                            actor.shard().execute(() -> actor.refundUnplacedItems(leftover));
                            runtime.config().messages().send(player, "storage.player-full");
                        } else {
                            runtime.config().messages().send(player, "storage.took-all");
                        }
                        runtime.config().sounds().play(player, "storage-took");
                    }, null);
                });
                default -> click -> {};
            };
        }, MenuSupport.snapshotResolvers(runtime, initial));

        Component title = runtime.config().messages().deserialize(layout.title(), MenuSupport.snapshotResolvers(runtime, initial));
        MenuSupport.openOrNavigate(parent, player, title, pane.build(), runtime, actor, signal);
    }

    private ItemStack renderStorageEntryItem(MinionStorageEntry entry) {
        ItemStack icon = entry.prototype().clone();
        icon.setAmount(Math.min(64, Math.max(1, entry.amount())));
        ItemMeta meta = icon.getItemMeta();
        if (meta != null) {
            List<Component> lore = meta.hasLore() && meta.lore() != null ? new ArrayList<>(meta.lore()) : new ArrayList<>();
            lore.add(Component.empty());
            lore.add(runtime.config().messages().deserialize("<gray>库存总数量: <yellow>" + entry.amount()));
            lore.add(runtime.config().messages().deserialize("<green>左键 <gray>» 取出 1 个 <gray>| <yellow>右键 <gray>» 取出 1 组"));
            lore.add(runtime.config().messages().deserialize("<aqua>Shift+右键 <gray>» 全部取出 <gray>| <gold>Shift+左键 <gray>» 快速出售"));
            meta.lore(lore);
            icon.setItemMeta(meta);
        }
        return icon;
    }

    private void openSettingsMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MinionSnapshot initial = actor.snapshot();
        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "settings",
            "<#47D4FF>工偶设置",
            "#########",
            "#.......#",
            "#.......#",
            "####B####"
        );
        MutableSignal<MinionSnapshot> signal = Signal.of(initial, (a, b) -> a.revision() == b.revision());
        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);

        for (Map.Entry<Character, MenuLayoutSpec.ButtonSpec> entry : layout.buttons().entrySet()) {
            char sym = entry.getKey();
            MenuLayoutSpec.ButtonSpec btn = entry.getValue();
            String act = btn.action() == null ? "" : btn.action().trim().toLowerCase(Locale.ROOT);
            if ("back".equals(act) || "close".equals(act) || btn.item() == null) {
                continue;
            }
            pane.addIngredient(sym, MenuSupport.reactiveButton(
                runtime,
                player,
                btn.item(),
                signal,
                snap -> MenuSupport.snapshotResolvers(runtime, snap),
                click -> {
                    switch (act) {
                        case "toggle_working" -> actor.shard().execute(() -> {
                            actor.toggleWorking(player.getUniqueId(), player.getName());
                            boolean working = actor.snapshot().settings().working();
                            player.getScheduler().run(runtime.plugin(), t -> {
                                runtime.config().messages().send(player, working ? "setting.working" : "setting.paused");
                                runtime.config().sounds().play(player, "ui-click");
                            }, null);
                        });
                        case "toggle_hologram" -> actor.shard().execute(() -> {
                            actor.toggleHologram(player.getUniqueId(), player.getName());
                            boolean enabled = actor.snapshot().settings().hologramEnabled();
                            player.getScheduler().run(runtime.plugin(), t -> {
                                runtime.config().messages().send(player, enabled ? "setting.hologram-enabled" : "setting.hologram-disabled");
                                runtime.config().sounds().play(player, "ui-click");
                            }, null);
                        });
                        case "toggle_particle" -> actor.shard().execute(() -> {
                            actor.toggleParticle();
                            boolean enabled = actor.snapshot().settings().particleEnabled();
                            player.getScheduler().run(runtime.plugin(), t -> {
                                runtime.config().messages().send(player, enabled ? "setting.particle-enabled" : "setting.particle-disabled");
                                runtime.config().sounds().play(player, "ui-click");
                            }, null);
                        });
                        case "toggle_storage" -> actor.shard().execute(() -> {
                            actor.toggleStorage();
                            boolean enabled = actor.snapshot().settings().storageEnabled();
                            player.getScheduler().run(runtime.plugin(), t -> {
                                runtime.config().messages().send(player, enabled ? "setting.storage-enabled" : "setting.storage-disabled");
                                runtime.config().sounds().play(player, "ui-click");
                            }, null);
                        });
                        case "rename" -> {
                            if (click.clickType().isRightClick()) {
                                actor.shard().execute(() -> {
                                    actor.resetName(player.getUniqueId(), player.getName());
                                    String reset = actor.snapshot().displayName();
                                    player.getScheduler().run(runtime.plugin(), t -> {
                                        runtime.config().messages().send(player, "minion.renamed", MessageService.unparsed("name", reset));
                                        runtime.config().sounds().play(player, "ui-click");
                                    }, null);
                                });
                                return;
                            }
                            var labels = runtime.config().messages().labels();
                            MenuSupport.openAnvilInput(
                                click.window(),
                                player,
                                runtime,
                                labels.anvilRenameTitle(),
                                actor.snapshot().displayName(),
                                typed -> {
                                    int maxLen = runtime.config().main().gameplay().maxNameLength();
                                    if (typed.length() > maxLen) {
                                        runtime.config().messages().send(player, "minion.name-too-long", MessageService.unparsed("max", String.valueOf(maxLen)));
                                        return;
                                    }
                                    actor.shard().execute(() -> actor.rename(player.getUniqueId(), player.getName(), typed));
                                    runtime.config().messages().send(player, "minion.renamed", MessageService.unparsed("name", typed));
                                    click.window().backOrClose();
                                }
                            );
                        }
                        default -> runtime.config().sounds().play(player, "ui-click");
                    }
                }
            ));
        }

        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, null, btn -> null);
        MenuSupport.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.title()), pane.build(), runtime, actor, signal);
    }

    private void openManageUsersMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MinionSnapshot initial = actor.snapshot();

        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "manage_users",
            "<#47D4FF>信任成员管理",
            "#########",
            "#.......#",
            "#.......#",
            "##+<#>#B#"
        );
        int pageSize = Math.max(1, MenuSupport.countChar(layout.patternArray(), '.'));
        MutableSignal<MinionSnapshot> signal = Signal.of(initial, (a, b) -> a.revision() == b.revision());
        Signal<List<UUID>> trustSignal = signal.map(s -> List.copyOf(s.trustedPlayers()));
        Page<UUID> page = Page.of(trustSignal, pageSize);

        ItemTemplateSpec template = layout.templateItem() != null
            ? layout.templateItem()
            : new ItemTemplateSpec(Material.PLAYER_HEAD, 0, null, Map.of(), "<aqua>{target}", List.of("<gray>受信任成员", "<red>点击移除权限"), SkinSource.MIRROR);

        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);
        pane.addIngredient('.', page, uuid -> {
            OfflinePlayer target = Bukkit.getOfflinePlayer(uuid);
            String name = target.getName() != null ? target.getName() : runtime.config().messages().labels().unknownPlayer();
            return Element.item(Item.builder()
                .setItemProviderConstant(runtime.itemFactory().buildBukkit(
                    template,
                    uuid,
                    name,
                    MessageService.unparsed("target", name),
                    MessageService.unparsed("uuid", uuid.toString())
                ))
                .addClickHandler(click -> {
                    if (!actor.snapshot().ownerId().equals(player.getUniqueId()) && !player.hasPermission("aetherminions.admin")) {
                        runtime.config().messages().send(player, "common.no-permission");
                        return;
                    }
                    actor.shard().execute(() -> actor.removeTrusted(player.getUniqueId(), player.getName(), uuid, name));
                    runtime.config().messages().send(player, "trust.removed", MessageService.unparsed("target", name));
                    runtime.config().sounds().play(player, "ui-click");
                })
                .build());
        });

        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, page, btn -> {
            String act = btn.action() == null ? "" : btn.action().trim().toLowerCase(Locale.ROOT);
            if ("add_user".equals(act)) {
                return click -> {
                    var labels = runtime.config().messages().labels();
                    MenuSupport.openAnvilInput(
                        click.window(),
                        player,
                        runtime,
                        labels.anvilTrustTitle(),
                        labels.anvilTrustInitialText(),
                        targetName -> {
                            Player target = Bukkit.getPlayerExact(targetName);
                            if (target == null) {
                                runtime.config().messages().send(player, "common.player-not-found", MessageService.unparsed("player", targetName));
                                return;
                            }
                            MinionSnapshot cur = actor.snapshot();
                            if (target.getUniqueId().equals(cur.ownerId()) || cur.trustedPlayers().contains(target.getUniqueId())) {
                                runtime.config().messages().send(player, "trust.already");
                                return;
                            }
                            actor.shard().execute(() -> actor.addTrusted(player.getUniqueId(), player.getName(), target.getUniqueId(), target.getName()));
                            runtime.config().messages().send(player, "trust.added", MessageService.unparsed("target", target.getName()));
                            click.window().backOrClose();
                        }
                    );
                };
            }
            return click -> {};
        });

        MenuSupport.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.title()), pane.build(), runtime, actor, signal);
    }

    private void openSkinsMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "skins",
            "<#47D4FF>皮肤外观商店",
            "#########",
            "#.......#",
            "#.......#",
            "##R<#>#B#"
        );
        int pageSize = Math.max(1, MenuSupport.countChar(layout.patternArray(), '.'));
        List<Map.Entry<String, SkinsConfig.SkinEntry>> skins = List.copyOf(runtime.config().skinEntries().entrySet());
        Page<Map.Entry<String, SkinsConfig.SkinEntry>> page = Page.of(skins, pageSize);

        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);
        pane.addIngredient('.', page, entry -> {
            String skinId = entry.getKey();
            SkinsConfig.SkinEntry skin = entry.getValue();
            boolean unlocked = runtime.limits().hasPermission(player, skin.permission());
            ItemTemplateSpec icon = skin.icon() != null
                ? skin.icon()
                : new ItemTemplateSpec(Material.ARMOR_STAND, 0, null, Map.of(), skin.displayName(), List.of("<gray>模型: " + skin.modelType().name()), skin.playerSkin() != null ? SkinSource.parse(skin.playerSkin()) : null);
            return Element.item(Item.builder()
                .setItemProviderConstant(runtime.itemFactory().buildBukkit(
                    icon,
                    player.getUniqueId(),
                    player.getName(),
                    MessageService.unparsed("skin", skin.displayName()),
                    MessageService.unparsed("status", unlocked ? "已解锁" : "未解锁")
                ))
                .addClickHandler(click -> {
                    if (!unlocked) {
                        runtime.config().messages().send(player, "setting.skin-invalid");
                        runtime.config().sounds().play(player, "error");
                        return;
                    }
                    actor.shard().execute(() -> actor.applySkin(player.getUniqueId(), player.getName(), skinId));
                    runtime.config().messages().send(player, "setting.skin-changed", MessageService.unparsed("skin", skin.displayName()));
                    runtime.config().sounds().play(player, "ui-click");
                })
                .build());
        });

        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, page, btn -> {
            if ("reset_skin".equalsIgnoreCase(btn.action())) {
                return click -> {
                    actor.shard().execute(() -> actor.applySkin(player.getUniqueId(), player.getName(), null));
                    runtime.config().messages().send(player, "setting.skin-changed", MessageService.unparsed("skin", "默认"));
                    runtime.config().sounds().play(player, "ui-click");
                };
            }
            return click -> {};
        });
        MenuSupport.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.title()), pane.build(), runtime, null, null);
    }

    private void openParticlesMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "particles",
            "<#47D4FF>粒子特效选择",
            "#########",
            "#.......#",
            "#.......#",
            "####B####"
        );
        int pageSize = Math.max(1, MenuSupport.countChar(layout.patternArray(), '.'));
        Page<String> page = Page.of(PRESET_PARTICLES, pageSize);

        ItemTemplateSpec template = layout.templateItem() != null
            ? layout.templateItem()
            : new ItemTemplateSpec(Material.BLAZE_POWDER, 0, null, Map.of(), "<aqua>{particle}", List.of("<gray>点击切换为该工作粒子特效"), null);

        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);
        pane.addIngredient('.', page, particleName -> Element.item(Item.builder()
            .setItemProviderConstant(runtime.itemFactory().buildBukkit(
                template,
                player.getUniqueId(),
                player.getName(),
                MessageService.unparsed("particle", particleName)
            ))
            .addClickHandler(click -> {
                actor.shard().execute(() -> actor.setParticle(particleName));
                runtime.config().messages().send(player, "setting.particle-changed", MessageService.unparsed("particle", particleName));
                runtime.config().sounds().play(player, "ui-click");
            })
            .build()));

        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, page, btn -> click -> {});
        MenuSupport.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.title()), pane.build(), runtime, null, null);
    }

    private void openFeedFoodMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "feed_food",
            "<#47D4FF>投喂食物",
            "#########",
            "#.......#",
            "###C#B###"
        );
        int slotCount = Math.max(1, MenuSupport.countChar(layout.patternArray(), '.'));
        VirtualInventory feedTray = new VirtualInventory(slotCount);
        feedTray.setAccessRule(ctx -> !ctx.isAdd() || resolveFoodRestore(ctx.addedItem()) > 0);

        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);
        pane.addIngredient('.', feedTray);
        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, null, btn -> {
            if ("confirm_feed".equalsIgnoreCase(btn.action())) {
                return click -> {
                    MinionSnapshot snap = actor.snapshot();
                    int missing = Math.max(0, snap.maxHunger() - snap.hunger());
                    if (missing <= 0) {
                        runtime.config().messages().send(player, "feed.not-hungry");
                        runtime.config().sounds().play(player, "error");
                        return;
                    }
                    int totalGained = 0;
                    ItemStack[] contents = feedTray.snapshot();
                    for (int i = 0; i < contents.length && totalGained < missing; i++) {
                        ItemStack stack = contents[i];
                        if (stack == null || stack.getType() == Material.AIR) continue;
                        int perItem = resolveFoodRestore(stack);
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
                        return;
                    }
                    int applied = Math.min(missing, totalGained);
                    int nextHunger = Math.min(snap.maxHunger(), snap.hunger() + applied);
                    actor.shard().execute(() -> actor.updateHunger(nextHunger, false, player.getUniqueId()));
                    runtime.config().messages().send(
                        player,
                        "fed-food",
                        MessageService.unparsed("restored", String.valueOf(applied)),
                        MessageService.unparsed("hunger", String.valueOf(nextHunger))
                    );
                    runtime.config().sounds().play(player, "minion-fed");
                };
            }
            return click -> {};
        });

        var builder = net.momirealms.sparrow.ui.window.NormalWindow.builder()
            .setTitle(runtime.config().messages().deserialize(layout.title()))
            .setUpperPane(pane.build())
            .setSessionKind(WindowSession.Kind.TREE)
            .addCloseHandler((w, reason) -> {
                List<ItemStack> leftovers = new ArrayList<>();
                for (ItemStack s : feedTray.snapshot()) {
                    if (s != null && !s.getType().isAir() && s.getAmount() > 0) {
                        leftovers.add(s.clone());
                    }
                }
                feedTray.clear();
                if (!leftovers.isEmpty()) {
                    MenuSupport.giveOrDropAtPlayer(player, leftovers);
                }
            });

        if (parent != null) {
            parent.navigate(builder);
        } else {
            builder.open(player);
        }
    }

    private int resolveFoodRestore(@Nullable ItemStack item) {
        if (item == null || item.getType() == Material.AIR) {
            return 0;
        }
        for (MainConfig.FeedFoodSpec spec : runtime.config().main().feedFoods().values()) {
            if (spec.resolveMaterial() == item.getType()) {
                return spec.hungerRestore();
            }
        }
        return item.getType().isEdible() ? 8 : 0;
    }

    public void openLogsMenu(Player player, boolean allServer) {
        openLogsMenu(player, allServer, null);
    }

    private void openLogsMenu(Player player, boolean allServer, @Nullable Window parent) {
        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "logs",
            "<#47D4FF>工偶操作审计日志",
            "#########",
            "#.......#",
            "#.......#",
            "#.......#",
            "###<#>#B#"
        );
        int pageSize = Math.max(1, MenuSupport.countChar(layout.patternArray(), '.'));
        Page<MinionLogEntry> page = Page.async(
            runtime.ioExecutor(),
            pageIndex -> allServer
                ? runtime.storage().queryAllLogs(pageIndex, pageSize).join()
                : runtime.storage().queryLogsByOwner(player.getUniqueId(), pageIndex, pageSize).join(),
            () -> allServer
                ? runtime.storage().countAllLogs().join()
                : runtime.storage().countLogsByOwner(player.getUniqueId()).join()
        );

        ItemTemplateSpec template = layout.templateItem() != null
            ? layout.templateItem()
            : new ItemTemplateSpec(Material.PAPER, 0, null, Map.of(), "<aqua>{type} <gray>- {actor}", List.of("<gray>详情: <white>{detail}", "<gray>时间: <dark_gray>{time}"), null);

        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);
        pane.addIngredient('.', page, log -> Element.item(Item.simple(runtime.itemFactory().buildBukkit(
            template,
            log.actorId(),
            log.actorName(),
            MessageService.unparsed("type", log.logType().name()),
            MessageService.unparsed("actor", log.actorName()),
            MessageService.unparsed("detail", log.detail() != null ? log.detail() : "-"),
            MessageService.unparsed("time", LOG_TIME_FORMAT.format(Instant.ofEpochMilli(log.timestampMs())))
        ))));

        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, page, btn -> click -> {});
        MenuSupport.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.title()), pane.build(), runtime, null, null);
    }

    public void openAdminMinionsMenu(Player player) {
        openFilteredAdminMenu(player, null, null, null);
    }

    private void openAdminMinionsMenu(Player player, @Nullable Window parent) {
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
        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "admin_minions",
            "<red>管理员 - 全服工偶总览 ({count})",
            "#########",
            "#.......#",
            "#.......#",
            "#.......#",
            "###<#>#B#"
        );
        int pageSize = Math.max(1, MenuSupport.countChar(layout.patternArray(), '.'));
        List<MinionSnapshot> all = new ArrayList<>(
            targetOwnerId != null ? runtime.snapshotsByOwner(targetOwnerId) : runtime.allSnapshots()
        );
        all.sort(Comparator.comparing(MinionSnapshot::ownerName).thenComparing(MinionSnapshot::jobId));
        Page<MinionSnapshot> page = Page.of(all, pageSize);

        ItemTemplateSpec template = layout.templateItem() != null
            ? layout.templateItem()
            : new ItemTemplateSpec(Material.PLAYER_HEAD, 0, null, Map.of(), "<gold>{name} <gray>[<aqua>{owner}<gray>]", List.of("<gray>坐标: {world} {x},{y},{z}", "<yellow>左键传送 | 右键管理"), SkinSource.MIRROR);

        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);
        pane.addIngredient('.', page, snap -> Element.item(Item.builder()
            .setItemProviderConstant(runtime.itemFactory().buildBukkit(
                template,
                snap.ownerId(),
                snap.ownerName(),
                MenuSupport.snapshotResolvers(runtime, snap)
            ))
            .addClickHandler(click -> {
                runtime.config().sounds().play(player, "ui-click");
                if (click.clickType().isRightClick()) {
                    openMinionMenu(player, snap.id(), click.window());
                } else {
                    click.window().close();
                    runtime.teleportPlayerToMinion(player, snap.id());
                }
            })
            .build()));

        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, page, btn -> click -> {});
        String titleTemplate = targetName != null
            ? "<red>管理员 - " + targetName + " 的工偶 ({count})"
            : layout.title();
        MenuSupport.openOrNavigate(
            parent,
            player,
            runtime.config().messages().deserialize(titleTemplate, MessageService.unparsed("count", String.valueOf(all.size()))),
            pane.build(),
            runtime,
            null,
            null
        );
    }
}
