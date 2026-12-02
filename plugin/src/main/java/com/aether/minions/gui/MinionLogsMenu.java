package com.aether.minions.gui;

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

import com.aether.minions.api.model.MinionLogEntry;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuSession;
import com.aether.gui.item.GuiItemSpec;
import com.aether.gui.item.GuiItems;
import com.aether.gui.menu.MenuAction;
import com.aether.gui.menu.MenuSpec;
import com.aether.config.paper.MessageBundle;
import com.aether.minions.runtime.MinionRuntime;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * Paginated audit logs menu extracted from {@link SparrowMenuEngine}.
 */
final class MinionLogsMenu {

    private static final DateTimeFormatter LOG_TIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private MinionLogsMenu() {
    }

    static void open(MenuRegistry registry, MinionRuntime runtime, Player player, boolean allServer, @Nullable Window parent) {
        MenuSpec layout = MenuSpec.orFallback(runtime.config().menu("logs"), "logs", "<#47D4FF>工偶操作审计日志", MenuSupport.DEFAULT_CLICK_THROTTLE_MS, Material.GRAY_STAINED_GLASS_PANE, List.of("#########", "#.......#", "#.......#", "#.......#", "###<#>#B#"));
        int pageSize = Math.max(1, layout.countSymbol('.'));
        Page<MinionLogEntry> page = Page.async(
            runtime.ioExecutor(),
            pageIndex -> allServer
                ? runtime.storage().queryAllLogsSync(pageIndex, pageSize)
                : runtime.storage().queryLogsByOwnerSync(player.getUniqueId(), pageIndex, pageSize),
            () -> allServer
                ? runtime.storage().countAllLogsSync()
                : runtime.storage().countLogsByOwnerSync(player.getUniqueId())
        );

        GuiItemSpec template = layout.iconDisplay('.');

        var pane = MenuAction.createPaneBuilder(layout, MenuSupport.SHARED_CACHE, Material.GRAY_STAINED_GLASS_PANE, MenuSupport.DEFAULT_FALLBACK_ROWS);
        pane.addIngredient('.', page, log -> Element.item(Item.simple(GuiItems.fromSpec(
            template,
            Material.PAPER,
            GuiItems.mm("<aqua>" + log.logType().name() + " <gray>- " + log.actorName()),
            List.of(
                GuiItems.mm("<gray>详情: <white>" + (log.detail() != null ? log.detail() : "-")),
                GuiItems.mm("<gray>时间: <dark_gray>" + LOG_TIME_FORMAT.format(Instant.ofEpochMilli(log.timestampMs())))
            ),
            false,
            log.actorId() != null ? org.bukkit.Bukkit.getOfflinePlayer(log.actorId()) : null,
            MessageBundle.unparsed("type", log.logType().name()),
            MessageBundle.unparsed("actor", log.actorName()),
            MessageBundle.unparsed("detail", log.detail() != null ? log.detail() : "-"),
            MessageBundle.unparsed("time", LOG_TIME_FORMAT.format(Instant.ofEpochMilli(log.timestampMs())))
        ))));

        MenuSession session = new MenuSession("logs", new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[0], java.util.Map.of("page", page));
        MenuAction.bindStandardNavigation(pane, layout, player, page, registry, session, java.util.Set.of(), MenuSupport.DEFAULT_CLICK_THROTTLE_MS);
        MenuAction.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.primaryTitle()), pane.build(), layout, session, registry, null);
    }
}
