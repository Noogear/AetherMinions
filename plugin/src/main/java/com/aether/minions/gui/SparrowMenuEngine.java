package com.aether.minions.gui;

import com.aether.config.paper.MessageBundle;
import com.aether.gui.dialog.InteractionPromptService.TextPromptSpec;
import com.aether.gui.dialog.PromptThemeSpec;
import com.aether.gui.menu.DeclarativeMenuHost;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuSession;
import com.aether.item.InventoryDrops;
import com.aether.item.ItemComponents;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionUpgradeEntry;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.job.ToolSupport;
import com.aether.minions.job.UpgradeModuleService;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.inventory.event.InventoryPostUpdateEvent;
import com.aether.gui.inventory.SharedVirtualInventoryPool;
import net.momirealms.sparrow.ui.state.MutableSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Declarative GUI facade powering all 6 AetherMinions v2 menus ({@code hub}, {@code minion},
 * {@code storage}, {@code loadout}, {@code customize}, {@code manage}) plus {@code dialogs/confirm.yml},
 * zero-dupe shared drag-and-drop tool slots, world smart-hand interaction, and VIP feature gates.
 */
public final class SparrowMenuEngine implements AutoCloseable {


    private final MinionRuntime runtime;
    final MinionServiceImpl service;
    private final MinionSubMenus subMenus;
    private final MinionMenuActions actions;
    private final DeclarativeMenuHost menuHost;
    private final com.aether.dialog.DeclarativeDialogHost confirmations;
    final MenuRegistry menuRegistry;
    private volatile long syncedConfigRevision = -1L;

    private final SharedVirtualInventoryPool<UUID> sharedToolSlots = new SharedVirtualInventoryPool<>();

    public SparrowMenuEngine(MinionRuntime runtime, MinionServiceImpl service) {
        this.runtime = runtime;
        this.service = service;
        this.subMenus = new MinionSubMenus(this, runtime);
        this.actions = new MinionMenuActions(this, runtime, service, this.subMenus);
        DeclarativeMenuHost.Builder hostBuilder = DeclarativeMenuHost.builder(runtime.plugin())
            .messages(runtime.config().messages())
            .promptThemeOverride(base -> {
                var confirm = runtime.config().main().gameplay().confirm();
                return base.withSlotStateTimeoutSeconds(confirm.timeoutSeconds());
            })
            .install(new MinionMenuDataSources(runtime), this.actions);
        if (runtime.plugin() != null) {
            java.nio.file.Path optionalSettingsPrompts = com.aether.config.core.AetherDataLayout
                .of(runtime.plugin().getDataFolder().toPath())
                .settingFile("prompts");
            hostBuilder.promptsFile(
                optionalSettingsPrompts,
                com.aether.minions.config.PluginConfig.createConfigManager(),
                null
            );
        }
        this.menuHost = hostBuilder.build();
        this.menuRegistry = this.menuHost.registry();
        var plugin = runtime.plugin();
        confirmations = plugin != null && org.bukkit.Bukkit.getServer() != null
                ? menuHost.mountConfirmDialog(plugin.getDataFolder().toPath().resolve("dialogs"),
                        plugin::getResource, runtime.config().messages()) : null;
        this.menuRegistry.setSoundPresetPlayer((player, key) -> {
            var cosmetics = runtime.config().cosmetics();
            if (cosmetics != null && cosmetics.sounds().containsKey(key)) {
                cosmetics.playSound(player, key);
                return true;
            }
            return false;
        });
        syncMenusIfNeeded();
    }

    @Override
    public void close() {
        if (confirmations != null) {
            confirmations.close();
        }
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
            menuHost.reloadPromptTheme();
            if (confirmations != null) {
                var result = confirmations.reload();
                if (result.hasErrors()) runtime.plugin().getLogger().warning(result.formatAll());
            }
            menuHost.compileSpecs(runtime.config().menus().values(), runtime.config().messages());
            List<String> lintWarnings = menuRegistry.validateMenus();
            if (!lintWarnings.isEmpty() && runtime.plugin() != null) {
                for (String w : lintWarnings) {
                    runtime.plugin().getSLF4JLogger().warn("[MenuLint] {}", w);
                }
            }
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
            runtime.config().playSound(player, "error");
            return;
        }
        if (!adminBypass) {
            Location loc = snap.position().toCenterLocation();
            if (loc != null && !runtime.protection().canInteractAt(player, loc)) {
                runtime.config().messages().send(player, "minion.protection-denied");
                runtime.config().playSound(player, "error");
                return;
            }
        }

        MainConfig.GameplaySettings gameplay = runtime.config().main().gameplay();
        MainConfig.FeaturePermissionsSettings fp = runtime.config().main().featurePermissions();
        MainConfig.ClickBindings bindings = gameplay.clickActions();
        boolean isLeft = action == com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity.InteractAction.ATTACK;
        MainConfig.ClickAction chosen = isLeft
            ? (sneak ? bindings.sneakLeftClick() : bindings.leftClick())
            : (sneak ? bindings.sneakRightClick() : bindings.rightClick());

        // World Smart-Hand Interact: holding food feeds directly; holding timed fuel loads an open slot
        if (!isLeft && !sneak && chosen == MainConfig.ClickAction.OPEN_MENU
            && gameplay.smartHandInteract() && fp.hasFeature(player, fp.smartHand())) {
            if (trySmartHandInteract(player, actor, snap, gameplay)) {
                return;
            }
        }

        switch (chosen) {
            case NONE -> {}
            case OPEN_MENU -> openMinionMenu(player, minionId);
            case ROTATE -> actor.shard().execute(() -> {
                actor.rotateClockwise(player.getUniqueId(), player.getName());
                MinionSnapshot after = actor.snapshot();
                runtime.scheduler().runForEntity(player, () -> {
                    String facingLbl = MenuSupport.localizeFacing(runtime.config().messages(), player.locale(), after.facing());
                    runtime.config().messages().send(player, "minion.rotated", MessageBundle.unparsed("facing", facingLbl));
                    runtime.config().playSound(player, "minion-rotated");
                }, null);
            });
            case TOGGLE_PAUSE -> actor.shard().execute(() -> {
                actor.toggleWorking(player.getUniqueId(), player.getName());
                boolean working = actor.snapshot().settings().working();
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(player, working ? "setting.working" : "setting.paused");
                    runtime.config().playSound(player, "toggle-working");
                }, null);
            });
            case QUICK_COLLECT_ALL -> {
                if (!fp.hasFeature(player, fp.quickCollect())) {
                    runtime.config().messages().send(player, "common.feature-no-permission");
                    runtime.config().playSound(player, "error");
                    return;
                }
                actor.shard().execute(() -> {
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
                            runtime.config().playSound(player, "storage-took");
                        } else if (drainedExp <= 0) {
                            runtime.config().messages().send(player, "storage.empty");
                        } else {
                            runtime.config().playSound(player, "exp-collected");
                        }
                    }, null);
                });
            }
            case QUICK_SELL -> {
                if (!fp.hasFeature(player, fp.quickSell())) {
                    runtime.config().messages().send(player, "common.feature-no-permission");
                    runtime.config().playSound(player, "error");
                    return;
                }
                JobSpec job = runtime.config().job(snap.jobId());
                if (!JobSpec.hasSellAbility(job, snap)) {
                    runtime.config().messages().send(player, "upgrade.requires-higher");
                    runtime.config().playSound(player, "error");
                    return;
                }
                actor.shard().execute(() -> {
                    actor.sellAllStorage(player.getUniqueId(), player.getName(), player)
                        .thenAccept(summary -> runtime.scheduler().runForEntity(player, () -> {
                            if (summary.itemsSold() > 0) {
                                runtime.config().messages().send(
                                    player,
                                    "storage.sold",
                                    MessageBundle.unparsed("count", String.valueOf(summary.itemsSold())),
                                    MessageBundle.unparsed("money", runtime.config().formatMoney(summary.netMoney())),
                                    MessageBundle.unparsed("tax", String.valueOf(summary.taxPercent()))
                                );
                                runtime.config().playSound(player, "storage-sold");
                            } else {
                                runtime.config().messages().send(player, "storage.no-sellable");
                            }
                        }, null));
                });
            }
            case PICKUP -> actions.handlePickupFromGui(player, actor, null);
        }
    }

    private boolean trySmartHandInteract(
        Player player,
        MinionActor actor,
        MinionSnapshot snap,
        MainConfig.GameplaySettings gameplay
    ) {
        ItemStack inHand = player.getInventory().getItemInMainHand();
        if (inHand == null || inHand.getType().isAir()) {
            return false;
        }
        // 1. Smart food feed when minion is hungry
        if (!gameplay.disableHunger() && snap.hunger() < snap.maxHunger()) {
            int restore = subMenus.resolveFoodRestore(inHand);
            if (restore > 0) {
                consumeOneFromMainHand(player, inHand);
                int applied = Math.min(snap.maxHunger() - snap.hunger(), restore);
                int nextHunger = Math.min(snap.maxHunger(), snap.hunger() + applied);
                actor.shard().execute(() -> actor.updateHunger(nextHunger, false, player.getUniqueId()));
                runtime.config().messages().send(
                    player,
                    "feed.smart-fed",
                    MessageBundle.unparsed("restored", String.valueOf(applied)),
                    MessageBundle.unparsed("hunger", String.valueOf(nextHunger)),
                    MessageBundle.unparsed("max_hunger", String.valueOf(snap.maxHunger()))
                );
                runtime.config().playSound(player, "smart-feed");
                return true;
            }
        }
        // 2. Smart timed fuel load into first empty unlocked module slot
        var moduleSpec = UpgradeModuleService.resolveFromItem(inHand, gameplay.allowVanillaFuels());
        if (moduleSpec != null && moduleSpec.isTimed()) {
            int unlocked = UpgradeModuleService.unlockedSlotCount(snap.level());
            long now = System.currentTimeMillis();
            int openSlot = -1;
            for (int s = 0; s < unlocked; s++) {
                boolean occupied = false;
                for (MinionUpgradeEntry e : snap.upgrades()) {
                    if (e.slotIndex() == s && !e.isExpired(now)) {
                        occupied = true;
                        break;
                    }
                }
                if (!occupied) {
                    openSlot = s;
                    break;
                }
            }
            if (openSlot >= 0) {
                ItemStack single = inHand.clone();
                single.setAmount(1);
                byte[] bytes = ToolSupport.serializeTool(single);
                consumeOneFromMainHand(player, inHand);
                long expireAt = now + moduleSpec.durationMillis();
                var entry = new MinionUpgradeEntry(openSlot, moduleSpec.id(), bytes != null ? bytes : new byte[0], expireAt);
                int finalSlot = openSlot;
                actor.shard().execute(() -> actor.installUpgrade(player.getUniqueId(), player.getName(), entry));
                runtime.config().messages().send(
                    player,
                    "upgrade.smart-fueled",
                    MessageBundle.parsed("module", moduleSpec.displayName()),
                    MessageBundle.unparsed("slot", String.valueOf(finalSlot + 1))
                );
                runtime.config().playSound(player, "smart-fuel");
                return true;
            }
        }
        return false;
    }

    private static void consumeOneFromMainHand(Player player, ItemStack inHand) {
        if (player.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        if (inHand.getAmount() <= 1) {
            player.getInventory().setItemInMainHand(null);
        } else {
            ItemStack rem = inHand.clone();
            rem.setAmount(inHand.getAmount() - 1);
            player.getInventory().setItemInMainHand(rem);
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
            runtime.config().playSound(player, "error");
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
        menuHost.prompts().openText(parent, player, new TextPromptSpec(
            title, msgs.render(loc, "ui-labels.prompt-dialog-body"), initialText,
            msgs.render(loc, "ui-labels.prompt-submit"), msgs.render(loc, "ui-labels.prompt-cancel"), text -> {
                runtime.config().playSound(player, "ui-click");
                return onSubmit.test(text);
            }, null));
    }

    private void openDeclarative(String menuId, @Nullable Window parent, Player player, MenuSession session) {
        syncMenusIfNeeded();
        menuHost.openOrNavigate(menuId, parent, player, session);
    }

    // ==================== 1. Hub Menu (mine / shop / logs / admin) ====================

    public void openHubMenu(
        Player player,
        String initialTab,
        boolean allLogs,
        @Nullable UUID adminTargetId,
        @Nullable String adminTargetName,
        @Nullable Window parent
    ) {
        String tab = (initialTab == null || initialTab.isBlank()) ? "mine" : initialTab.trim().toLowerCase(Locale.ROOT);
        MutableSignal<Integer> refreshSignal = Signal.of(0);
        MutableSignal<MenuSupport.HubFilter> filterSignal = Signal.of(MenuSupport.HubFilter.ALL);

        MenuSession.Builder sb = MenuSession.builder()
            .contextTag("hub")
            .initialTab(tab)
            .attr(MenuSupport.HUB_REFRESH_SIGNAL, refreshSignal)
            .attr(MenuSupport.HUB_FILTER_SIGNAL, filterSignal)
            .attr(MenuSupport.LOGS_ALL_SERVER, allLogs)
            .signal(refreshSignal)
            .signal(filterSignal)
            .liveVars((p, vars) -> {
                // Touch signals so liveVars observes updates
                refreshSignal.get();
                MenuSupport.HubFilter filter = filterSignal.get();
                boolean disableHunger = runtime.config().main().gameplay().disableHunger();
                List<MinionSnapshot> mine = runtime.snapshotsByOwner(p.getUniqueId());
                int workingCount = 0;
                int pausedCount = 0;
                int hungryCount = 0;
                int feedCount = 0;
                double feedTotalCost = 0.0;
                long totalExp = 0L;
                for (MinionSnapshot snap : mine) {
                    if (snap.settings().working()) workingCount++;
                    else pausedCount++;
                    if (!disableHunger && snap.hunger() <= 0) hungryCount++;
                    if (!disableHunger && snap.hunger() < snap.maxHunger()) {
                        JobSpec j = runtime.config().job(snap.jobId());
                        if (j != null) {
                            feedCount++;
                            feedTotalCost += j.feedMoneyPrice();
                        }
                    }
                    totalExp += Math.max(0, snap.exp());
                }
                MessageBundle msgs = runtime.config().messages();
                Locale loc = p.locale();
                boolean anyWorking = workingCount > 0;
                String toggleLbl = msgs.raw(loc, anyWorking ? "ui-labels.batch-pause-all" : "ui-labels.batch-resume-all");
                String filterLbl = msgs.raw(loc, filter.langKey());
                boolean isAdmin = p.hasPermission("aetherminions.admin") || p.hasPermission("aetherminions.admin.list");
                int adminCount = isAdmin
                    ? (adminTargetId != null ? runtime.snapshotsByOwner(adminTargetId) : runtime.allSnapshots()).size()
                    : 0;
                String adminTitleKey = adminTargetName != null ? "ui-menus.hub.admin-title-filtered" : "ui-menus.hub.admin-title";
                String adminTitle = msgs.raw(loc, adminTitleKey)
                    .replace("{count}", String.valueOf(adminCount))
                    .replace("{target_name}", adminTargetName != null ? adminTargetName : "");

                vars.var("count", mine.size())
                    .var("working_count", workingCount)
                    .var("paused_count", pausedCount)
                    .var("hungry_count", hungryCount)
                    .var("total_exp", totalExp)
                    .var("batch_feed_count", feedCount)
                    .var("batch_feed_cost", runtime.config().formatMoney(feedTotalCost))
                    .var("has_hungry", feedCount > 0)
                    .var("any_working", anyWorking)
                    .parsedVar("batch_toggle_label", toggleLbl)
                    .parsedVar("filter_label", filterLbl)
                    .var("is_admin", isAdmin)
                    .var("admin_count", adminCount)
                    .parsedVar("admin_title", adminTitle);
            });
        if (adminTargetId != null) sb.attr(MenuSupport.ADMIN_TARGET_ID, adminTargetId);
        if (adminTargetName != null) {
            sb.attr(MenuSupport.ADMIN_TARGET_NAME, adminTargetName);
            sb.var("target_name", adminTargetName);
        }
        openDeclarative("hub", parent, player, sb.build());
    }

    public void openMainMenu(Player player) {
        openHubMenu(player, "mine", false, null, null, null);
    }

    public void openMyMinionsMenu(Player player) {
        openMyMinionsMenu(player, null);
    }

    void openMyMinionsMenu(Player player, @Nullable Window parent) {
        openHubMenu(player, "mine", false, null, null, parent);
    }

    public void openShopMenu(Player player) {
        openShopMenu(player, null);
    }

    void openShopMenu(Player player, @Nullable Window parent) {
        openHubMenu(player, "shop", false, null, null, parent);
    }

    public void openLogsMenu(Player player, boolean allServer) {
        openLogsMenu(player, allServer, null);
    }

    void openLogsMenu(Player player, boolean allServer, @Nullable Window parent) {
        openHubMenu(player, "logs", allServer, null, null, parent);
    }

    public void openAdminMinionsMenu(Player player) {
        openHubMenu(player, "admin", true, null, null, null);
    }

    void openAdminMinionsMenu(Player player, @Nullable Window parent) {
        openHubMenu(player, "admin", true, null, null, parent);
    }

    public void openAdminPlayerMinionsMenu(Player viewer, UUID targetOwnerId, String targetName) {
        openHubMenu(viewer, "admin", true, targetOwnerId, targetName, null);
    }

    // ==================== 2. Minion Control Panel (with live drag-and-drop Tool Slot) ====================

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
            runtime.config().playSound(player, "error");
            return;
        }
        JobSpec job = runtime.config().job(initial.jobId());
        var toolCfg = runtime.config().main().gameplay().tools();
        boolean supportsTool = toolCfg.enabled() && ToolSupport.supportsTool(job, toolCfg);

        MutableSignal<MinionSnapshot> signal = Signal.of(initial, (a, b) -> a.revision() == b.revision());
        var signalBinder = MenuSupport.bindActorSignal(runtime, player, actor, signal);

        MenuSession.Builder builder = MenuSession.builder()
            .contextTag("minion")
            .attr(MenuSupport.MINION_ACTOR, actor)
            .attr(MenuSupport.MINION_ID, actor.id())
            .attr(MenuSupport.MINION_SIGNAL, signal)
            .var("job", initial.jobId())
            .var("strategy", actor.strategy().id())
            .signal(signal)
            .liveVars((p, vars) -> MenuSupport.populateSnapshotVars(runtime, p, actor, signal.get(), vars))
            .windowCustomizer(signalBinder);

        SharedVirtualInventoryPool.Lease<UUID> lease = null;
        if (supportsTool && job != null) {
            lease = sharedToolSlots.bindToSession(builder, "tool-slot", actor.id(),
                    new ToolSlotCallbacks(actor, job, player.locale()));
        } else {
            builder.virtualInventory("tool-slot", buildDisabledToolSlot());
        }
        boolean opened = false;
        try {
            if (runtime.actor(actor.id()) == actor && (lease == null || !lease.isFrozen())) {
                syncMenusIfNeeded();
                opened = menuHost.openOrNavigate("minion", parent, player, builder.build());
            }
        } finally {
            if (!opened && lease != null) lease.close();
        }
    }

    private final class ToolSlotCallbacks implements SharedVirtualInventoryPool.SlotCallbacks<UUID> {
        private final MinionActor actor;
        private final JobSpec job;
        private final Locale locale;

        ToolSlotCallbacks(MinionActor actor, JobSpec job, Locale locale) {
            this.actor = actor;
            this.job = job;
            this.locale = locale;
        }

        @Override
        public VirtualInventory createInventory(UUID id) {
            VirtualInventory inventory = new VirtualInventory(1);
            inventory.setMaxStackSize(0, 1);
            inventory.setBackgroundItem(buildToolPlaceholder(locale));
            ItemStack current = actor.customTool();
            if (current != null) inventory.setItem(sharedToolSlots.syncReason(), 0, current);
            inventory.setAccessRule(ctx -> ctx.reason() == sharedToolSlots.syncReason()
                    || (runtime.actor(id) == actor && (!ctx.isAdd()
                    || ToolSupport.isValidToolForJob(job, ctx.addedItem(), runtime.config().main().gameplay().tools()))));
            return inventory;
        }

        @Override
        public void onPlayerUpdate(UUID id, Player player, VirtualInventory inventory, InventoryPostUpdateEvent event) {
            var change = event.changeAt(0);
            if (change == null) return;
            ItemStack tool = change.after();
            var retained = sharedToolSlots.acquire(id, this);
            actor.shard().execute(() -> {
                try {
                    if (runtime.actor(id) != actor || inventory.frozen()) return;
                    actor.equipCustomTool(player.getUniqueId(), player.getName(), tool);
                    runtime.scheduler().runForEntity(player, () -> {
                        if (tool == null || tool.getType().isAir()) {
                            runtime.config().messages().send(player, "tool.unequipped");
                            runtime.config().playSound(player, "tool-unequipped");
                        } else {
                            runtime.config().messages().send(player, "tool.equipped",
                                    Placeholder.component("tool", Component.translatable(tool)));
                            runtime.config().playSound(player, "tool-equipped");
                        }
                    }, null);
                } finally {
                    retained.close();
                }
            });
        }
    }

    public boolean syncToolWear(UUID id, @Nullable ItemStack previous, @Nullable ItemStack updated) {
        boolean[] accepted = {true};
        sharedToolSlots.sync(id, inventory ->
                accepted[0] = sharedToolSlots.replaceIfUnchanged(inventory, 0, previous, updated));
        return accepted[0];
    }

    @Nullable ItemStack freezeToolForPickup(MinionActor actor) {
        ItemStack[] drained = sharedToolSlots.invalidateAndFreeze(actor.id());
        return drained == null ? actor.customTool() : drained[0];
    }

    private VirtualInventory buildDisabledToolSlot() {
        VirtualInventory inv = new VirtualInventory(1);
        inv.setAccessRule(ctx -> false);
        ItemStack filler = ItemStack.of(Material.GRAY_STAINED_GLASS_PANE);
        ItemComponents.setCustomName(filler, Component.text(" "));
        ItemComponents.applyTooltip(filler, true, List.of());
        inv.setBackgroundItem(filler);
        return inv;
    }

    private ItemStack buildToolPlaceholder(Locale locale) {
        MessageBundle msgs = runtime.config().messages();
        ItemStack pane = ItemStack.of(Material.LIGHT_BLUE_STAINED_GLASS_PANE);
        ItemComponents.setCustomName(pane,
                msgs.render(locale, "ui-menus.minion.tool-name").decoration(TextDecoration.ITALIC, false));
        List<Component> lore = msgs.list(locale, "ui-menus.minion.tool-lore").stream()
                .map(line -> msgs.deserialize(line).decoration(TextDecoration.ITALIC, false)).toList();
        ItemComponents.setLore(pane, lore);
        return pane;
    }

    // ==================== 3~6. Submenus (storage / loadout / customize / manage) ====================

    void openStorageMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        openDeclarative("storage", parent, player, MenuSupport.buildReactiveMinionSession(runtime, player, actor, "storage"));
    }

    public void openLoadoutMenu(Player player, UUID minionId, @Nullable Window parent) {
        subMenus.openLoadoutMenu(player, minionId, parent);
    }

    public void openUpgradesMenu(Player player, UUID minionId, @Nullable Window parent) {
        subMenus.openLoadoutMenu(player, minionId, parent);
    }

    void openCustomizeMenu(Player player, UUID minionId, String initialTab, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        String tab = (initialTab == null || initialTab.isBlank()) ? "skins" : initialTab.trim().toLowerCase(Locale.ROOT);
        openDeclarative("customize", parent, player,
            MenuSupport.buildReactiveMinionSession(runtime, player, actor, "customize", tab, null));
    }

    void openManageMenu(Player player, UUID minionId, String initialTab, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        String tab = (initialTab == null || initialTab.isBlank()) ? "settings" : initialTab.trim().toLowerCase(Locale.ROOT);
        openDeclarative("manage", parent, player,
            MenuSupport.buildReactiveMinionSession(runtime, player, actor, "manage", tab, null));
    }

    void openSettingsMenu(Player player, UUID minionId, @Nullable Window parent) {
        openManageMenu(player, minionId, "settings", parent);
    }

    void openManageUsersMenu(Player player, UUID minionId, @Nullable Window parent) {
        openManageMenu(player, minionId, "trusted", parent);
    }

    void openSkinsMenu(Player player, UUID minionId, @Nullable Window parent) {
        openCustomizeMenu(player, minionId, "skins", parent);
    }

    void openParticlesMenu(Player player, UUID minionId, @Nullable Window parent) {
        openCustomizeMenu(player, minionId, "particles", parent);
    }
}
