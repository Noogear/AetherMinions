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
                                        MessageBundle.unparsed("count", String.valueOf(summary.itemsSold())),
                                        MessageBundle.unparsed("money", MenuSupport.formatMoney(runtime, summary.netMoney())),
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
                        List<ItemStack> leftover = MenuSupport.giveOrKeepRemainder(player, withdrawn);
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

        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, page, btn -> {
            String act = btn.action() == null ? "" : btn.action().trim().toLowerCase(Locale.ROOT);
            return switch (act) {
                case "smelt-all" -> click -> {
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
                                runtime.config().messages().send(player, "storage.smelted", MessageBundle.unparsed("count", String.valueOf(count)));
                                runtime.config().sounds().play(player, "storage-smelted");
                            } else {
                                runtime.config().messages().send(player, "storage.no-smeltable");
                            }
                        }, null);
                    });
                };
                case "sell-all" -> click -> {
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
                                    MessageBundle.unparsed("count", String.valueOf(summary.itemsSold())),
                                    MessageBundle.unparsed("money", MenuSupport.formatMoney(runtime, summary.netMoney())),
                                    MessageBundle.unparsed("tax", String.valueOf(summary.taxPercent()))
                                );
                                runtime.config().sounds().play(player, "storage-sold");
                            } else {
                                runtime.config().messages().send(player, "storage.no-sellable");
                            }
                        }, null);
                    });
                };
                case "drop-all" -> click -> actor.shard().execute(() -> {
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
                case "take-all" -> click -> actor.shard().execute(() -> {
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


    void openSettingsMenu(Player player, UUID minionId, @Nullable Window parent) {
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
                        case "toggle-working" -> actor.shard().execute(() -> {
                            actor.toggleWorking(player.getUniqueId(), player.getName());
                            boolean working = actor.snapshot().settings().working();
                            player.getScheduler().run(runtime.plugin(), t -> {
                                runtime.config().messages().send(player, working ? "setting.working" : "setting.paused");
                                runtime.config().sounds().play(player, "ui-click");
                            }, null);
                        });
                        case "toggle-hologram" -> actor.shard().execute(() -> {
                            actor.toggleHologram(player.getUniqueId(), player.getName());
                            boolean enabled = actor.snapshot().settings().hologramEnabled();
                            player.getScheduler().run(runtime.plugin(), t -> {
                                runtime.config().messages().send(player, enabled ? "setting.hologram-enabled" : "setting.hologram-disabled");
                                runtime.config().sounds().play(player, "ui-click");
                            }, null);
                        });
                        case "toggle-particle" -> actor.shard().execute(() -> {
                            actor.toggleParticle();
                            boolean enabled = actor.snapshot().settings().particleEnabled();
                            player.getScheduler().run(runtime.plugin(), t -> {
                                runtime.config().messages().send(player, enabled ? "setting.particle-enabled" : "setting.particle-disabled");
                                runtime.config().sounds().play(player, "ui-click");
                            }, null);
                        });
                        case "toggle-storage" -> actor.shard().execute(() -> {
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
                                        runtime.config().messages().send(player, "minion.renamed", MessageBundle.unparsed("name", reset));
                                        runtime.config().sounds().play(player, "ui-click");
                                    }, null);
                                });
                                return;
                            }
                            var labels = runtime.config().uiLabels();
                            MenuSupport.openAnvilInput(
                                click.window(),
                                player,
                                runtime,
                                labels.anvilRenameTitle(),
                                actor.snapshot().displayName(),
                                typed -> {
                                    int maxLen = runtime.config().main().gameplay().maxNameLength();
                                    if (typed.length() > maxLen) {
                                        runtime.config().messages().send(player, "minion.name-too-long", MessageBundle.unparsed("max", String.valueOf(maxLen)));
                                        return;
                                    }
                                    actor.shard().execute(() -> actor.rename(player.getUniqueId(), player.getName(), typed));
                                    runtime.config().messages().send(player, "minion.renamed", MessageBundle.unparsed("name", typed));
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

    void openManageUsersMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MinionSnapshot initial = actor.snapshot();

        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "manage-users",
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
            String name = target.getName() != null ? target.getName() : runtime.config().uiLabels().unknownPlayer();
            return Element.item(Item.builder()
                .setItemProviderConstant(runtime.itemFactory().buildBukkit(
                    template,
                    uuid,
                    name,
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

        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, page, btn -> {
            String act = btn.action() == null ? "" : btn.action().trim().toLowerCase(Locale.ROOT);
            if ("add-user".equals(act)) {
                return click -> {
                    var labels = runtime.config().uiLabels();
                    MenuSupport.openAnvilInput(
                        click.window(),
                        player,
                        runtime,
                        labels.anvilTrustTitle(),
                        labels.anvilTrustInitialText(),
                        targetName -> {
                            Player target = Bukkit.getPlayerExact(targetName);
                            if (target == null) {
                                runtime.config().messages().send(player, "common.player-not-found", MessageBundle.unparsed("player", targetName));
                                return;
                            }
                            MinionSnapshot cur = actor.snapshot();
                            if (target.getUniqueId().equals(cur.ownerId()) || cur.trustedPlayers().contains(target.getUniqueId())) {
                                runtime.config().messages().send(player, "trust.already");
                                return;
                            }
                            actor.shard().execute(() -> actor.addTrusted(player.getUniqueId(), player.getName(), target.getUniqueId(), target.getName()));
                            runtime.config().messages().send(player, "trust.added", MessageBundle.unparsed("target", target.getName()));
                            click.window().backOrClose();
                        }
                    );
                };
            }
            return click -> {};
        });

        MenuSupport.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.title()), pane.build(), runtime, actor, signal);
    }


    void openFeedFoodMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "feed-food",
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
            if ("confirm-feed".equalsIgnoreCase(btn.action())) {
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
                        MessageBundle.unparsed("restored", String.valueOf(applied)),
                        MessageBundle.unparsed("hunger", String.valueOf(nextHunger))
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

}
