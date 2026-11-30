package com.aether.minions.gui;

import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.appearance.ItemTemplateSpec;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.config.MenuLayoutSpec;
import com.aether.config.paper.MessageBundle;
import com.aether.gui.menu.MenuAction;
import com.aether.gui.menu.MenuIconSpec;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuSession;
import com.aether.gui.menu.MenuSpec;
import com.aether.minions.runtime.MinionRuntime;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.item.ItemBuilder;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.item.guard.ItemGuards;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.state.MutableSignal;
import net.momirealms.sparrow.ui.state.Signal;
import net.momirealms.sparrow.ui.window.AnvilWindow;
import net.momirealms.sparrow.ui.window.NormalWindow;
import net.momirealms.sparrow.ui.window.Window;
import net.momirealms.sparrow.ui.window.WindowSession;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.text.DecimalFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Shared SparrowUI helpers: declarative {@link MenuLayoutSpec} pane wiring,
 * shard-to-signal live bindings, paginated nav controls, Anvil input dialogs, and Folia-safe item grants.
 */
final class MenuSupport {

    static final long DEFAULT_CLICK_THROTTLE_MS = 100L;
    private static final java.util.concurrent.ConcurrentHashMap<ItemTemplateSpec, Item> STATIC_FILLER_CACHE =
        new java.util.concurrent.ConcurrentHashMap<>();

    static void clearStaticFillerCache() {
        STATIC_FILLER_CACHE.clear();
    }

    private MenuSupport() {
    }

    static MenuLayoutSpec resolveLayout(MinionRuntime runtime, String id, String fallbackTitle, String... defaultRows) {
        MenuLayoutSpec spec = runtime.config().menu(id);
        if (spec != null) {
            return spec;
        }
        return new MenuLayoutSpec(
            id,
            fallbackTitle,
            List.of(defaultRows),
            Map.of(),
            null,
            new ItemTemplateSpec(Material.GRAY_STAINED_GLASS_PANE, 0, null, Map.of(), " ", List.of(), null),
            null
        );
    }

    static Pane.Builder<NormalPane, ?> createPaneBuilder(MenuLayoutSpec layout, MinionRuntime runtime, Player viewer) {
        Pane.Builder<NormalPane, ?> pane = Pane.builder(layout.structure());
        if (layout.fillerItem() != null && layout.structure().contains("#") && !layout.buttons().containsKey('#')) {
            pane.addIngredient('#', resolveFillerItem(layout, runtime, viewer));
        }
        return pane;
    }

    static Item resolveFillerItem(MenuLayoutSpec layout, MinionRuntime runtime, @Nullable Player viewer) {
        ItemTemplateSpec fillerSpec = layout.fillerItem();
        if (fillerSpec == null) {
            return Item.EMPTY;
        }
        if (MenuLayoutSpec.isStrictlyStatic(fillerSpec)) {
            return STATIC_FILLER_CACHE.computeIfAbsent(fillerSpec, key ->
                Item.simple(runtime.itemFactory().buildBukkit(fillerSpec, null, ""))
            );
        }
        return Item.builder()
            .setItemProvider(ctx -> runtime.itemFactory().buildBukkit(fillerSpec, ctx.player().getUniqueId(), ctx.player().getName()))
            .build();
    }

    static void bindStandardNavigation(
        Pane.Builder<NormalPane, ?> pane,
        MenuLayoutSpec layout,
        MinionRuntime runtime,
        Player viewer,
        @Nullable Page<?> page,
        Function<MenuLayoutSpec.ButtonSpec, Consumer<ItemClick>> customActionResolver,
        TagResolver... titleResolvers
    ) {
        long throttleMs = layout.clickThrottleMs();
        MenuSpec menuSpec = layout.menuSpec();
        MenuRegistry navReg = new MenuRegistry();
        if (page != null) {
            navReg.registerAction("page:prev", (c, s) -> page.advance(-1));
            navReg.registerAction("page:next", (c, s) -> page.advance(1));
        }

        for (Map.Entry<Character, MenuLayoutSpec.ButtonSpec> entry : layout.buttons().entrySet()) {
            char sym = entry.getKey();
            MenuLayoutSpec.ButtonSpec btn = entry.getValue();
            if (btn.item() == null) {
                continue;
            }
            MenuIconSpec rawIcon = menuSpec != null ? menuSpec.icon(sym) : null;
            String action = btn.action() == null ? "" : btn.action().trim().toLowerCase();
            if ("prev-page".equals(action) && page != null) {
                pane.addIngredient(sym, buildPageNavButton(runtime, viewer, btn.item(), page, -1, rawIcon, navReg, throttleMs));
                continue;
            }
            if ("next-page".equals(action) && page != null) {
                pane.addIngredient(sym, buildPageNavButton(runtime, viewer, btn.item(), page, 1, rawIcon, navReg, throttleMs));
                continue;
            }
            if ("back".equals(action)) {
                ItemStack icon = runtime.itemFactory().buildBukkit(btn.item(), viewer.getUniqueId(), viewer.getName(), titleResolvers);
                pane.addIngredient(sym, Item.builder()
                    .setItemProviderConstant(icon)
                    .addClickGuard(ItemGuards.throttle(throttleMs))
                    .addClickHandler(click -> {
                        if (rawIcon != null && !rawIcon.actions().isEmpty()) {
                            MenuAction.executeIconActions(rawIcon, click, MenuSession.EMPTY, navReg);
                        } else {
                            runtime.config().sounds().play(viewer, "ui-click");
                            click.window().backOrClose();
                        }
                    }));
                continue;
            }
            if ("close".equals(action)) {
                ItemStack icon = runtime.itemFactory().buildBukkit(btn.item(), viewer.getUniqueId(), viewer.getName(), titleResolvers);
                pane.addIngredient(sym, Item.builder()
                    .setItemProviderConstant(icon)
                    .addClickGuard(ItemGuards.throttle(throttleMs))
                    .addClickHandler(click -> {
                        if (rawIcon != null && !rawIcon.actions().isEmpty()) {
                            MenuAction.executeIconActions(rawIcon, click, MenuSession.EMPTY, navReg);
                        } else {
                            runtime.config().sounds().play(viewer, "ui-click");
                            click.window().close();
                        }
                    }));
                continue;
            }
            Consumer<ItemClick> handler = customActionResolver.apply(btn);
            if (handler != null) {
                ItemStack icon = runtime.itemFactory().buildBukkit(btn.item(), viewer.getUniqueId(), viewer.getName(), titleResolvers);
                pane.addIngredient(sym, Item.builder()
                    .setItemProviderConstant(icon)
                    .addClickGuard(ItemGuards.throttle(throttleMs))
                    .addClickHandler(handler));
            } else if (rawIcon != null && !rawIcon.actions().isEmpty()) {
                ItemStack icon = runtime.itemFactory().buildBukkit(btn.item(), viewer.getUniqueId(), viewer.getName(), titleResolvers);
                pane.addIngredient(sym, Item.builder()
                    .setItemProviderConstant(icon)
                    .addClickGuard(ItemGuards.throttle(throttleMs))
                    .addClickHandler(click -> MenuAction.executeIconActions(rawIcon, click, MenuSession.EMPTY, navReg)));
            }
        }
    }

    private static ItemBuilder buildPageNavButton(
        MinionRuntime runtime,
        Player viewer,
        ItemTemplateSpec spec,
        Page<?> page,
        int delta,
        @Nullable MenuIconSpec rawIcon,
        MenuRegistry navReg,
        long throttleMs
    ) {
        return Item.builder()
            .dependsOn(page.page(), page.count())
            .addClickGuard(ItemGuards.throttle(throttleMs))
            .setItemProvider(ctx -> {
                int current = page.page().get() + 1;
                int total = Math.max(1, page.count().get());
                return runtime.itemFactory().buildBukkit(
                    spec,
                    viewer.getUniqueId(),
                    viewer.getName(),
                    MessageBundle.unparsed("page", String.valueOf(current)),
                    MessageBundle.unparsed("total_pages", String.valueOf(total))
                );
            })
            .addClickHandler(click -> {
                if (rawIcon != null && !rawIcon.actions().isEmpty()) {
                    MenuAction.executeIconActions(rawIcon, click, MenuSession.EMPTY, navReg);
                } else {
                    runtime.config().sounds().play(viewer, "ui-click");
                    page.advance(delta);
                }
            });
    }

    static ItemBuilder reactiveButton(
        MinionRuntime runtime,
        Player viewer,
        @Nullable ItemTemplateSpec spec,
        Signal<MinionSnapshot> signal,
        Function<MinionSnapshot, TagResolver[]> resolverFn,
        @Nullable Consumer<ItemClick> onClick
    ) {
        ItemTemplateSpec safeSpec = spec != null ? spec : ItemTemplateSpec.ofMaterial(Material.STONE);
        ItemBuilder builder = Item.builder()
            .dependsOn(signal)
            .setItemProvider(ctx -> runtime.itemFactory().buildBukkit(
                safeSpec,
                viewer.getUniqueId(),
                viewer.getName(),
                resolverFn.apply(signal.get())
            ));
        if (onClick != null) {
            builder.addClickHandler(onClick);
        }
        return builder;
    }

    static void openOrNavigate(
        @Nullable Window parentWindow,
        Player viewer,
        Component title,
        Pane pane,
        MinionRuntime runtime,
        @Nullable MinionActor reactiveActor,
        @Nullable MutableSignal<MinionSnapshot> signal
    ) {
        NormalWindow.Builder builder = NormalWindow.builder()
            .setTitle(title)
            .setUpperPane(pane)
            .setSessionKind(WindowSession.Kind.TREE);

        if (reactiveActor != null && signal != null) {
            Consumer<MinionSnapshot> listener = snap -> {
                if (viewer.isOnline()) {
                    viewer.getScheduler().run(runtime.plugin(), t -> signal.set(snap), null);
                }
            };
            builder.addOpenHandler(w -> reactiveActor.addSnapshotListener(listener));
            builder.addCloseHandler((w, reason) -> reactiveActor.removeSnapshotListener(listener));
        }

        if (parentWindow != null) {
            parentWindow.navigate(builder);
        } else {
            builder.open(viewer);
        }
    }

    static void openAnvilInput(
        @Nullable Window parentWindow,
        Player viewer,
        MinionRuntime runtime,
        String rawTitle,
        String initialText,
        Consumer<String> onConfirm
    ) {
        AtomicReference<String> latestInput = new AtomicReference<>(initialText != null ? initialText : "");

        ItemStack leftPaper = runtime.itemFactory().buildBukkit(
            new ItemTemplateSpec(Material.NAME_TAG, 0, null, Map.of(), "<white>" + latestInput.get(), List.of(), null),
            viewer.getUniqueId(),
            viewer.getName()
        );
        ItemStack confirmItem = runtime.itemFactory().buildBukkit(
            new ItemTemplateSpec(Material.LIME_CONCRETE, 0, null, Map.of(), "<green><bold>确认提交", List.of("<gray>点击上方输出栏确认输入内容"), null),
            viewer.getUniqueId(),
            viewer.getName()
        );

        NormalPane anvilPane = Pane.builder("lro")
            .addIngredient('l', Item.simple(leftPaper))
            .addIngredient('o', Item.builder()
                .setItemProviderConstant(confirmItem)
                .addClickHandler(click -> {
                    runtime.config().sounds().play(viewer, "ui-click");
                    String typed = click.window() instanceof AnvilWindow aw
                        ? aw.getRenameText()
                        : latestInput.get();
                    if (typed == null || typed.isBlank()) {
                        typed = latestInput.get();
                    }
                    onConfirm.accept(typed.trim());
                }))
            .build();

        AnvilWindow.Builder builder = AnvilWindow.builder()
            .setTitle(runtime.config().messages().deserialize(rawTitle))
            .setUpperPane(anvilPane)
            .setResultAlwaysValid(true)
            .setTextFieldAlwaysEnabled(true)
            .setEnchantmentCost(0)
            .setSessionKind(WindowSession.Kind.TREE)
            .addRenameHandler(text -> {
                if (text != null) {
                    latestInput.set(text);
                }
            });

        if (parentWindow != null) {
            parentWindow.navigate(builder);
        } else {
            builder.open(viewer);
        }
    }

    static TagResolver[] snapshotResolvers(MinionRuntime runtime, MinionSnapshot snap) {
        var job = runtime.config().job(snap.jobId());
        var lv = job != null ? job.levelConfig(snap.level()) : null;
        var nextLv = job != null ? job.nextLevelConfig(snap.level()) : null;
        var labels = runtime.config().uiLabels();

        String status = !snap.settings().working()
            ? labels.statusPaused()
            : (!runtime.config().main().gameplay().disableHunger() && snap.hunger() <= 0
                ? labels.statusHungry()
                : labels.statusWorking());

        String chestText = snap.linkedChest() != null
            ? snap.linkedChest().x() + ", " + snap.linkedChest().y() + ", " + snap.linkedChest().z()
            : labels.noLinkedChest();

        String nextPrice = nextLv != null ? formatMoney(runtime, nextLv.upgradePrice()) : "MAX";
        String feedMoney = job != null ? formatMoney(runtime, job.feedMoneyPrice()) : "0";
        String tpMoney = formatMoney(runtime, runtime.config().main().gameplay().teleportPrice());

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

    static List<ItemStack> giveOrKeepRemainder(Player player, List<ItemStack> items) {
        if (items.isEmpty()) {
            return List.of();
        }
        Map<Integer, ItemStack> leftovers = player.getInventory().addItem(items.toArray(ItemStack[]::new));
        if (leftovers.isEmpty()) {
            return List.of();
        }
        return List.copyOf(leftovers.values());
    }

    static void giveOrDropAtPlayer(Player player, List<ItemStack> items) {
        List<ItemStack> rem = giveOrKeepRemainder(player, items);
        if (!rem.isEmpty()) {
            Location loc = player.getLocation();
            World world = loc.getWorld();
            if (world != null) {
                for (ItemStack s : rem) {
                    world.dropItemNaturally(loc, s);
                }
            }
        }
    }

    static int countChar(String[] rows, char target) {
        int count = 0;
        for (String r : rows) {
            for (int i = 0; i < r.length(); i++) {
                if (r.charAt(i) == target) {
                    count++;
                }
            }
        }
        return count;
    }

    private static boolean containsChar(String[] rows, char target) {
        return countChar(rows, target) > 0;
    }

    static String formatMoney(MinionRuntime runtime, double amount) {
        try {
            return new DecimalFormat(runtime.config().main().gameplay().numberFormat()).format(amount);
        } catch (IllegalArgumentException ignored) {
            return String.format("%.2f", amount);
        }
    }
}
