package com.aether.minions.gui;

import com.aether.common.format.NumberFormatUtil;
import com.aether.config.paper.MessageBundle;
import com.aether.gui.menu.MenuIconSpec;
import com.aether.gui.menu.MenuSession;
import com.aether.gui.menu.MenuSpec;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionStorageEntry;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.runtime.MinionRuntime;
import com.aether.item.InventoryDrops;
import net.momirealms.sparrow.ui.inventory.VirtualInventory;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Domain operations backing storage withdrawal/selling and the declarative feed-food tray.
 */
final class MinionSubMenus {

    private final SparrowMenuEngine engine;
    private final MinionRuntime runtime;

    MinionSubMenus(SparrowMenuEngine engine, MinionRuntime runtime) {
        this.engine = engine;
        this.runtime = runtime;
    }

    void sellOrTakeStorageEntry(Player player, MinionActor actor, MinionStorageEntry entry) {
        MinionSnapshot cur = actor.snapshot();
        JobSpec job = runtime.config().job(cur.jobId());
        if (JobSpec.hasSellAbility(job, cur)) {
            actor.shard().execute(() -> {
                MinionActor.SellSummary summary = actor.sellSingleEntry(entry.entryId(), player.getUniqueId(), player.getName(), player);
                runtime.scheduler().runForEntity(player, () -> {
                    if (summary.itemsSold() > 0) {
                        runtime.config().messages().send(
                            player,
                            "storage.sold",
                            MessageBundle.unparsed("count", String.valueOf(summary.itemsSold())),
                            MessageBundle.unparsed("money", runtime.config().formatMoney(summary.netMoney())),
                            MessageBundle.unparsed("tax", String.valueOf(summary.taxPercent()))
                        );
                        runtime.config().sounds().play(player, "storage-sold");
                    } else {
                        runtime.config().messages().send(player, "storage.no-sellable");
                        runtime.config().sounds().play(player, "error");
                    }
                }, null);
            });
            return;
        }
        takeStorageEntry(player, actor, entry, entry.amount());
    }

    void takeStorageEntry(Player player, MinionActor actor, MinionStorageEntry entry, int wanted) {
        actor.shard().execute(() -> {
            List<ItemStack> withdrawn = actor.takeStorageEntry(entry.entryId(), wanted);
            if (withdrawn.isEmpty()) {
                runtime.scheduler().runForEntity(player, () -> runtime.config().messages().send(player, "storage.empty"), null);
                return;
            }
            runtime.scheduler().runForEntity(player, () -> {
                List<ItemStack> leftover = InventoryDrops.giveOrKeepRemainder(player, withdrawn);
                int leftoverCount = leftover.stream().mapToInt(ItemStack::getAmount).sum();
                int took = withdrawn.stream().mapToInt(ItemStack::getAmount).sum() - leftoverCount;
                if (!leftover.isEmpty()) {
                    actor.shard().execute(() -> actor.refundUnplacedItems(leftover));
                    runtime.config().messages().send(player, "storage.player-full");
                }
                if (took > 0) {
                    runtime.config().messages().send(player, "storage.took", MessageBundle.unparsed("amount", String.valueOf(took)));
                    runtime.config().sounds().play(player, "storage-took");
                }
            }, null);
        });
    }

    void openFeedFoodMenu(Player player, UUID minionId, @Nullable Window parent) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) return;
        engine.syncMenusIfNeeded();
        MenuSpec spec = engine.menuRegistry.menuSpec("feed-food");
        if (spec == null) return;

        int slotCount = resolveVirtualInventorySlotCount(spec, "feed-tray");
        VirtualInventory feedTray = new VirtualInventory(Math.max(1, slotCount));
        feedTray.setAccessRule(ctx -> !ctx.isAdd() || resolveFoodRestore(ctx.addedItem()) > 0);

        MenuSession session = MenuSession.builder()
            .contextTag("feed-food")
            .attr(MenuSupport.MINION_ACTOR, actor)
            .attr(MenuSupport.FEED_TRAY, feedTray)
            .virtualInventory("feed-tray", feedTray)
            .windowCustomizer(builder -> builder.addCloseHandler((w, reason) -> {
                List<ItemStack> leftovers = new ArrayList<>();
                for (ItemStack s : feedTray.snapshot()) {
                    if (s != null && !s.getType().isAir() && s.getAmount() > 0) {
                        leftovers.add(s.clone());
                    }
                }
                feedTray.clear();
                if (!leftovers.isEmpty()) {
                    InventoryDrops.giveOrDropAtPlayer(player, leftovers);
                }
            }))
            .build();
        engine.menuRegistry.openOrNavigate("feed-food", parent, player, session);
    }

    private static int resolveVirtualInventorySlotCount(MenuSpec spec, String inventoryId) {
        for (MenuIconSpec icon : spec.icons().values()) {
            if (icon.isVirtualInventory() && (icon.inventoryId() == null || inventoryId.equalsIgnoreCase(icon.inventoryId()))) {
                return spec.countSymbol(icon.symbol());
            }
        }
        return 7;
    }

    int resolveFoodRestore(@Nullable ItemStack item) {
        if (item == null || item.getType() == Material.AIR) {
            return 0;
        }
        for (MainConfig.FeedFoodSpec spec : runtime.config().main().feedFoods().values()) {
            if (spec.matches(item)) {
                return spec.hungerRestore();
            }
        }
        MainConfig.GameplaySettings gameplay = runtime.config().main().gameplay();
        if (gameplay.strictFeedFoods()) {
            return 0;
        }
        return item.getType().isEdible() ? gameplay.fallbackEdibleRestore() : 0;
    }
}
