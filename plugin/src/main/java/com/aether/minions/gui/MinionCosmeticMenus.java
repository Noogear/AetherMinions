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
 * Skins and particles cosmetic selection menus extracted from {@link SparrowMenuEngine}.
 */
final class MinionCosmeticMenus {

    private MinionCosmeticMenus() {
    }

    static void openSkinsMenu(SparrowMenuEngine engine, MinionRuntime runtime, Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "skins",
            "<#47D4FF>皮肤外观商店",
            "#########",
            "#.......#",
            "#.......#",
            "##R<#>#B#"
        );
        int pageSize = Math.max(1, MenuSupport.countChar(layout.patternArray(), '.'));
        List<Map.Entry<String, SkinsConfig.SkinEntry>> skins = List.copyOf(runtime.config().skinEntries().entrySet());
        Page<Map.Entry<String, SkinsConfig.SkinEntry>> page = Page.of(skins, pageSize);

        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);
        pane.addIngredient('.', page, entry -> {
            String skinId = entry.getKey();
            SkinsConfig.SkinEntry skin = entry.getValue();
            boolean unlocked = runtime.limits().hasPermission(player, skin.permission());
            ItemTemplateSpec icon = skin.icon() != null
                ? skin.icon()
                : new ItemTemplateSpec(Material.ARMOR_STAND, 0, null, Map.of(), skin.displayName(), List.of("<gray>模型: " + skin.modelType().name()), skin.playerSkin() != null ? SkinSource.parse(skin.playerSkin()) : null);
            return Element.item(Item.builder()
                .setItemProviderConstant(runtime.itemFactory().buildBukkit(
                    icon,
                    player.getUniqueId(),
                    player.getName(),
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

        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, page, btn -> {
            if ("reset-skin".equalsIgnoreCase(btn.action())) {
                return click -> {
                    actor.shard().execute(() -> actor.applySkin(player.getUniqueId(), player.getName(), null));
                    runtime.config().messages().send(player, "setting.skin-changed", MessageBundle.unparsed("skin", "默认"));
                    runtime.config().sounds().play(player, "ui-click");
                };
            }
            return click -> {};
        });
        MenuSupport.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.title()), pane.build(), runtime, null, null);
    }

    static void openParticlesMenu(SparrowMenuEngine engine, MinionRuntime runtime, Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        MenuLayoutSpec layout = MenuSupport.resolveLayout(
            runtime,
            "particles",
            "<#47D4FF>粒子特效选择",
            "#########",
            "#.......#",
            "#.......#",
            "####B####"
        );
        int pageSize = Math.max(1, MenuSupport.countChar(layout.patternArray(), '.'));
        Page<String> page = Page.of(SparrowMenuEngine.PRESET_PARTICLES, pageSize);

        ItemTemplateSpec template = layout.templateItem() != null
            ? layout.templateItem()
            : new ItemTemplateSpec(Material.BLAZE_POWDER, 0, null, Map.of(), "<aqua>{particle}", List.of("<gray>点击切换为该工作粒子特效"), null);

        var pane = MenuSupport.createPaneBuilder(layout, runtime, player);
        pane.addIngredient('.', page, particleName -> Element.item(Item.builder()
            .setItemProviderConstant(runtime.itemFactory().buildBukkit(
                template,
                player.getUniqueId(),
                player.getName(),
                MessageBundle.unparsed("particle", particleName)
            ))
            .addClickHandler(click -> {
                actor.shard().execute(() -> actor.setParticle(particleName));
                runtime.config().messages().send(player, "setting.particle-changed", MessageBundle.unparsed("particle", particleName));
                runtime.config().sounds().play(player, "ui-click");
            })
            .build()));

        MenuSupport.bindStandardNavigation(pane, layout, runtime, player, page, btn -> click -> {});
        MenuSupport.openOrNavigate(parent, player, runtime.config().messages().deserialize(layout.title()), pane.build(), runtime, null, null);
    }

}
