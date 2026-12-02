package com.aether.minions.gui;

import com.aether.common.format.NumberFormatUtil;
import com.aether.config.paper.MessageBundle;
import com.aether.gui.item.GuiItemSpec;
import com.aether.gui.item.GuiItems;
import com.aether.gui.menu.GuiSharedCache;
import com.aether.gui.menu.MenuAction;
import com.aether.gui.menu.MenuIconSpec;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuSession;
import com.aether.gui.menu.MenuSpec;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.runtime.MinionRuntime;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.Structure;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.state.MutableSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.NormalWindow;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.window.WindowSession;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Shared SparrowUI helpers: declarative {@link MenuSpec} pane wiring,
 * shard-to-signal live bindings, and paginated navigation controls.
 */
final class MenuSupport {

    static final long DEFAULT_CLICK_THROTTLE_MS = 100L;
    static final List<String> DEFAULT_FALLBACK_ROWS = List.of("#########", "#.......#", "#.......#", "#########");
    static final GuiSharedCache SHARED_CACHE = new GuiSharedCache();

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
                    viewer.getScheduler().run(runtime.plugin(), t -> signal.set(snap), null);
                }
            };
            builder.addOpenHandler(w -> reactiveActor.addSnapshotListener(listener));
            builder.addCloseHandler((w, reason) -> reactiveActor.removeSnapshotListener(listener));
        };
    }

    static TagResolver[] snapshotResolvers(MinionRuntime runtime, MinionSnapshot snap) {
        var job = runtime.config().job(snap.jobId());
        var lv = job != null ? job.levelConfig(snap.level()) : null;
        var nextLv = job != null ? job.nextLevelConfig(snap.level()) : null;
        var msgs = runtime.config().messages();
        String fmt = runtime.config().main().gameplay().numberFormat();

        String status = !snap.settings().working()
                ? msgs.raw("ui-labels.status-paused")
                : (!runtime.config().main().gameplay().disableHunger() && snap.hunger() <= 0
                ? msgs.raw("ui-labels.status-hungry")
                : msgs.raw("ui-labels.status-working"));

        String chestText = snap.linkedChest() != null
                ? snap.linkedChest().x() + ", " + snap.linkedChest().y() + ", " + snap.linkedChest().z()
                : msgs.raw("ui-labels.no-linked-chest");

        String nextPrice = nextLv != null ? NumberFormatUtil.formatPattern(nextLv.upgradePrice(), fmt) : "MAX";
        String feedMoney = job != null ? NumberFormatUtil.formatPattern(job.feedMoneyPrice(), fmt) : "0";
        String tpMoney = NumberFormatUtil.formatPattern(runtime.config().main().gameplay().teleportPrice(), fmt);

        return new TagResolver[]{
                MessageBundle.unparsed("id", snap.id().toString()),
                MessageBundle.unparsed("name", snap.displayName()),
                MessageBundle.unparsed("owner", snap.ownerName()),
                MessageBundle.unparsed("job", job != null ? job.translatedName() : snap.jobId()),
                MessageBundle.unparsed("job_name", job != null ? job.translatedName() : snap.jobId()),
                MessageBundle.unparsed("level", String.valueOf(snap.level())),
                MessageBundle.unparsed("max_level", String.valueOf(job != null ? job.maxLevel() : snap.level())),
                MessageBundle.parsed("status", status),
                MessageBundle.unparsed("stat", String.valueOf(snap.stats())),
                MessageBundle.unparsed("exp", String.valueOf(snap.exp())),
                MessageBundle.unparsed("hunger", String.valueOf(snap.hunger())),
                MessageBundle.unparsed("max_hunger", String.valueOf(snap.maxHunger())),
                MessageBundle.unparsed("items", String.valueOf(snap.totalStoredItems())),
                MessageBundle.unparsed("max_items", String.valueOf(snap.maxStorageItems())),
                MessageBundle.unparsed("facing", snap.facing().name()),
                MessageBundle.unparsed("world", snap.position().world()),
                MessageBundle.unparsed("x", String.valueOf(snap.position().x())),
                MessageBundle.unparsed("y", String.valueOf(snap.position().y())),
                MessageBundle.unparsed("z", String.valueOf(snap.position().z())),
                MessageBundle.parsed("chest", chestText),
                MessageBundle.unparsed("upgrade_price", nextPrice),
                MessageBundle.unparsed("feed_price", feedMoney),
                MessageBundle.unparsed("teleport_price", tpMoney),
                MessageBundle.unparsed("interval", lv != null ? String.valueOf(lv.actionIntervalTicks()) : "20"),
                MessageBundle.unparsed("range", lv != null ? String.valueOf(lv.range()) : "1"),
                MessageBundle.unparsed("hologram", snap.settings().hologramEnabled() ? "开启" : "关闭"),
                MessageBundle.unparsed("particle", snap.settings().particleEnabled() ? "开启" : "关闭"),
                MessageBundle.unparsed("particle_type", snap.settings().selectedParticle() != null ? snap.settings().selectedParticle() : "默认"),
                MessageBundle.unparsed("storage_state", snap.settings().storageEnabled() ? "开启" : "关闭"),
                MessageBundle.unparsed("skin", snap.skinId() != null ? snap.skinId() : "默认"),
                MessageBundle.unparsed("trusted_count", String.valueOf(snap.trustedPlayers().size()))
        };
    }
}
