package com.aether.minions.gui;

import com.aether.config.core.AetherDataLayout;
import com.aether.config.paper.MessageBundle;
import com.aether.dialog.DeclarativeDialogHost;
import com.aether.gui.dialog.InteractionPromptService.TextPromptSpec;
import com.aether.gui.inventory.SharedVirtualInventoryPool;
import com.aether.gui.menu.AetherSignal;
import com.aether.gui.menu.DeclarativeMenuHost;
import com.aether.gui.menu.GuiWindow;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuSession;
import com.aether.gui.menu.MutableAetherSignal;
import com.aether.kernel.ReloadPrepared;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.PluginConfig;
import com.aether.minions.job.ToolSupport;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.minions.service.MinionServiceImpl;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity.InteractAction;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Declarative GUI navigation and menu-host facade powering all 6 AetherMinions v2 menus
 * ({@code hub}, {@code minion}, {@code storage}, {@code loadout}, {@code customize}, {@code manage})
 * plus {@code dialogs/confirm.yml}. World interactions and shared tool-slot rendering are delegated
 * to {@link MinionWorldInteractionHandler} and {@link MinionToolSlotBinder}.
 */
public final class SparrowMenuEngine implements AutoCloseable {

    private final MinionRuntime runtime;
    final MinionServiceImpl service;
    private final MinionSubMenus subMenus;
    private final MinionMenuActions actions;
    private final MinionWorldInteractionHandler worldInteractionHandler;
    private final MinionToolSlotBinder toolSlotBinder;
    private final DeclarativeMenuHost menuHost;
    private final @Nullable DeclarativeDialogHost confirmations;
    final MenuRegistry menuRegistry;
    private volatile long syncedConfigRevision = -1L;

    public SparrowMenuEngine(MinionRuntime runtime, MinionServiceImpl service) {
        this.runtime = runtime;
        this.service = service;
        this.subMenus = new MinionSubMenus(this, runtime);
        this.actions = new MinionMenuActions(this, runtime, service, this.subMenus);
        this.worldInteractionHandler = new MinionWorldInteractionHandler(this, runtime, this.subMenus, this.actions);
        this.toolSlotBinder = new MinionToolSlotBinder(runtime);

        DeclarativeMenuHost.Builder hostBuilder = DeclarativeMenuHost.builder(runtime.plugin())
            .messages(runtime.config().messages())
            .promptThemeOverride(base -> base.withSlotStateTimeoutSeconds(runtime.config().main().gameplay().confirm().timeoutSeconds()))
            .install(new MinionMenuDataSources(runtime), this.actions);
        if (runtime.plugin() != null) {
            Path optionalSettingsPrompts = AetherDataLayout.of(runtime.plugin().getDataFolder().toPath()).settingFile("prompts");
            hostBuilder.promptsFile(optionalSettingsPrompts, PluginConfig.createConfigManager(), null);
        }
        this.menuHost = hostBuilder.build();
        this.menuRegistry = this.menuHost.registry();
        var plugin = runtime.plugin();
        this.confirmations = plugin != null && Bukkit.getServer() != null
            ? menuHost.mountConfirmDialog(plugin.getDataFolder().toPath().resolve("dialogs"),
                plugin::getResource, runtime.config().messages())
            : null;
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

    /** Two-phase reload hook for {@link com.aether.kernel.ReloadCoordinator}. */
    public ReloadPrepared prepareReload() {
        return ReloadPrepared.of(() -> {}, this::syncMenusIfNeeded);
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
        if (rev == syncedConfigRevision) return;
        synchronized (this) {
            if (rev == syncedConfigRevision) return;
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

    public void handleMinionWorldClick(Player player, UUID minionId, boolean sneak, InteractAction action) {
        worldInteractionHandler.handleWorldClick(player, minionId, sneak, action);
    }

    public boolean syncToolWear(UUID id, @Nullable ItemStack previous, @Nullable ItemStack updated) {
        return toolSlotBinder.syncToolWear(id, previous, updated);
    }

    @Nullable ItemStack freezeToolForPickup(MinionActor actor) {
        return toolSlotBinder.freezeToolForPickup(actor);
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

    void openTextPrompt(@Nullable GuiWindow parent, Player player, Component title, String initialText, Predicate<String> onSubmit) {
        MessageBundle msgs = runtime.config().messages();
        Locale loc = player.locale();
        menuHost.prompts().openText(parent, player, new TextPromptSpec(
            title, msgs.render(loc, "ui-labels.prompt-dialog-body"), initialText,
            msgs.render(loc, "ui-labels.prompt-submit"), msgs.render(loc, "ui-labels.prompt-cancel"), text -> {
                runtime.config().playSound(player, "ui-click");
                return onSubmit.test(text);
            }, null));
    }

    private void openDeclarative(String menuId, @Nullable GuiWindow parent, Player player, MenuSession session) {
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
        @Nullable GuiWindow parent
    ) {
        String tab = (initialTab == null || initialTab.isBlank()) ? "mine" : initialTab.trim().toLowerCase(Locale.ROOT);
        MutableAetherSignal<Integer> refreshSignal = AetherSignal.of(0);
        MutableAetherSignal<MenuSupport.HubFilter> filterSignal = AetherSignal.of(MenuSupport.HubFilter.ALL);

        MenuSession.Builder sb = MenuSession.builder()
            .contextTag("hub")
            .initialTab(tab)
            .attr(MenuSupport.HUB_REFRESH_SIGNAL, refreshSignal)
            .attr(MenuSupport.HUB_FILTER_SIGNAL, filterSignal)
            .attr(MenuSupport.LOGS_ALL_SERVER, allLogs)
            .signal(refreshSignal)
            .signal(filterSignal)
            .liveVars((p, vars) -> populateHubLiveVars(p, refreshSignal, filterSignal, adminTargetId, adminTargetName, vars));
        if (adminTargetId != null) sb.attr(MenuSupport.ADMIN_TARGET_ID, adminTargetId);
        if (adminTargetName != null) {
            sb.attr(MenuSupport.ADMIN_TARGET_NAME, adminTargetName);
            sb.var("target_name", adminTargetName);
        }
        openDeclarative("hub", parent, player, sb.build());
    }

    private void populateHubLiveVars(
        Player p,
        MutableAetherSignal<Integer> refreshSignal,
        MutableAetherSignal<MenuSupport.HubFilter> filterSignal,
        @Nullable UUID adminTargetId,
        @Nullable String adminTargetName,
        MenuSession.VarSink vars
    ) {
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
    }

    public void openMainMenu(Player player) { openHubMenu(player, "mine", false, null, null, null); }
    public void openMyMinionsMenu(Player player) { openMyMinionsMenu(player, null); }
    void openMyMinionsMenu(Player player, @Nullable GuiWindow parent) { openHubMenu(player, "mine", false, null, null, parent); }
    public void openShopMenu(Player player) { openShopMenu(player, null); }
    void openShopMenu(Player player, @Nullable GuiWindow parent) { openHubMenu(player, "shop", false, null, null, parent); }
    public void openLogsMenu(Player player, boolean allServer) { openLogsMenu(player, allServer, null); }
    void openLogsMenu(Player player, boolean allServer, @Nullable GuiWindow parent) { openHubMenu(player, "logs", allServer, null, null, parent); }
    public void openAdminMinionsMenu(Player player) { openHubMenu(player, "admin", true, null, null, null); }
    void openAdminMinionsMenu(Player player, @Nullable GuiWindow parent) { openHubMenu(player, "admin", true, null, null, parent); }
    public void openAdminPlayerMinionsMenu(Player viewer, UUID targetOwnerId, String targetName) { openHubMenu(viewer, "admin", true, targetOwnerId, targetName, null); }

    // ==================== 2. Minion Control Panel ====================

    public void openMinionMenu(Player player, UUID minionId) { openMinionMenu(player, minionId, null); }

    void openMinionMenu(Player player, UUID minionId, @Nullable GuiWindow parent) {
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
        MutableAetherSignal<MinionSnapshot> signal = AetherSignal.of(initial, (a, b) -> a.revision() == b.revision());

        MenuSession.Builder builder = MenuSession.builder()
            .contextTag("minion")
            .attr(MenuSupport.MINION_ACTOR, actor)
            .attr(MenuSupport.MINION_ID, actor.id())
            .attr(MenuSupport.MINION_SIGNAL, signal)
            .var("job", initial.jobId())
            .var("strategy", actor.strategy().id())
            .signal(signal)
            .liveVars((p, vars) -> MenuSupport.populateSnapshotVars(runtime, p, actor, signal.get(), vars));
        MenuSupport.bindActorSignal(builder, runtime, player, actor, signal);

        SharedVirtualInventoryPool.Lease<UUID> lease = toolSlotBinder.bind(builder, actor, job, supportsTool, player.locale());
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

    // ==================== 3~6. Submenus (storage / loadout / customize / manage) ====================

    void openStorageMenu(Player player, UUID minionId, @Nullable GuiWindow parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        openDeclarative("storage", parent, player, MenuSupport.buildReactiveMinionSession(runtime, player, actor, "storage"));
    }

    public void openLoadoutMenu(Player player, UUID minionId, @Nullable GuiWindow parent) { subMenus.openLoadoutMenu(player, minionId, parent); }
    public void openUpgradesMenu(Player player, UUID minionId, @Nullable GuiWindow parent) { subMenus.openLoadoutMenu(player, minionId, parent); }

    void openCustomizeMenu(Player player, UUID minionId, String initialTab, @Nullable GuiWindow parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        String tab = (initialTab == null || initialTab.isBlank()) ? "skins" : initialTab.trim().toLowerCase(Locale.ROOT);
        openDeclarative("customize", parent, player, MenuSupport.buildReactiveMinionSession(runtime, player, actor, "customize", tab, null));
    }

    void openManageMenu(Player player, UUID minionId, String initialTab, @Nullable GuiWindow parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        String tab = (initialTab == null || initialTab.isBlank()) ? "settings" : initialTab.trim().toLowerCase(Locale.ROOT);
        openDeclarative("manage", parent, player, MenuSupport.buildReactiveMinionSession(runtime, player, actor, "manage", tab, null));
    }

    void openSettingsMenu(Player player, UUID minionId, @Nullable GuiWindow parent) { openManageMenu(player, minionId, "settings", parent); }
    void openManageUsersMenu(Player player, UUID minionId, @Nullable GuiWindow parent) { openManageMenu(player, minionId, "trusted", parent); }
    void openSkinsMenu(Player player, UUID minionId, @Nullable GuiWindow parent) { openCustomizeMenu(player, minionId, "skins", parent); }
    void openParticlesMenu(Player player, UUID minionId, @Nullable GuiWindow parent) { openCustomizeMenu(player, minionId, "particles", parent); }
}
