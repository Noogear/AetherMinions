package com.aether.minions.gui;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.event.MinionPickupEvent;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.gui.menu.MenuAction;
import com.aether.gui.menu.MenuIconSpec;
import com.aether.gui.menu.MenuSession;
import com.aether.gui.menu.MenuSpec;
import com.aether.common.format.NumberFormatUtil;
import com.aether.gui.item.GuiItemSpec;
import com.aether.gui.item.GuiItems;
import com.aether.gui.menu.MenuSpec;
import com.aether.config.paper.MessageBundle;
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
import com.aether.runtime.inventory.InventoryDrops;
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
 * Storage, settings, trusted-users, and feed-food menus extracted from {@link SparrowMenuEngine}.
 */
final class MinionSubMenus {

    private final SparrowMenuEngine engine;
    private final MinionRuntime runtime;

    MinionSubMenus(SparrowMenuEngine engine, MinionRuntime runtime) {
        this.engine = engine;
        this.runtime = runtime;
    }

    void openStorageMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MinionSnapshot initial = actor.snapshot();

        MenuSpec layout = MenuSpec.orFallback(runtime.config().menu("storage"), "storage", "<#47D4FF>工偶存储 ({items}/{max_items})", MenuSupport.DEFAULT_CLICK_THROTTLE_MS, Material.GRAY_STAINED_GLASS_PANE, List.of("#########", "#.......#", "#.......#", "#.......#", "#S#T#E#B#"));
        int pageSize = Math.max(1, layout.countSymbol('.'));
        MutableSignal<MinionSnapshot> signal = Signal.of(initial, (a, b) -> a.revision() == b.revision());
        Signal<List<MinionStorageEntry>> entriesSignal = signal.map(MinionSnapshot::storage);
        Page<MinionStorageEntry> page = Page.of(entriesSignal, pageSize);

        var pane = MenuAction.createPaneBuilder(layout, MenuSupport.SHARED_CACHE, Material.GRAY_STAINED_GLASS_PANE, MenuSupport.DEFAULT_FALLBACK_ROWS);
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
                                        MessageBundle.unparsed("count", String.valueOf(summary.itemsSold())),
                                        MessageBundle.unparsed("money", NumberFormatUtil.formatPattern(summary.netMoney(), runtime.config().main().gameplay().numberFormat())),
                                        MessageBundle.unparsed("tax", String.valueOf(summary.taxPercent()))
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
                        List<ItemStack> leftover = InventoryDrops.giveOrKeepRemainder(player, withdrawn);
                        int leftoverCount = leftover.stream().mapToInt(ItemStack::getAmount).sum();
                        int took = withdrawn.stream().mapToInt(ItemStack::getAmount).sum() - leftoverCount;
                        if (!leftover.isEmpty()) {
                            actor.shard().execute(() -> actor.refundUnplacedItems(leftover));
                            runtime.config().messages().send(player, "storage.player-full");
                        }
                        if (took > 0) {
                            runtime.config().messages().send(player, "storage.took", MessageBundle.unparsed("amount", String.valueOf(took)));
                            runtime.config().sounds().play(player, "storage-took");
                        }
                    }, null);
                });
            })
            .build()));

        MenuSession session = new MenuSession("storage", MenuSupport.snapshotResolvers(runtime, initial), Map.of("actor", actor, "page", page));
        MenuAction.bindStandardNavigation(pane, layout, player, page, engine.menuRegistry, session, java.util.Set.of(), MenuSupport.DEFAULT_CLICK_THROTTLE_MS, MenuSupport.snapshotResolvers(runtime, initial));
        Component title = runtime.config().messages().deserialize(layout.primaryTitle(), MenuSupport.snapshotResolvers(runtime, initial));
        MenuAction.openOrNavigate(parent, player, title, pane.build(), layout, session, engine.menuRegistry, MenuSupport.bindActorSignal(runtime, player, actor, signal));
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


    void openSettingsMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MinionSnapshot initial = actor.snapshot();
        MenuSpec layout = MenuSpec.orFallback(runtime.config().menu("settings"), "settings", "<#47D4FF>工偶设置", MenuSupport.DEFAULT_CLICK_THROTTLE_MS, Material.GRAY_STAINED_GLASS_PANE, List.of("#########", "#.......#", "#.......#", "####B####"));
        MutableSignal<MinionSnapshot> signal = Signal.of(initial, (a, b) -> a.revision() == b.revision());
        var pane = MenuAction.createPaneBuilder(layout, MenuSupport.SHARED_CACHE, Material.GRAY_STAINED_GLASS_PANE, MenuSupport.DEFAULT_FALLBACK_ROWS);

        MenuSession session = new MenuSession("settings", MenuSupport.snapshotResolvers(runtime, initial), Map.of("actor", actor));
        MenuSpec menuSpec = layout;
        java.util.Set<Character> reactiveSymbols = new java.util.HashSet<>();
        for (Map.Entry<Character, MenuIconSpec> entry : layout.icons().entrySet()) {
            char sym = entry.getKey();
            MenuIconSpec rawIcon = entry.getValue();
            if (rawIcon.display() == null || !rawIcon.hasActions()) {
                continue;
            }
            reactiveSymbols.add(sym);
            pane.addIngredient(sym, GuiItems.reactiveButton(
                player,
                rawIcon.display(),
                Material.STONE,
                signal,
                snap -> MenuSupport.snapshotResolvers(runtime, snap),
                rawIcon != null && !rawIcon.actions().isEmpty()
                    ? click -> MenuAction.executeIconActions(rawIcon, click, session, engine.menuRegistry)
                    : null
            ));
        }

        MenuAction.bindStandardNavigation(pane, layout, player, null, engine.menuRegistry, session, reactiveSymbols, MenuSupport.DEFAULT_CLICK_THROTTLE_MS);
        MenuAction.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.primaryTitle()), pane.build(), layout, session, engine.menuRegistry, MenuSupport.bindActorSignal(runtime, player, actor, signal));
    }

    void openManageUsersMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MinionSnapshot initial = actor.snapshot();

        MenuSpec layout = MenuSpec.orFallback(runtime.config().menu("manage-users"), "manage-users", "<#47D4FF>信任成员管理", MenuSupport.DEFAULT_CLICK_THROTTLE_MS, Material.GRAY_STAINED_GLASS_PANE, List.of("#########", "#.......#", "#.......#", "##+<#>#B#"));
        int pageSize = Math.max(1, layout.countSymbol('.'));
        MutableSignal<MinionSnapshot> signal = Signal.of(initial, (a, b) -> a.revision() == b.revision());
        Signal<List<UUID>> trustSignal = signal.map(s -> List.copyOf(s.trustedPlayers()));
        Page<UUID> page = Page.of(trustSignal, pageSize);

        GuiItemSpec template = layout.iconDisplay('.');

        var pane = MenuAction.createPaneBuilder(layout, MenuSupport.SHARED_CACHE, Material.GRAY_STAINED_GLASS_PANE, MenuSupport.DEFAULT_FALLBACK_ROWS);
        pane.addIngredient('.', page, uuid -> {
            OfflinePlayer target = Bukkit.getOfflinePlayer(uuid);
            String name = target.getName() != null ? target.getName() : runtime.config().messages().raw("ui-labels.unknown-player");
            return Element.item(Item.builder()
                .setItemProviderConstant(GuiItems.fromSpec(
                    template,
                    Material.PLAYER_HEAD,
                    GuiItems.mm("<aqua>" + name),
                    List.of(GuiItems.mm("<gray>受信任成员"), GuiItems.mm("<red>点击移除权限")),
                    false,
                    Bukkit.getOfflinePlayer(uuid),
                    MessageBundle.unparsed("target", name),
                    MessageBundle.unparsed("uuid", uuid.toString())
                ))
                .addClickHandler(click -> {
                    if (!actor.snapshot().ownerId().equals(player.getUniqueId()) && !player.hasPermission("aetherminions.admin")) {
                        runtime.config().messages().send(player, "common.no-permission");
                        return;
                    }
                    actor.shard().execute(() -> actor.removeTrusted(player.getUniqueId(), player.getName(), uuid, name));
                    runtime.config().messages().send(player, "trust.removed", MessageBundle.unparsed("target", name));
                    runtime.config().sounds().play(player, "ui-click");
                })
                .build());
        });

        MenuSession session = new MenuSession("manage-users", new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[0], Map.of("actor", actor, "page", page));
        MenuAction.bindStandardNavigation(pane, layout, player, page, engine.menuRegistry, session, java.util.Set.of(), MenuSupport.DEFAULT_CLICK_THROTTLE_MS);
        MenuAction.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.primaryTitle()), pane.build(), layout, session, engine.menuRegistry, MenuSupport.bindActorSignal(runtime, player, actor, signal));
    }


    void openFeedFoodMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MenuSpec layout = MenuSpec.orFallback(runtime.config().menu("feed-food"), "feed-food", "<#47D4FF>投喂食物", MenuSupport.DEFAULT_CLICK_THROTTLE_MS, Material.GRAY_STAINED_GLASS_PANE, List.of("#########", "#.......#", "###C#B###"));
        int slotCount = Math.max(1, layout.countSymbol('.'));
        VirtualInventory feedTray = new VirtualInventory(slotCount);
        feedTray.setAccessRule(ctx -> !ctx.isAdd() || resolveFoodRestore(ctx.addedItem()) > 0);

        var pane = MenuAction.createPaneBuilder(layout, MenuSupport.SHARED_CACHE, Material.GRAY_STAINED_GLASS_PANE, MenuSupport.DEFAULT_FALLBACK_ROWS);
        pane.addIngredient('.', feedTray);
        MenuSession session = new MenuSession("feed-food", new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[0], Map.of("actor", actor, "feedTray", feedTray));
        MenuAction.bindStandardNavigation(pane, layout, player, null, engine.menuRegistry, session, java.util.Set.of(), MenuSupport.DEFAULT_CLICK_THROTTLE_MS);

        var builder = net.momirealms.sparrow.ui.window.NormalWindow.builder()
            .setTitle(runtime.config().messages().deserialize(layout.primaryTitle()))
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
                    InventoryDrops.giveOrDropAtPlayer(player, leftovers);
                }
            });

        if (parent != null) {
            parent.navigate(builder);
        } else {
            builder.open(player);
        }
    }

    int resolveFoodRestore(@Nullable ItemStack item) {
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

}
