package com.aether.minions.gui;

import com.aether.minions.actor.MinionActor;
import com.aether.common.format.NumberFormatUtil;
import com.aether.gui.item.GuiItemSpec;
import com.aether.gui.item.GuiItems;
import com.aether.gui.menu.MenuSpec;
import com.aether.hook.skin.SkinSource;
import com.aether.minions.api.event.MinionPickupEvent;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.gui.dialog.GuiPrompts;
import com.aether.gui.menu.MenuAction;
import com.aether.runtime.inventory.InventoryDrops;
import com.aether.gui.menu.MenuIconSpec;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuSession;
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

    static final List<String> PRESET_PARTICLES = List.of(
        "HAPPY_VILLAGER", "FLAME", "SOUL_FIRE_FLAME", "HEART", "END_ROD",
        "ENCHANT", "CHERRY_LEAVES", "CLOUD", "WAX_ON", "ELECTRIC_SPARK",
        "TOTEM_OF_UNDYING", "DRAGON_BREATH"
    );

    private final MinionRuntime runtime;
    final MinionServiceImpl service;
    private final MinionSubMenus subMenus;
    final MenuRegistry menuRegistry = new MenuRegistry();
    private volatile @Nullable MenuSpec cachedMainLayout;
    private volatile @Nullable NormalPane cachedMainPane;

    public SparrowMenuEngine(MinionRuntime runtime, MinionServiceImpl service) {
        this.runtime = runtime;
        this.service = service;
        this.subMenus = new MinionSubMenus(this, runtime);
        registerBuiltInMenus();
    }

    private void registerBuiltInMenus() {
        menuRegistry.registerAction("page:prev", (click, session) -> {
            Page<?> page = session.attribute("page");
            if (page != null) page.advance(-1);
        });
        menuRegistry.registerAction("page:next", (click, session) -> {
            Page<?> page = session.attribute("page");
            if (page != null) page.advance(1);
        });

        menuRegistry.registerAction("open:my-minions", (click, session) -> openMyMinionsMenu(click.player(), click.window()));
        menuRegistry.registerAction("open:shop", (click, session) -> openShopMenu(click.player(), click.window()));
        menuRegistry.registerAction("open:logs", (click, session) -> openLogsMenu(click.player(), false, click.window()));
        menuRegistry.registerAction("open:admin-minions", (click, session) -> {
            Player viewer = click.player();
            if (!viewer.hasPermission("aetherminions.admin")) {
                runtime.config().messages().send(viewer, "common.no-permission");
                runtime.config().sounds().play(viewer, "error");
                return;
            }
            openAdminMinionsMenu(viewer, click.window());
        });

        menuRegistry.registerAction("open:storage", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor != null) openStorageMenu(click.player(), actor.id(), click.window());
        });
        menuRegistry.registerAction("open:settings", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor != null) openSettingsMenu(click.player(), actor.id(), click.window());
        });
        menuRegistry.registerAction("open:manage-users", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor != null) openManageUsersMenu(click.player(), actor.id(), click.window());
        });
        menuRegistry.registerAction("open:skins", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor != null) openSkinsMenu(click.player(), actor.id(), click.window());
        });
        menuRegistry.registerAction("open:particles", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor != null) openParticlesMenu(click.player(), actor.id(), click.window());
        });
        menuRegistry.registerAction("open:feed-food", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor != null) openFeedFoodMenu(click.player(), actor.id(), click.window());
        });
        menuRegistry.registerAction("open:upgrades", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor != null) openUpgradesMenu(click.player(), actor.id(), click.window());
        });

        menuRegistry.registerAction("info", (click, session) -> {});
        menuRegistry.registerAction("feed-money", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            MinionSnapshot snap = actor.snapshot();
            JobSpec job = runtime.config().job(snap.jobId());
            if (job == null) return;
            if (snap.hunger() >= snap.maxHunger()) {
                runtime.config().messages().send(player, "feed.not-hungry");
                runtime.config().sounds().play(player, "error");
                return;
            }
            double price = job.feedMoneyPrice();
            if (price > 0.0 && (!runtime.economy().isAvailable() || !runtime.economy().withdraw(player, price))) {
                runtime.config().messages().send(player, "feed.no-money", MessageBundle.unparsed("price", NumberFormatUtil.formatPattern(price, runtime.config().main().gameplay().numberFormat())));
                runtime.config().sounds().play(player, "error");
                return;
            }
            actor.shard().execute(() -> actor.updateHunger(snap.maxHunger(), true, player.getUniqueId()));
            runtime.config().messages().send(player, "feed.money", MessageBundle.unparsed("price", NumberFormatUtil.formatPattern(price, runtime.config().main().gameplay().numberFormat())));
            runtime.config().sounds().play(player, "minion-fed");
        });
        menuRegistry.registerAction("upgrade", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            actor.shard().execute(() -> {
                MinionActor.UpgradeResult res = actor.upgrade(player);
                player.getScheduler().run(runtime.plugin(), t -> {
                    if (res.success()) {
                        runtime.config().messages().send(player, "upgrade.upgraded", MessageBundle.unparsed("level", String.valueOf(res.newLevel())));
                        runtime.config().sounds().play(player, "minion-upgraded");
                    } else {
                        runtime.config().messages().send(player, res.messageKey(), MessageBundle.unparsed("price", NumberFormatUtil.formatPattern(res.paid(), runtime.config().main().gameplay().numberFormat())));
                        runtime.config().sounds().play(player, "error");
                    }
                }, null);
            });
        });
        menuRegistry.registerAction("rotate", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            actor.shard().execute(() -> {
                actor.rotateClockwise(player.getUniqueId(), player.getName());
                MinionSnapshot after = actor.snapshot();
                player.getScheduler().run(runtime.plugin(), t -> {
                    runtime.config().messages().send(player, "minion.rotated", MessageBundle.unparsed("facing", after.facing().name()));
                    runtime.config().sounds().play(player, "minion-rotated");
                }, null);
            });
        });
        menuRegistry.registerAction("collect-exp", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            actor.shard().execute(() -> {
                int drained = actor.drainCollectedExp();
                player.getScheduler().run(runtime.plugin(), t -> {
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
        });
        menuRegistry.registerAction("link-chest", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            MinionSnapshot snap = actor.snapshot();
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
        });
        menuRegistry.registerAction("equip-tool", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor != null) handleManageToolClick(click.player(), actor, click);
        });
        menuRegistry.registerAction("unequip-tool", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor != null) handleManageToolClick(click.player(), actor, click);
        });
        menuRegistry.registerAction("pickup", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor != null) handlePickupFromGui(click.player(), actor, click.window());
        });
        menuRegistry.registerAction("teleport", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            click.window().close();
            runtime.teleportPlayerToMinion(click.player(), actor.id());
        });

        for (int idx = 0; idx < 3; idx++) {
            final int slotIndex = idx;
            menuRegistry.registerAction("install-upgrade-" + idx, (click, session) -> {
                MinionActor actor = session.attribute("actor");
                if (actor != null) handleUpgradeSlotClick(click.player(), actor, slotIndex, click);
            });
            menuRegistry.registerAction("remove-upgrade-" + idx, (click, session) -> {
                MinionActor actor = session.attribute("actor");
                if (actor != null) handleUpgradeSlotClick(click.player(), actor, slotIndex, click);
            });
        }

        menuRegistry.registerAction("toggle-working", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            actor.shard().execute(() -> {
                actor.toggleWorking(player.getUniqueId(), player.getName());
                boolean working = actor.snapshot().settings().working();
                player.getScheduler().run(runtime.plugin(), t -> runtime.config().messages().send(player, working ? "setting.working" : "setting.paused"), null);
            });
        });
        menuRegistry.registerAction("toggle-hologram", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            actor.shard().execute(() -> {
                actor.toggleHologram(player.getUniqueId(), player.getName());
                boolean enabled = actor.snapshot().settings().hologramEnabled();
                player.getScheduler().run(runtime.plugin(), t -> runtime.config().messages().send(player, enabled ? "setting.hologram-enabled" : "setting.hologram-disabled"), null);
            });
        });
        menuRegistry.registerAction("toggle-particle", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            actor.shard().execute(() -> {
                actor.toggleParticle();
                boolean enabled = actor.snapshot().settings().particleEnabled();
                player.getScheduler().run(runtime.plugin(), t -> runtime.config().messages().send(player, enabled ? "setting.particle-enabled" : "setting.particle-disabled"), null);
            });
        });
        menuRegistry.registerAction("toggle-storage", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            actor.shard().execute(() -> {
                actor.toggleStorage();
                boolean enabled = actor.snapshot().settings().storageEnabled();
                player.getScheduler().run(runtime.plugin(), t -> runtime.config().messages().send(player, enabled ? "setting.storage-enabled" : "setting.storage-disabled"), null);
            });
        });
        menuRegistry.registerAction("rename", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            var msgs = runtime.config().messages();
            GuiPrompts.openAnvilInput(
                click.window(),
                player,
                msgs.deserialize(msgs.raw("ui-labels.anvil-rename-title")),
                actor.snapshot().displayName(),
                msgs.deserialize("<green><bold>确认提交"),
                List.of(msgs.deserialize("<gray>点击上方输出栏确认输入内容")),
                () -> runtime.config().sounds().play(player, "ui-click"),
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
        });
        menuRegistry.registerAction("reset-name", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            actor.shard().execute(() -> {
                actor.resetName(player.getUniqueId(), player.getName());
                String reset = actor.snapshot().displayName();
                player.getScheduler().run(runtime.plugin(), t -> runtime.config().messages().send(player, "minion.renamed", MessageBundle.unparsed("name", reset)), null);
            });
        });

        menuRegistry.registerAction("smelt-all", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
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
        });
        menuRegistry.registerAction("sell-all", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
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
                            MessageBundle.unparsed("money", NumberFormatUtil.formatPattern(summary.netMoney(), runtime.config().main().gameplay().numberFormat())),
                            MessageBundle.unparsed("tax", String.valueOf(summary.taxPercent()))
                        );
                        runtime.config().sounds().play(player, "storage-sold");
                    } else {
                        runtime.config().messages().send(player, "storage.no-sellable");
                    }
                }, null);
            });
        });
        menuRegistry.registerAction("drop-all", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            actor.shard().execute(() -> {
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
        });
        menuRegistry.registerAction("take-all", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            actor.shard().execute(() -> {
                List<ItemStack> all = actor.takeAllStorage();
                if (all.isEmpty()) {
                    player.getScheduler().run(runtime.plugin(), t -> runtime.config().messages().send(player, "storage.empty"), null);
                    return;
                }
                player.getScheduler().run(runtime.plugin(), t -> {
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
        });
        menuRegistry.registerAction("add-user", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            var msgs = runtime.config().messages();
            GuiPrompts.openAnvilInput(
                click.window(),
                player,
                msgs.deserialize(msgs.raw("ui-labels.anvil-trust-title")),
                msgs.raw("ui-labels.anvil-trust-initial-text"),
                msgs.deserialize("<green><bold>确认提交"),
                List.of(msgs.deserialize("<gray>点击上方输出栏确认输入内容")),
                () -> runtime.config().sounds().play(player, "ui-click"),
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
        });
        menuRegistry.registerAction("confirm-feed", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            net.momirealms.sparrow.ui.inventory.VirtualInventory feedTray = session.attribute("feedTray");
            if (actor == null || feedTray == null) return;
            Player player = click.player();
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
        });
        menuRegistry.registerAction("reset-skin", (click, session) -> {
            MinionActor actor = session.attribute("actor");
            if (actor == null) return;
            Player player = click.player();
            actor.shard().execute(() -> actor.applySkin(player.getUniqueId(), player.getName(), null));
            runtime.config().messages().send(player, "setting.skin-changed", MessageBundle.unparsed("skin", "默认"));
        });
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
                    runtime.config().messages().send(player, "minion.rotated", MessageBundle.unparsed("facing", after.facing().name()));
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
                                MessageBundle.unparsed("count", String.valueOf(summary.itemsSold())),
                                MessageBundle.unparsed("money", NumberFormatUtil.formatPattern(summary.netMoney(), runtime.config().main().gameplay().numberFormat())),
                                MessageBundle.unparsed("tax", String.valueOf(summary.taxPercent()))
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
        MenuSpec layout = MenuSpec.orFallback(runtime.config().menu("main"), "main", "<#47D4FF>工偶主菜单", MenuSupport.DEFAULT_CLICK_THROTTLE_MS, Material.GRAY_STAINED_GLASS_PANE, List.of("#########", "#.......#", "#.......#", "#########"));
        NormalPane sharedPane = getOrCompileSharedMainPane(layout);
        MenuAction.openOrNavigate(
            parent,
            player,
            runtime.config().messages().deserialize(layout.primaryTitle()),
            sharedPane,
            layout,
            MenuSession.EMPTY,
            menuRegistry,
            null
        );
    }

    /**
     * Compiles a globally shared frozen {@link NormalPane} for {@code main.yml}.
     * Static icons use {@code setItemProviderConstant}, while viewer-dependent icons
     * (such as {@code skin: mirror} or {@code {placeholder}} / {@code %papi%} templates)
     * evaluate dynamically via {@code ctx.player()} so no cross-viewer data ever leaks.
     */
    private NormalPane getOrCompileSharedMainPane(MenuSpec layout) {
        if (cachedMainLayout == layout && cachedMainPane != null) {
            return cachedMainPane;
        }
        synchronized (this) {
            if (cachedMainLayout == layout && cachedMainPane != null) {
                return cachedMainPane;
            }
            var struct = MenuSupport.SHARED_CACHE.structure(layout.sanitizedLayout(MenuSupport.DEFAULT_FALLBACK_ROWS));
            Pane.Builder<NormalPane, ?> pane = Pane.builder(struct);
            MenuIconSpec hashIcon = layout.icon('#');
            if (struct.contains("#") && (hashIcon == null || !hashIcon.hasActions())) {
                pane.addIngredient('#', MenuAction.resolveFillerItem(layout, Material.GRAY_STAINED_GLASS_PANE));
            }
            for (Map.Entry<Character, MenuIconSpec> entry : layout.icons().entrySet()) {
                char sym = entry.getKey();
                MenuIconSpec rawIcon = entry.getValue();
                if (rawIcon.display() == null || !rawIcon.hasActions() || !struct.contains(String.valueOf(sym))) {
                    continue;
                }
                GuiItemSpec display = rawIcon.display();
                var itemBuilder = net.momirealms.sparrow.ui.item.Item.builder()
                    .addClickGuard(ItemGuards.throttle(layout.clickThrottleMs(MenuSupport.DEFAULT_CLICK_THROTTLE_MS)));
                if (MenuIconSpec.isDisplayStatic(display)) {
                    itemBuilder.setItemProviderConstant(GuiItems.fromSpec(display, Material.STONE, null, List.of(), false, null));
                } else {
                    itemBuilder.setItemProvider(ctx ->
                        GuiItems.fromSpec(display, Material.STONE, null, List.of(), false, ctx.player())
                    );
                }
                itemBuilder.addClickHandler(click -> MenuAction.executeIconActions(rawIcon, click, MenuSession.EMPTY, menuRegistry));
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
        MenuSpec layout = MenuSpec.orFallback(runtime.config().menu("my-minions"), "my-minions", "<#47D4FF>我的工偶", MenuSupport.DEFAULT_CLICK_THROTTLE_MS, Material.GRAY_STAINED_GLASS_PANE, List.of("#########", "#.......#", "#.......#", "#.......#", "###<#>#B#"));
        int pageSize = Math.max(1, layout.countSymbol('.'));
        List<MinionSnapshot> mine = new ArrayList<>(runtime.snapshotsByOwner(player.getUniqueId()));
        mine.sort(Comparator.comparing(MinionSnapshot::jobId).thenComparing(MinionSnapshot::displayName));
        Page<MinionSnapshot> page = Page.of(mine, pageSize);

        GuiItemSpec template = layout.iconDisplay('.');

        var pane = MenuAction.createPaneBuilder(layout, MenuSupport.SHARED_CACHE, Material.GRAY_STAINED_GLASS_PANE, MenuSupport.DEFAULT_FALLBACK_ROWS);
        pane.addIngredient('.', page, snap -> Element.item(Item.builder()
            .setItemProviderConstant(GuiItems.fromSpec(
                template,
                Material.PLAYER_HEAD,
                GuiItems.mm("<aqua>" + snap.displayName() + " <gold>Lv." + snap.level()),
                List.of(GuiItems.mm("<gray>点击管理")),
                false,
                Bukkit.getOfflinePlayer(snap.ownerId()),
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

        MenuSession session = new MenuSession("my-minions", new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[]{MessageBundle.unparsed("count", String.valueOf(mine.size()))}, Map.of("page", page));
        MenuAction.bindStandardNavigation(pane, layout, player, page, menuRegistry, session, java.util.Set.of(), MenuSupport.DEFAULT_CLICK_THROTTLE_MS);
        MenuAction.openOrNavigate(
            parent,
            player,
            runtime.config().messages().deserialize(
                layout.primaryTitle(),
                MessageBundle.unparsed("count", String.valueOf(mine.size()))
            ),
            pane.build(),
            layout,
            session,
            menuRegistry,
            null
        );
    }

    public void openShopMenu(Player player) {
        openShopMenu(player, null);
    }

    private void openShopMenu(Player player, @Nullable Window parent) {
        MenuSpec layout = MenuSpec.orFallback(runtime.config().menu("shop"), "shop", "<#47D4FF>工偶商店", MenuSupport.DEFAULT_CLICK_THROTTLE_MS, Material.GRAY_STAINED_GLASS_PANE, List.of("#########", "#.......#", "#.......#", "###<#>#B#"));
        int pageSize = Math.max(1, layout.countSymbol('.'));
        List<JobSpec> jobs = runtime.config().jobs().values().stream()
            .filter(JobSpec::showOnShop)
            .toList();
        Page<JobSpec> page = Page.of(jobs, pageSize);

        GuiItemSpec template = layout.iconDisplay('.');

        var pane = MenuAction.createPaneBuilder(layout, MenuSupport.SHARED_CACHE, Material.GRAY_STAINED_GLASS_PANE, MenuSupport.DEFAULT_FALLBACK_ROWS);
        pane.addIngredient('.', page, job -> {
            String overrideMat = job.placeItemOverride() != null ? job.placeItemOverride().material() : null;
            return Element.item(Item.builder()
                .setItemProviderConstant(GuiItems.fromSpecWithFallbackIcon(
                    template,
                    overrideMat,
                    Material.PLAYER_HEAD,
                    GuiItems.mm("<#47D4FF>" + job.translatedName()),
                    List.of(GuiItems.mm("<gray>价格: <gold>" + NumberFormatUtil.formatPattern(job.shopPrice(), runtime.config().main().gameplay().numberFormat())), GuiItems.mm("<yellow>点击购买")),
                    false,
                    player,
                    MessageBundle.unparsed("job_id", job.id()),
                    MessageBundle.unparsed("job_name", job.translatedName()),
                    MessageBundle.unparsed("price", NumberFormatUtil.formatPattern(job.shopPrice(), runtime.config().main().gameplay().numberFormat())),
                    MessageBundle.unparsed("max_level", String.valueOf(job.maxLevel())),
                    MessageBundle.unparsed("model_type", job.modelType().name())
                ))
            .addClickHandler(click -> {
                if (!job.showOnShop()) {
                    runtime.config().messages().send(player, "shop.disabled");
                    return;
                }
                double price = job.shopPrice();
                if (price > 0.0 && (!runtime.economy().isAvailable() || !runtime.economy().withdraw(player, price))) {
                    runtime.config().messages().send(player, "shop.no-money", MessageBundle.unparsed("price", NumberFormatUtil.formatPattern(price, runtime.config().main().gameplay().numberFormat())));
                    runtime.config().sounds().play(player, "error");
                    return;
                }
                ItemStack minionItem = service.createMinionItem(job.id(), 1, -1);
                if (minionItem != null) {
                    InventoryDrops.giveOrDropAtPlayer(player, List.of(minionItem));
                }
                runtime.config().messages().send(
                    player,
                    "shop-purchased",
                    MessageBundle.unparsed("job", job.translatedName()),
                    MessageBundle.unparsed("price", NumberFormatUtil.formatPattern(price, runtime.config().main().gameplay().numberFormat()))
                );
                runtime.config().sounds().play(player, "purchased");
            })
            .build());
        });

        MenuSession session = new MenuSession("shop", new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[0], Map.of("page", page));
        MenuAction.bindStandardNavigation(pane, layout, player, page, menuRegistry, session, java.util.Set.of(), MenuSupport.DEFAULT_CLICK_THROTTLE_MS);
        MenuAction.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.primaryTitle()), pane.build(), layout, session, menuRegistry, null);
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
        MinionSnapshot initial = actor.snapshot();
        if (!canAccessMinion(player, initial)) {
            runtime.config().messages().send(player, "minion.protection-denied");
            runtime.config().sounds().play(player, "error");
            return;
        }

        MenuSpec layout = MenuSpec.orFallback(runtime.config().menu("minion"), "minion", "<#47D4FF>工偶控制面板 - {name}", MenuSupport.DEFAULT_CLICK_THROTTLE_MS, Material.GRAY_STAINED_GLASS_PANE, List.of("#########", "#.......#", "#.......#", "####I####"));
        MutableSignal<MinionSnapshot> signal = Signal.of(initial, (a, b) -> a.revision() == b.revision());
        var pane = MenuAction.createPaneBuilder(layout, MenuSupport.SHARED_CACHE, Material.GRAY_STAINED_GLASS_PANE, MenuSupport.DEFAULT_FALLBACK_ROWS);

        MenuSession session = new MenuSession("minion", MenuSupport.snapshotResolvers(runtime, initial), Map.of("actor", actor));
        java.util.Set<Character> reactiveSymbols = new java.util.HashSet<>();
        for (Map.Entry<Character, MenuIconSpec> entry : layout.icons().entrySet()) {
            char sym = entry.getKey();
            MenuIconSpec rawIcon = entry.getValue();
            if (sym == 'B' || sym == 'Q' || rawIcon.display() == null || !rawIcon.hasActions()) {
                continue;
            }
            if (!rawIcon.isVisibleFor(player, initial.jobId(), actor.strategy().id())) {
                pane.addIngredient(sym, MenuAction.resolveFillerItem(layout, Material.GRAY_STAINED_GLASS_PANE));
                reactiveSymbols.add(sym);
                continue;
            }
            reactiveSymbols.add(sym);
            ItemBuilder itemBuilder = GuiItems.reactiveButton(
                player,
                rawIcon.display(),
                Material.STONE,
                signal,
                snap -> MenuSupport.snapshotResolvers(runtime, snap),
                click -> MenuAction.executeIconActions(rawIcon, click, session, menuRegistry)
            );
            pane.addIngredient(sym, itemBuilder);
        }

        MenuAction.bindStandardNavigation(pane, layout, player, null, menuRegistry, session, reactiveSymbols, MenuSupport.DEFAULT_CLICK_THROTTLE_MS, MenuSupport.snapshotResolvers(runtime, initial));
        Component title = runtime.config().messages().deserialize(layout.primaryTitle(), MenuSupport.snapshotResolvers(runtime, initial));
        MenuAction.openOrNavigate(parent, player, title, pane.build(), layout, session, menuRegistry, MenuSupport.bindActorSignal(runtime, player, actor, signal));
    }

    public void openUpgradesMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) {
            runtime.config().messages().send(player, "minion.not-found");
            return;
        }
        MinionSnapshot initial = actor.snapshot();
        MenuSpec layout = MenuSpec.orFallback(runtime.config().menu("upgrades"), "upgrades", "<#47D4FF>插件槽管理 - {name}", MenuSupport.DEFAULT_CLICK_THROTTLE_MS, Material.GRAY_STAINED_GLASS_PANE, List.of("#########", "##1#2#3##", "###B#Q###"));
        MutableSignal<MinionSnapshot> signal = Signal.of(initial, (a, b) -> a.revision() == b.revision());
        var pane = MenuAction.createPaneBuilder(layout, MenuSupport.SHARED_CACHE, Material.GRAY_STAINED_GLASS_PANE, MenuSupport.DEFAULT_FALLBACK_ROWS);

        MenuSession session = new MenuSession("upgrades", MenuSupport.snapshotResolvers(runtime, initial), Map.of("actor", actor));
        java.util.Set<Character> reactiveSymbols = new java.util.HashSet<>();
        for (Map.Entry<Character, MenuIconSpec> entry : layout.icons().entrySet()) {
            char sym = entry.getKey();
            MenuIconSpec rawIcon = entry.getValue();
            if (sym == 'B' || sym == 'Q' || rawIcon.display() == null || !rawIcon.hasActions()) {
                continue;
            }
            reactiveSymbols.add(sym);
            ItemBuilder itemBuilder = GuiItems.reactiveButton(
                player,
                rawIcon.display(),
                Material.STONE,
                signal,
                snap -> MenuSupport.snapshotResolvers(runtime, snap),
                click -> MenuAction.executeIconActions(rawIcon, click, session, menuRegistry)
            );
            pane.addIngredient(sym, itemBuilder);
        }

        MenuAction.bindStandardNavigation(pane, layout, player, null, menuRegistry, session, reactiveSymbols, MenuSupport.DEFAULT_CLICK_THROTTLE_MS, MenuSupport.snapshotResolvers(runtime, initial));
        Component title = runtime.config().messages().deserialize(layout.primaryTitle(), MenuSupport.snapshotResolvers(runtime, initial));
        MenuAction.openOrNavigate(parent, player, title, pane.build(), layout, session, menuRegistry, MenuSupport.bindActorSignal(runtime, player, actor, signal));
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
                            InventoryDrops.giveOrDropAtPlayer(player, List.of(back));
                        }
                    }
                    runtime.config().messages().send(player, "upgrade.unequipped",
                        MessageBundle.unparsed("slot", String.valueOf(slotIndex + 1)));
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
                        InventoryDrops.giveOrDropAtPlayer(player, List.of(back));
                    }
                }
                runtime.config().messages().send(player, "upgrade.equipped",
                    MessageBundle.unparsed("module", spec.displayName()),
                    MessageBundle.unparsed("slot", String.valueOf(slotIndex + 1)));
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
                        InventoryDrops.giveOrDropAtPlayer(player, List.of(prev));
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
                    InventoryDrops.giveOrDropAtPlayer(player, List.of(prev));
                }
                runtime.config().messages().send(player, "tool.equipped",
                    MessageBundle.unparsed("tool", toEquip.getType().name()));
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
                InventoryDrops.giveOrDropAtPlayer(player, returned);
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
        subMenus.openStorageMenu(player, minionId, parent);
    }

    private void openSettingsMenu(Player player, UUID minionId, @Nullable Window parent) {
        subMenus.openSettingsMenu(player, minionId, parent);
    }

    private void openManageUsersMenu(Player player, UUID minionId, @Nullable Window parent) {
        subMenus.openManageUsersMenu(player, minionId, parent);
    }

    private void openSkinsMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionCosmeticMenus.openSkinsMenu(this, runtime, player, minionId, parent);
    }

    private void openParticlesMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionCosmeticMenus.openParticlesMenu(this, runtime, player, minionId, parent);
    }

    private void openFeedFoodMenu(Player player, UUID minionId, @Nullable Window parent) {
        subMenus.openFeedFoodMenu(player, minionId, parent);
    }

    public void openLogsMenu(Player player, boolean allServer) {
        openLogsMenu(player, allServer, null);
    }

    private void openLogsMenu(Player player, boolean allServer, @Nullable Window parent) {
        MinionLogsMenu.open(menuRegistry, runtime, player, allServer, parent);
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
        MenuSpec layout = MenuSpec.orFallback(runtime.config().menu("admin-minions"), "admin-minions", "<red>管理员 - 全服工偶总览 ({count})", MenuSupport.DEFAULT_CLICK_THROTTLE_MS, Material.GRAY_STAINED_GLASS_PANE, List.of("#########", "#.......#", "#.......#", "#.......#", "###<#>#B#"));
        int pageSize = Math.max(1, layout.countSymbol('.'));
        List<MinionSnapshot> all = new ArrayList<>(
            targetOwnerId != null ? runtime.snapshotsByOwner(targetOwnerId) : runtime.allSnapshots()
        );
        all.sort(Comparator.comparing(MinionSnapshot::ownerName).thenComparing(MinionSnapshot::jobId));
        Page<MinionSnapshot> page = Page.of(all, pageSize);

        GuiItemSpec template = layout.iconDisplay('.');

        var pane = MenuAction.createPaneBuilder(layout, MenuSupport.SHARED_CACHE, Material.GRAY_STAINED_GLASS_PANE, MenuSupport.DEFAULT_FALLBACK_ROWS);
        pane.addIngredient('.', page, snap -> Element.item(Item.builder()
            .setItemProviderConstant(GuiItems.fromSpec(
                template,
                Material.PLAYER_HEAD,
                GuiItems.mm("<aqua>" + snap.displayName() + " <gold>Lv." + snap.level()),
                List.of(GuiItems.mm("<gray>点击管理")),
                false,
                Bukkit.getOfflinePlayer(snap.ownerId()),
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

        MenuSession session = new MenuSession("admin-minions", new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[]{MessageBundle.unparsed("count", String.valueOf(all.size()))}, Map.of("page", page));
        MenuAction.bindStandardNavigation(pane, layout, player, page, menuRegistry, session, java.util.Set.of(), MenuSupport.DEFAULT_CLICK_THROTTLE_MS);
        String titleTemplate = targetName != null
            ? "<red>管理员 - " + targetName + " 的工偶 ({count})"
            : layout.primaryTitle();
        MenuAction.openOrNavigate(
            parent,
            player,
            runtime.config().messages().deserialize(titleTemplate, MessageBundle.unparsed("count", String.valueOf(all.size()))),
            pane.build(),
            layout,
            session,
            menuRegistry,
            null
        );
    }
}
