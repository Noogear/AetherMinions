package com.aether.minions.gui;

import com.aether.minions.api.appearance.ItemTemplateSpec;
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
import com.aether.minions.config.MenuLayoutSpec;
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

    static void open(MinionRuntime runtime, Player player, boolean allServer, @Nullable Window parent) {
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
                ? runtime.storage().queryAllLogsSync(pageIndex, pageSize)
                : runtime.storage().queryLogsByOwnerSync(player.getUniqueId(), pageIndex, pageSize),
            () -> allServer
                ? runtime.storage().countAllLogsSync()
                : runtime.storage().countLogsByOwnerSync(player.getUniqueId())
        );

        ItemTemplateSpec template = layout.templateItem() != null
            ? layout.templateItem()
            : new ItemTemplateSpec(Material.PAPER, 0, null, Map.of(), "<aqua>{type} <gray>- {actor}", List.of("<gray>详情: <white>{detail}", "<gray>时间: <dark_gray>{time}"), null);

        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);
        pane.addIngredient('.', page, log -> Element.item(Item.simple(runtime.itemFactory().buildBukkit(
            template,
            log.actorId(),
            log.actorName(),
            MessageBundle.unparsed("type", log.logType().name()),
            MessageBundle.unparsed("actor", log.actorName()),
            MessageBundle.unparsed("detail", log.detail() != null ? log.detail() : "-"),
            MessageBundle.unparsed("time", LOG_TIME_FORMAT.format(Instant.ofEpochMilli(log.timestampMs())))
        ))));

        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, page, btn -> click -> {});
        MenuSupport.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.title()), pane.build(), runtime, null, null);
    }
}
