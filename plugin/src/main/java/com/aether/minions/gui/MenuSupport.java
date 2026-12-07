package com.aether.minions.gui;

import com.aether.config.paper.MessageBundle;
import com.aether.gui.menu.ContextKey;
import com.aether.gui.menu.EntryData;
import com.aether.gui.menu.MenuSession;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.api.model.MinionUpgradeEntry;
import com.aether.minions.config.CosmeticsConfig;
import com.aether.minions.config.JobSpec;
import com.aether.minions.job.ToolSupport;
import com.aether.minions.job.UpgradeModuleService;
import com.aether.minions.runtime.MinionRuntime;
import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.state.MutableSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.NormalWindow;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Typed {@link ContextKey} contracts, live {@link MinionActor} signal bindings, and localized
 * snapshot variable projection for all 7 declarative AetherMinions v2 menus.
 */
final class MenuSupport {

    enum HubFilter {
        ALL("all"),
        WORKING("working"),
        HUNGRY("hungry"),
        PAUSED("paused"),
        FULL("full");

        private final String langSuffix;

        HubFilter(String langSuffix) {
            this.langSuffix = langSuffix;
        }

        String langKey() {
            return "ui-labels.filter-" + langSuffix;
        }

        HubFilter next() {
            HubFilter[] all = values();
            return all[(ordinal() + 1) % all.length];
        }

        boolean matches(MinionSnapshot snap, boolean hungerDisabled) {
            return switch (this) {
                case ALL -> true;
                case WORKING -> snap.settings().working() && (hungerDisabled || snap.hunger() > 0);
                case HUNGRY -> !hungerDisabled && snap.hunger() <= 0;
                case PAUSED -> !snap.settings().working();
                case FULL -> snap.maxStorageItems() > 0 && snap.totalStoredItems() >= snap.maxStorageItems();
            };
        }
    }

    static final ContextKey<MinionActor> MINION_ACTOR = ContextKey.of("actor", MinionActor.class);
    static final ContextKey<UUID> MINION_ID = ContextKey.of("minion_id", UUID.class);
    @SuppressWarnings({"unchecked", "rawtypes"})
    static final ContextKey<MutableSignal<MinionSnapshot>> MINION_SIGNAL =
        (ContextKey) ContextKey.of("minion_signal", MutableSignal.class);
    @SuppressWarnings({"unchecked", "rawtypes"})
    static final ContextKey<MutableSignal<Integer>> HUB_REFRESH_SIGNAL =
        (ContextKey) ContextKey.of("hub_refresh_signal", MutableSignal.class);
    @SuppressWarnings({"unchecked", "rawtypes"})
    static final ContextKey<MutableSignal<HubFilter>> HUB_FILTER_SIGNAL =
        (ContextKey) ContextKey.of("hub_filter_signal", MutableSignal.class);
    static final ContextKey<JobSpec> SHOP_JOB = ContextKey.of("job_spec", JobSpec.class);
    static final ContextKey<MinionStorageEntry> STORAGE_ENTRY = ContextKey.of("storage_entry", MinionStorageEntry.class);
    static final ContextKey<UUID> TRUSTED_ID = ContextKey.of("trusted_id", UUID.class);
    static final ContextKey<String> TRUSTED_NAME = ContextKey.of("trusted_name", String.class);
    static final ContextKey<String> SKIN_ID = ContextKey.of("skin_id", String.class);
    static final ContextKey<CosmeticsConfig.SkinEntry> SKIN_ENTRY = ContextKey.of("skin_entry", CosmeticsConfig.SkinEntry.class);
    static final ContextKey<Boolean> SKIN_UNLOCKED = ContextKey.of("skin_unlocked", Boolean.class);
    static final ContextKey<String> PARTICLE_NAME = ContextKey.of("particle_name", String.class);
    static final ContextKey<CosmeticsConfig.ParticleEntry> PARTICLE_ENTRY = ContextKey.of("particle_entry", CosmeticsConfig.ParticleEntry.class);
    static final ContextKey<Boolean> PARTICLE_UNLOCKED = ContextKey.of("particle_unlocked", Boolean.class);
    static final ContextKey<VirtualInventory> FEED_TRAY = ContextKey.of("feed_tray", VirtualInventory.class);
    static final ContextKey<Boolean> LOGS_ALL_SERVER = ContextKey.of("logs_all_server", Boolean.class);
    static final ContextKey<UUID> ADMIN_TARGET_ID = ContextKey.of("admin_target_id", UUID.class);
    static final ContextKey<String> ADMIN_TARGET_NAME = ContextKey.of("admin_target_name", String.class);

    private MenuSupport() {
    }

    static Consumer<NormalWindow.Builder> bindActorSignal(
            MinionRuntime runtime,
            Player viewer,
            MinionActor reactiveActor,
            MutableSignal<MinionSnapshot> signal
    ) {
        return builder -> {
            Consumer<MinionSnapshot> listener = snap -> {
                if (viewer.isOnline()) {
                    runtime.scheduler().runForEntity(viewer, () -> signal.set(snap), null);
                }
            };
            builder.addOpenHandler(w -> reactiveActor.addSnapshotListener(listener));
            builder.addCloseHandler((w, reason) -> reactiveActor.removeSnapshotListener(listener));
        };
    }

    static MenuSession buildReactiveMinionSession(
            MinionRuntime runtime,
            Player viewer,
            MinionActor actor,
            String contextTag
    ) {
        return buildReactiveMinionSession(runtime, viewer, actor, contextTag, null, null);
    }

    static MenuSession buildReactiveMinionSession(
            MinionRuntime runtime,
            Player viewer,
            MinionActor actor,
            String contextTag,
            @Nullable String initialTab,
            @Nullable Consumer<MenuSession.Builder> extraConfigurer
    ) {
        MinionSnapshot initial = actor.snapshot();
        MutableSignal<MinionSnapshot> signal = Signal.of(initial, (a, b) -> a.revision() == b.revision());
        MenuSession.Builder sb = MenuSession.builder()
            .contextTag(contextTag)
            .attr(MINION_ACTOR, actor)
            .attr(MINION_ID, actor.id())
            .attr(MINION_SIGNAL, signal)
            .var("job", initial.jobId())
            .var("strategy", actor.strategy().id())
            .signal(signal)
            .liveVars((p, vars) -> populateSnapshotVars(runtime, p, actor, signal.get(), vars))
            .windowCustomizer(bindActorSignal(runtime, viewer, actor, signal));
        if (initialTab != null && !initialTab.isBlank()) {
            sb.initialTab(initialTab);
        }
        if (extraConfigurer != null) {
            extraConfigurer.accept(sb);
        }
        return sb.build();
    }

    static boolean isHighCost(MinionRuntime runtime, double price) {
        double threshold = runtime.config().main().gameplay().confirm().highCostThreshold();
        return price > 0.0 && threshold > 0.0 && price >= threshold;
    }

    static void populateSnapshotVars(
            MinionRuntime runtime,
            Player viewer,
            @Nullable MinionActor actor,
            MinionSnapshot snap,
            MenuSession.VarSink vars
    ) {
        Locale locale = viewer.locale();
        var job = runtime.config().job(snap.jobId());
        var lv = job != null ? job.levelConfig(snap.level()) : null;
        var nextLv = job != null ? job.nextLevelConfig(snap.level()) : null;
        MessageBundle msgs = runtime.config().messages();
        var gameplay = runtime.config().main().gameplay();
        var toolCfg = gameplay.tools();
        String maxLabel = msgs.raw(locale, "ui-labels.max");
        if (maxLabel.isEmpty()) maxLabel = "MAX";

        String status = !snap.settings().working()
            ? msgs.raw(locale, "ui-labels.status-paused")
            : (!gameplay.disableHunger() && snap.hunger() <= 0
            ? msgs.raw(locale, "ui-labels.status-hungry")
            : msgs.raw(locale, "ui-labels.status-working"));

        String chestText = snap.linkedChest() != null
            ? snap.linkedChest().x() + ", " + snap.linkedChest().y() + ", " + snap.linkedChest().z()
            : msgs.raw(locale, "ui-labels.no-linked-chest");

        String nextPrice = nextLv != null ? runtime.config().formatMoney(nextLv.upgradePrice()) : maxLabel;
        String feedMoney = job != null ? runtime.config().formatMoney(job.feedMoneyPrice()) : "0";
        String tpMoney = runtime.config().formatMoney(gameplay.teleportPrice());
        String facingLabel = localizeFacing(msgs, locale, snap.facing());
        String enabledLbl = msgs.raw(locale, "ui-labels.state-enabled");
        String disabledLbl = msgs.raw(locale, "ui-labels.state-disabled");
        String defaultLbl = msgs.raw(locale, "ui-labels.state-default");

        int baseIntervalTicks = lv != null ? lv.actionIntervalTicks() : 20;
        double speedMul = UpgradeModuleService.speedMultiplier(snap);
        if (actor != null && job != null && toolCfg.enabled()) {
            speedMul *= ToolSupport.speedMultiplier(job.strategy(), actor.customTool(), toolCfg);
        }
        int effectiveIntervalTicks = Math.max(1, (int) Math.round(baseIntervalTicks / Math.max(0.1, speedMul)));
        int effectiveRange = (lv != null ? lv.range() : 1) + UpgradeModuleService.extraRange(snap);
        boolean supportsTool = toolCfg.enabled() && ToolSupport.supportsTool(job, toolCfg);
        String intervalSec = formatSeconds(effectiveIntervalTicks);

        // Estimate total sellable worth in storage for storage.yml summary
        double totalWorth = 0.0;
        for (MinionStorageEntry entry : snap.storage()) {
            double unit = runtime.worth().unitPrice(entry.prototype(), viewer);
            if (unit > 0.0) {
                totalWorth += unit * entry.amount();
            }
        }

        // Resolve display labels for current skin and particle
        String skinDisplay = defaultLbl;
        if (snap.skinId() != null && !snap.skinId().isBlank()) {
            var skinEntry = runtime.config().skinEntries().get(snap.skinId().toLowerCase(Locale.ROOT));
            skinDisplay = skinEntry != null ? skinEntry.displayName() : snap.skinId();
        }
        String particleDisplay = defaultLbl;
        if (snap.settings().selectedParticle() != null && !snap.settings().selectedParticle().isBlank()) {
            var pEntry = runtime.config().cosmetics().findParticle(snap.settings().selectedParticle());
            particleDisplay = pEntry != null ? pEntry.effectiveDisplayName() : snap.settings().selectedParticle();
        }

        long now = System.currentTimeMillis();
        int activeModules = 0;
        for (MinionUpgradeEntry u : snap.upgrades()) {
            if (!u.isExpired(now)) {
                activeModules++;
            }
        }
        int maxJobLevel = job != null ? job.maxLevel() : snap.level();
        int unlockedSlots = UpgradeModuleService.unlockedSlotCount(snap.level());

        // Build upgrade diff + appearance evolution preview lore
        List<String> upgradeDiff = buildUpgradeDiffLines(runtime, msgs, locale, lv, nextLv, snap.level());
        boolean nextEvolved = nextLv != null && nextLv.appearance() != null && nextLv.appearance().evolvedAtThisLevel();

        vars.var("id", snap.id().toString())
            .var("name", snap.displayName())
            .var("owner", snap.ownerName())
            .var("job", snap.jobId())
            .var("job_name", job != null ? job.translatedName() : snap.jobId())
            .var("level", snap.level())
            .var("max_level", maxJobLevel)
            .var("has_next_level", nextLv != null)
            .var("next_level", nextLv != null ? nextLv.level() : maxJobLevel)
            .var("next_evolved", nextEvolved)
            .parsedVar("status", status)
            .var("stat", snap.stats())
            .var("stat_formatted", runtime.config().formatCompactLong(snap.stats()))
            .var("exp", snap.exp())
            .var("hunger", snap.hunger())
            .var("max_hunger", snap.maxHunger())
            .var("hunger_disabled", gameplay.disableHunger())
            .var("items", snap.totalStoredItems())
            .var("items_formatted", runtime.config().formatCompactLong(snap.totalStoredItems()))
            .var("max_items", snap.maxStorageItems())
            .var("max_items_formatted", runtime.config().formatCompactLong(snap.maxStorageItems()))
            .var("total_worth", runtime.config().formatMoney(totalWorth))
            .var("facing", facingLabel)
            .var("world", snap.position().world())
            .var("x", snap.position().x())
            .var("y", snap.position().y())
            .var("z", snap.position().z())
            .parsedVar("chest", chestText)
            .var("has_linked_chest", snap.linkedChest() != null)
            .var("upgrade_price", nextPrice)
            .var("is_high_cost", nextLv != null && isHighCost(runtime, nextLv.upgradePrice()))
            .var("feed_price", feedMoney)
            .var("teleport_price", tpMoney)
            .var("interval", effectiveIntervalTicks)
            .var("interval_sec", intervalSec)
            .var("range", effectiveRange)
            .var("working_enabled", snap.settings().working())
            .var("hologram_enabled", snap.settings().hologramEnabled())
            .var("particle_enabled", snap.settings().particleEnabled())
            .var("storage_enabled", snap.settings().storageEnabled())
            .var("supports_tool", supportsTool)
            .var("active_modules", activeModules)
            .var("unlocked_slots", unlockedSlots)
            .var("max_slots", UpgradeModuleService.maxSlots())
            .var("hologram", snap.settings().hologramEnabled() ? enabledLbl : disabledLbl)
            .var("particle", snap.settings().particleEnabled() ? enabledLbl : disabledLbl)
            .parsedVar("particle_type", particleDisplay)
            .var("storage_state", snap.settings().storageEnabled() ? enabledLbl : disabledLbl)
            .parsedVar("skin", skinDisplay)
            .var("trusted_count", snap.trustedPlayers().size())
            .loreVar("upgrade_diff", upgradeDiff);

        for (int s = 0; s < 6; s++) {
            int unlockLvl = UpgradeModuleService.minUnlockLevelForSlot(s, maxJobLevel);
            vars.parsedVar("slot_" + s, formatUpgradeSlot(msgs, locale, snap, s, unlockLvl))
                .var("slot_" + s + "_state", upgradeSlotState(snap, s))
                .var("slot_" + s + "_unlock_lvl", unlockLvl);
        }
    }

    private static List<String> buildUpgradeDiffLines(
            MinionRuntime runtime,
            MessageBundle msgs,
            Locale locale,
            @Nullable JobSpec.JobLevelSpec cur,
            @Nullable JobSpec.JobLevelSpec next,
            int currentLevel
    ) {
        if (cur == null || next == null) {
            String maxLine = msgs.raw(locale, "ui-labels.upgrade-diff-max");
            return maxLine.isEmpty() ? List.of() : List.of(maxLine);
        }
        List<String> lines = new ArrayList<>(6);
        if (next.actionIntervalTicks() != cur.actionIntervalTicks()) {
            String tpl = msgs.raw(locale, "ui-labels.upgrade-diff-interval");
            if (!tpl.isEmpty()) {
                lines.add(tpl.replace("{cur}", formatSeconds(cur.actionIntervalTicks()))
                    .replace("{next}", formatSeconds(next.actionIntervalTicks())));
            }
        }
        if (next.maxStorage() != cur.maxStorage()) {
            String tpl = msgs.raw(locale, "ui-labels.upgrade-diff-storage");
            if (!tpl.isEmpty()) {
                lines.add(tpl.replace("{cur}", runtime.config().formatCompactLong(cur.maxStorage()))
                    .replace("{next}", runtime.config().formatCompactLong(next.maxStorage())));
            }
        }
        if (next.range() != cur.range()) {
            String tpl = msgs.raw(locale, "ui-labels.upgrade-diff-range");
            if (!tpl.isEmpty()) {
                lines.add(tpl.replace("{cur}", String.valueOf(cur.range()))
                    .replace("{next}", String.valueOf(next.range())));
            }
        }
        int curSlots = UpgradeModuleService.unlockedSlotCount(currentLevel);
        int nextSlots = UpgradeModuleService.unlockedSlotCount(next.level());
        if (nextSlots > curSlots) {
            String tpl = msgs.raw(locale, "ui-labels.upgrade-diff-slot");
            if (!tpl.isEmpty()) {
                lines.add(tpl.replace("{slot}", String.valueOf(nextSlots)));
            }
        }
        if (next.smeltAbility() && !cur.smeltAbility()) {
            addIfNotEmpty(lines, msgs.raw(locale, "ui-labels.upgrade-diff-smelt"));
        }
        if (next.sellAbility() && !cur.sellAbility()) {
            addIfNotEmpty(lines, msgs.raw(locale, "ui-labels.upgrade-diff-sell"));
        }
        if (next.autoSmelt() && !cur.autoSmelt()) {
            addIfNotEmpty(lines, msgs.raw(locale, "ui-labels.upgrade-diff-auto-smelt"));
        }
        if (next.autoSell() && !cur.autoSell()) {
            addIfNotEmpty(lines, msgs.raw(locale, "ui-labels.upgrade-diff-auto-sell"));
        }
        if (next.appearance() != null && next.appearance().evolvedAtThisLevel()) {
            addIfNotEmpty(lines, msgs.raw(locale, "ui-labels.upgrade-diff-evolution"));
        }
        return lines;
    }

    private static void addIfNotEmpty(List<String> out, String line) {
        if (line != null && !line.isEmpty()) {
            out.add(line);
        }
    }

    static void populateSnapshotEntry(MinionRuntime runtime, Locale locale, MinionSnapshot snap, EntryData.Builder entry) {
        var job = runtime.config().job(snap.jobId());
        var lv = job != null ? job.levelConfig(snap.level()) : null;
        var nextLv = job != null ? job.nextLevelConfig(snap.level()) : null;
        MessageBundle msgs = runtime.config().messages();
        var gameplay = runtime.config().main().gameplay();
        String maxLabel = msgs.raw(locale, "ui-labels.max");
        if (maxLabel.isEmpty()) maxLabel = "MAX";

        String status = !snap.settings().working()
            ? msgs.raw(locale, "ui-labels.status-paused")
            : (!gameplay.disableHunger() && snap.hunger() <= 0
            ? msgs.raw(locale, "ui-labels.status-hungry")
            : msgs.raw(locale, "ui-labels.status-working"));

        String tpMoney = runtime.config().formatMoney(gameplay.teleportPrice());
        String nextPrice = nextLv != null ? runtime.config().formatMoney(nextLv.upgradePrice()) : maxLabel;
        String feedMoney = job != null ? runtime.config().formatMoney(job.feedMoneyPrice()) : "0";
        String facingLabel = localizeFacing(msgs, locale, snap.facing());

        entry.var("id", snap.id().toString())
            .var("name", snap.displayName())
            .var("owner", snap.ownerName())
            .var("job", snap.jobId())
            .var("job_name", job != null ? job.translatedName() : snap.jobId())
            .var("level", snap.level())
            .var("max_level", job != null ? job.maxLevel() : snap.level())
            .parsedVar("status", status)
            .var("stat", snap.stats())
            .var("stat_formatted", runtime.config().formatCompactLong(snap.stats()))
            .var("exp", snap.exp())
            .var("hunger", snap.hunger())
            .var("max_hunger", snap.maxHunger())
            .var("items", snap.totalStoredItems())
            .var("items_formatted", runtime.config().formatCompactLong(snap.totalStoredItems()))
            .var("max_items", snap.maxStorageItems())
            .var("max_items_formatted", runtime.config().formatCompactLong(snap.maxStorageItems()))
            .var("facing", facingLabel)
            .var("world", snap.position().world())
            .var("x", snap.position().x())
            .var("y", snap.position().y())
            .var("z", snap.position().z())
            .var("upgrade_price", nextPrice)
            .var("feed_price", feedMoney)
            .var("teleport_price", tpMoney)
            .var("interval", lv != null ? lv.actionIntervalTicks() : 20)
            .var("range", (lv != null ? lv.range() : 1) + UpgradeModuleService.extraRange(snap));
    }

    private static String formatUpgradeSlot(
            MessageBundle msgs,
            Locale locale,
            MinionSnapshot snap,
            int slotIndex,
            int unlockLevel
    ) {
        int unlocked = UpgradeModuleService.unlockedSlotCount(snap.level());
        if (slotIndex >= unlocked) {
            return msgs.raw(locale, "ui-labels.slot-locked")
                .replace("{level}", String.valueOf(unlockLevel));
        }
        long now = System.currentTimeMillis();
        for (MinionUpgradeEntry entry : snap.upgrades()) {
            if (entry.slotIndex() != slotIndex || entry.isExpired(now)) {
                continue;
            }
            UpgradeModuleService.ModuleSpec spec = UpgradeModuleService.find(entry.moduleId());
            String label = spec != null ? spec.displayName() : entry.moduleId();
            if (entry.isTimed()) {
                long remSec = Math.max(0L, (entry.expireAt() - now) / 1000L);
                String remain;
                if (remSec >= 3600L) {
                    long hours = remSec / 3600L;
                    long mins = (remSec % 3600L) / 60L;
                    remain = msgs.raw(locale, "ui-labels.time-hour-min")
                        .replace("{hour}", String.valueOf(hours))
                        .replace("{min}", String.valueOf(mins));
                } else if (remSec >= 60L) {
                    remain = msgs.raw(locale, "ui-labels.time-min-sec")
                        .replace("{min}", String.valueOf(remSec / 60L))
                        .replace("{sec}", String.valueOf(remSec % 60L));
                } else {
                    remain = msgs.raw(locale, "ui-labels.time-sec")
                        .replace("{sec}", String.valueOf(remSec));
                }
                return msgs.raw(locale, "ui-labels.slot-timed")
                    .replace("{module}", label)
                    .replace("{remain}", remain);
            }
            return msgs.raw(locale, "ui-labels.slot-installed").replace("{module}", label);
        }
        return msgs.raw(locale, "ui-labels.slot-empty");
    }

    private static String upgradeSlotState(MinionSnapshot snap, int slotIndex) {
        if (slotIndex >= UpgradeModuleService.maxSlots()) {
            return "disabled";
        }
        int unlocked = UpgradeModuleService.unlockedSlotCount(snap.level());
        if (slotIndex >= unlocked) {
            return "locked";
        }
        long now = System.currentTimeMillis();
        for (MinionUpgradeEntry entry : snap.upgrades()) {
            if (entry.slotIndex() == slotIndex && !entry.isExpired(now)) {
                return "installed";
            }
        }
        return "empty";
    }

    static String localizeFacing(MessageBundle msgs, Locale locale, com.aether.minions.api.model.MinionFacing facing) {
        if (facing == null) {
            return "";
        }
        String localized = msgs.raw(locale, "ui-labels.facing-" + facing.name().toLowerCase(Locale.ROOT));
        return localized.isEmpty() ? facing.name() : localized;
    }

    static String formatSeconds(int ticks) {
        double sec = ticks / 20.0;
        if (Math.abs(sec - Math.rint(sec)) < 0.001) {
            return String.valueOf((long) Math.rint(sec));
        }
        return String.format(Locale.ROOT, "%.1f", sec);
    }
}
