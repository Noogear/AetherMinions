package com.aether.minions.gui;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.event.MinionPickupEvent;
import com.aether.minions.api.model.MinionLogEntry;
import com.aether.minions.api.model.MinionLogType;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.gui.menu.MenuSession;
import com.aether.gui.item.GuiItemSpec;
import com.aether.gui.item.GuiItems;
import com.aether.gui.menu.MenuAction;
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
 * Skins and particles cosmetic selection menus extracted from {@link SparrowMenuEngine}.
 */
final class MinionCosmeticMenus {

    private MinionCosmeticMenus() {
    }

    static void openSkinsMenu(SparrowMenuEngine engine, MinionRuntime runtime, Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MenuSpec layout = MenuSpec.orFallback(runtime.config().menu("skins"), "skins", "<#47D4FF>皮肤外观商店", MenuSupport.DEFAULT_CLICK_THROTTLE_MS, Material.GRAY_STAINED_GLASS_PANE, List.of("#########", "#.......#", "#.......#", "##R<#>#B#"));
        int pageSize = Math.max(1, layout.countSymbol('.'));
        List<Map.Entry<String, SkinsConfig.SkinEntry>> skins = List.copyOf(runtime.config().skinEntries().entrySet());
        Page<Map.Entry<String, SkinsConfig.SkinEntry>> page = Page.of(skins, pageSize);

        var pane = MenuAction.createPaneBuilder(layout, MenuSupport.SHARED_CACHE, Material.GRAY_STAINED_GLASS_PANE, MenuSupport.DEFAULT_FALLBACK_ROWS);
        pane.addIngredient('.', page, entry -> {
            String skinId = entry.getKey();
            SkinsConfig.SkinEntry skin = entry.getValue();
            boolean unlocked = runtime.limits().hasPermission(player, skin.permission());
            GuiItemSpec guiSpec = skin.icon();
            return Element.item(Item.builder()
                .setItemProviderConstant(GuiItems.fromSpec(
                    guiSpec,
                    Material.ARMOR_STAND,
                    GuiItems.mm(skin.displayName()),
                    List.of(GuiItems.mm("<gray>模型: " + skin.modelType().name())),
                    false,
                    player,
                    MessageBundle.unparsed("skin", skin.displayName()),
                    MessageBundle.unparsed("status", unlocked ? "已解锁" : "未解锁")
                ))
                .addClickHandler(click -> {
                    if (!unlocked) {
                        runtime.config().messages().send(player, "setting.skin-invalid");
                        runtime.config().sounds().play(player, "error");
                        return;
                    }
                    actor.shard().execute(() -> actor.applySkin(player.getUniqueId(), player.getName(), skinId));
                    runtime.config().messages().send(player, "setting.skin-changed", MessageBundle.unparsed("skin", skin.displayName()));
                    runtime.config().sounds().play(player, "ui-click");
                })
                .build());
        });

        MenuSession session = new MenuSession("skins", new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[0], Map.of("actor", actor, "page", page));
        MenuAction.bindStandardNavigation(pane, layout, player, page, engine.menuRegistry, session, java.util.Set.of(), MenuSupport.DEFAULT_CLICK_THROTTLE_MS);
        MenuAction.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.primaryTitle()), pane.build(), layout, session, engine.menuRegistry, null);
    }

    static void openParticlesMenu(SparrowMenuEngine engine, MinionRuntime runtime, Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MenuSpec layout = MenuSpec.orFallback(runtime.config().menu("particles"), "particles", "<#47D4FF>粒子特效选择", MenuSupport.DEFAULT_CLICK_THROTTLE_MS, Material.GRAY_STAINED_GLASS_PANE, List.of("#########", "#.......#", "#.......#", "####B####"));
        int pageSize = Math.max(1, layout.countSymbol('.'));
        Page<String> page = Page.of(SparrowMenuEngine.PRESET_PARTICLES, pageSize);

        GuiItemSpec template = layout.iconDisplay('.');

        var pane = MenuAction.createPaneBuilder(layout, MenuSupport.SHARED_CACHE, Material.GRAY_STAINED_GLASS_PANE, MenuSupport.DEFAULT_FALLBACK_ROWS);
        pane.addIngredient('.', page, particleName -> Element.item(Item.builder()
            .setItemProviderConstant(GuiItems.fromSpec(
                template,
                Material.BLAZE_POWDER,
                GuiItems.mm("<aqua>" + particleName),
                List.of(GuiItems.mm("<gray>点击切换为该工作粒子特效")),
                false,
                player,
                MessageBundle.unparsed("particle", particleName)
            ))
            .addClickHandler(click -> {
                actor.shard().execute(() -> actor.setParticle(particleName));
                runtime.config().messages().send(player, "setting.particle-changed", MessageBundle.unparsed("particle", particleName));
                runtime.config().sounds().play(player, "ui-click");
            })
            .build()));

        MenuSession session = new MenuSession("particles", new net.kyori.adventure.text.minimessage.tag.resolver.TagResolver[0], Map.of("actor", actor, "page", page));
        MenuAction.bindStandardNavigation(pane, layout, player, page, engine.menuRegistry, session, java.util.Set.of(), MenuSupport.DEFAULT_CLICK_THROTTLE_MS);
        MenuAction.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.primaryTitle()), pane.build(), layout, session, engine.menuRegistry, null);
    }

}
