package com.aether.minions.gui;

import com.aether.common.format.NumberFormatUtil;
import com.aether.config.paper.MessageBundle;
import com.aether.gui.menu.ContextKey;
import com.aether.gui.menu.EntryData;
import com.aether.gui.menu.MenuSession;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.api.model.MinionUpgradeEntry;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.SkinsConfig;
import com.aether.minions.job.UpgradeModuleService;
import com.aether.minions.runtime.MinionRuntime;
import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.state.MutableSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.NormalWindow;
import org.bukkit.entity.Player;

import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Typed {@link ContextKey} contracts, live {@link MinionActor} signal bindings, and localized
 * snapshot variable projection for all declarative AetherMinions menus.
 */
final class MenuSupport {

    static final ContextKey<MinionActor> MINION_ACTOR = ContextKey.of("actor", MinionActor.class);
    static final ContextKey<UUID> MINION_ID = ContextKey.of("minion_id", UUID.class);
    @SuppressWarnings({"unchecked", "rawtypes"})
    static final ContextKey<MutableSignal<MinionSnapshot>> MINION_SIGNAL =
        (ContextKey) ContextKey.of("minion_signal", MutableSignal.class);
    static final ContextKey<JobSpec> SHOP_JOB = ContextKey.of("job_spec", JobSpec.class);
    static final ContextKey<MinionStorageEntry> STORAGE_ENTRY = ContextKey.of("storage_entry", MinionStorageEntry.class);
    static final ContextKey<UUID> TRUSTED_ID = ContextKey.of("trusted_id", UUID.class);
    static final ContextKey<String> TRUSTED_NAME = ContextKey.of("trusted_name", String.class);
    static final ContextKey<String> SKIN_ID = ContextKey.of("skin_id", String.class);
    static final ContextKey<SkinsConfig.SkinEntry> SKIN_ENTRY = ContextKey.of("skin_entry", SkinsConfig.SkinEntry.class);
    static final ContextKey<Boolean> SKIN_UNLOCKED = ContextKey.of("skin_unlocked", Boolean.class);
    static final ContextKey<String> PARTICLE_NAME = ContextKey.of("particle_name", String.class);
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
        MinionSnapshot initial = actor.snapshot();
        MutableSignal<MinionSnapshot> signal = Signal.of(initial, (a, b) -> a.revision() == b.revision());
        return MenuSession.builder()
            .contextTag(contextTag)
            .attr(MINION_ACTOR, actor)
            .attr(MINION_ID, actor.id())
            .attr(MINION_SIGNAL, signal)
            .var("job", initial.jobId())
            .var("strategy", actor.strategy().id())
            .signal(signal)
            .liveVars((p, vars) -> populateSnapshotVars(runtime, p.locale(), signal.get(), vars))
            .windowCustomizer(bindActorSignal(runtime, viewer, actor, signal))
            .build();
    }

    static void populateSnapshotVars(MinionRuntime runtime, Locale locale, MinionSnapshot snap, MenuSession.VarSink vars) {
        var job = runtime.config().job(snap.jobId());
        var lv = job != null ? job.levelConfig(snap.level()) : null;
        var nextLv = job != null ? job.nextLevelConfig(snap.level()) : null;
        MessageBundle msgs = runtime.config().messages();
        String fmt = runtime.config().main().gameplay().numberFormat();

        String status = !snap.settings().working()
            ? msgs.raw(locale, "ui-labels.status-paused")
            : (!runtime.config().main().gameplay().disableHunger() && snap.hunger() <= 0
            ? msgs.raw(locale, "ui-labels.status-hungry")
            : msgs.raw(locale, "ui-labels.status-working"));

        String chestText = snap.linkedChest() != null
            ? snap.linkedChest().x() + ", " + snap.linkedChest().y() + ", " + snap.linkedChest().z()
            : msgs.raw(locale, "ui-labels.no-linked-chest");

        String nextPrice = nextLv != null ? NumberFormatUtil.formatPattern(nextLv.upgradePrice(), fmt) : "MAX";
        String feedMoney = job != null ? NumberFormatUtil.formatPattern(job.feedMoneyPrice(), fmt) : "0";
        String tpMoney = NumberFormatUtil.formatPattern(runtime.config().main().gameplay().teleportPrice(), fmt);
        String enabledLbl = msgs.raw(locale, "ui-labels.state-enabled");
        String disabledLbl = msgs.raw(locale, "ui-labels.state-disabled");
        String defaultLbl = msgs.raw(locale, "ui-labels.state-default");

        vars.var("id", snap.id().toString())
            .var("name", snap.displayName())
            .var("owner", snap.ownerName())
            .var("job", snap.jobId())
            .var("job_name", job != null ? job.translatedName() : snap.jobId())
            .var("level", snap.level())
            .var("max_level", job != null ? job.maxLevel() : snap.level())
            .parsedVar("status", status)
            .var("stat", snap.stats())
            .var("exp", snap.exp())
            .var("hunger", snap.hunger())
            .var("max_hunger", snap.maxHunger())
            .var("items", snap.totalStoredItems())
            .var("max_items", snap.maxStorageItems())
            .var("facing", snap.facing().name())
            .var("world", snap.position().world())
            .var("x", snap.position().x())
            .var("y", snap.position().y())
            .var("z", snap.position().z())
            .parsedVar("chest", chestText)
            .var("upgrade_price", nextPrice)
            .var("feed_price", feedMoney)
            .var("teleport_price", tpMoney)
            .var("interval", lv != null ? lv.actionIntervalTicks() : 20)
            .var("range", lv != null ? lv.range() : 1)
            .var("hologram", snap.settings().hologramEnabled() ? enabledLbl : disabledLbl)
            .var("particle", snap.settings().particleEnabled() ? enabledLbl : disabledLbl)
            .var("particle_type", snap.settings().selectedParticle() != null ? snap.settings().selectedParticle() : defaultLbl)
            .var("storage_state", snap.settings().storageEnabled() ? enabledLbl : disabledLbl)
            .var("skin", snap.skinId() != null ? snap.skinId() : defaultLbl)
            .var("trusted_count", snap.trustedPlayers().size())
            .parsedVar("slot_0", formatUpgradeSlot(msgs, locale, snap, 0))
            .parsedVar("slot_1", formatUpgradeSlot(msgs, locale, snap, 1))
            .parsedVar("slot_2", formatUpgradeSlot(msgs, locale, snap, 2));
    }

    static void populateSnapshotEntry(MinionRuntime runtime, Locale locale, MinionSnapshot snap, EntryData.Builder entry) {
        var job = runtime.config().job(snap.jobId());
        var lv = job != null ? job.levelConfig(snap.level()) : null;
        var nextLv = job != null ? job.nextLevelConfig(snap.level()) : null;
        MessageBundle msgs = runtime.config().messages();
        String fmt = runtime.config().main().gameplay().numberFormat();

        String status = !snap.settings().working()
            ? msgs.raw(locale, "ui-labels.status-paused")
            : (!runtime.config().main().gameplay().disableHunger() && snap.hunger() <= 0
            ? msgs.raw(locale, "ui-labels.status-hungry")
            : msgs.raw(locale, "ui-labels.status-working"));

        String tpMoney = NumberFormatUtil.formatPattern(runtime.config().main().gameplay().teleportPrice(), fmt);
        String nextPrice = nextLv != null ? NumberFormatUtil.formatPattern(nextLv.upgradePrice(), fmt) : "MAX";
        String feedMoney = job != null ? NumberFormatUtil.formatPattern(job.feedMoneyPrice(), fmt) : "0";

        entry.var("id", snap.id().toString())
            .var("name", snap.displayName())
            .var("owner", snap.ownerName())
            .var("job", snap.jobId())
            .var("job_name", job != null ? job.translatedName() : snap.jobId())
            .var("level", snap.level())
            .var("max_level", job != null ? job.maxLevel() : snap.level())
            .parsedVar("status", status)
            .var("stat", snap.stats())
            .var("exp", snap.exp())
            .var("hunger", snap.hunger())
            .var("max_hunger", snap.maxHunger())
            .var("items", snap.totalStoredItems())
            .var("max_items", snap.maxStorageItems())
            .var("facing", snap.facing().name())
            .var("world", snap.position().world())
            .var("x", snap.position().x())
            .var("y", snap.position().y())
            .var("z", snap.position().z())
            .var("upgrade_price", nextPrice)
            .var("feed_price", feedMoney)
            .var("teleport_price", tpMoney)
            .var("interval", lv != null ? lv.actionIntervalTicks() : 20)
            .var("range", lv != null ? lv.range() : 1);
    }

    private static String formatUpgradeSlot(MessageBundle msgs, Locale locale, MinionSnapshot snap, int slotIndex) {
        int unlocked = UpgradeModuleService.unlockedSlotCount(snap.level());
        if (slotIndex >= unlocked) {
            return msgs.raw(locale, "ui-labels.slot-locked");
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
                String remain = remSec >= 60L
                    ? msgs.raw(locale, "ui-labels.time-min-sec")
                        .replace("{min}", String.valueOf(remSec / 60L))
                        .replace("{sec}", String.valueOf(remSec % 60L))
                    : msgs.raw(locale, "ui-labels.time-sec")
                        .replace("{sec}", String.valueOf(remSec));
                return msgs.raw(locale, "ui-labels.slot-timed")
                    .replace("{module}", label)
                    .replace("{remain}", remain);
            }
            return msgs.raw(locale, "ui-labels.slot-installed").replace("{module}", label);
        }
        return msgs.raw(locale, "ui-labels.slot-empty");
    }
}
