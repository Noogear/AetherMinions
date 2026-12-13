package com.aether.minions.gui;

import com.aether.config.paper.MessageBundle;
import com.aether.item.InventoryDrops;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionUpgradeEntry;
import com.aether.minions.config.JobSpec;
import com.aether.minions.config.MainConfig;
import com.aether.minions.job.ToolSupport;
import com.aether.minions.job.UpgradeModuleService;
import com.aether.minions.runtime.MinionRuntime;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity.InteractAction;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.UUID;

/**
 * Handles in-world packet entity clicks on minions, including click bindings (rotate, pause,
 * quick collect, quick sell, pickup) and smart-hand food/fuel interaction.
 */
final class MinionWorldInteractionHandler {

    private final SparrowMenuEngine engine;
    private final MinionRuntime runtime;
    private final MinionSubMenus subMenus;
    private final MinionMenuActions actions;

    MinionWorldInteractionHandler(
        SparrowMenuEngine engine,
        MinionRuntime runtime,
        MinionSubMenus subMenus,
        MinionMenuActions actions
    ) {
        this.engine = engine;
        this.runtime = runtime;
        this.subMenus = subMenus;
        this.actions = actions;
    }

    void handleWorldClick(Player player, UUID minionId, boolean sneak, InteractAction action) {
        MinionActor actor = runtime.actor(minionId);
        if (actor == null) {
            runtime.config().messages().send(player, "minion.not-found");
            return;
        }
        MinionSnapshot snap = actor.snapshot();
        boolean adminBypass = player.hasPermission("aetherminions.admin.interact")
            || player.hasPermission("aetherminions.admin");
        if (!engine.canAccessMinion(player, snap)) {
            runtime.config().messages().send(player, "minion.protection-denied");
            runtime.config().playSound(player, "error");
            return;
        }
        if (!adminBypass) {
            Location loc = snap.position().toCenterLocation();
            if (loc != null && !runtime.protection().canInteractAt(player, loc)) {
                runtime.config().messages().send(player, "minion.protection-denied");
                runtime.config().playSound(player, "error");
                return;
            }
        }

        MainConfig.GameplaySettings gameplay = runtime.config().main().gameplay();
        MainConfig.FeaturePermissionsSettings fp = runtime.config().main().featurePermissions();
        MainConfig.ClickBindings bindings = gameplay.clickActions();
        boolean isLeft = action == InteractAction.ATTACK;
        MainConfig.ClickAction chosen = isLeft
            ? (sneak ? bindings.sneakLeftClick() : bindings.leftClick())
            : (sneak ? bindings.sneakRightClick() : bindings.rightClick());

        if (!isLeft && !sneak && chosen == MainConfig.ClickAction.OPEN_MENU
            && gameplay.smartHandInteract() && fp.hasFeature(player, fp.smartHand())) {
            if (trySmartHandInteract(player, actor, snap, gameplay)) {
                return;
            }
        }

        switch (chosen) {
            case NONE -> {}
            case OPEN_MENU -> engine.openMinionMenu(player, minionId);
            case ROTATE -> actor.shard().execute(() -> {
                actor.rotateClockwise(player.getUniqueId(), player.getName());
                MinionSnapshot after = actor.snapshot();
                runtime.scheduler().runForEntity(player, () -> {
                    String facingLbl = MenuSupport.localizeFacing(runtime.config().messages(), player.locale(), after.facing());
                    runtime.config().messages().send(player, "minion.rotated", MessageBundle.unparsed("facing", facingLbl));
                    runtime.config().playSound(player, "minion-rotated");
                }, null);
            });
            case TOGGLE_PAUSE -> actor.shard().execute(() -> {
                actor.toggleWorking(player.getUniqueId(), player.getName());
                boolean working = actor.snapshot().settings().working();
                runtime.scheduler().runForEntity(player, () -> {
                    runtime.config().messages().send(player, working ? "setting.working" : "setting.paused");
                    runtime.config().playSound(player, "toggle-working");
                }, null);
            });
            case QUICK_COLLECT_ALL -> handleQuickCollectAll(player, actor, fp);
            case QUICK_SELL -> handleQuickSell(player, actor, snap, fp);
            case PICKUP -> actions.handlePickupFromGui(player, actor, null);
        }
    }

    private void handleQuickCollectAll(Player player, MinionActor actor, MainConfig.FeaturePermissionsSettings fp) {
        if (!fp.hasFeature(player, fp.quickCollect())) {
            runtime.config().messages().send(player, "common.feature-no-permission");
            runtime.config().playSound(player, "error");
            return;
        }
        actor.shard().execute(() -> {
            int drainedExp = actor.drainCollectedExp();
            List<ItemStack> items = actor.takeAllStorage();
            runtime.scheduler().runForEntity(player, () -> {
                if (drainedExp > 0) {
                    player.giveExp(drainedExp);
                    runtime.config().messages().send(player, "minion.exp-collected", MessageBundle.unparsed("exp", String.valueOf(drainedExp)));
                }
                if (!items.isEmpty()) {
                    List<ItemStack> leftover = InventoryDrops.giveOrKeepRemainder(player, items);
                    if (!leftover.isEmpty()) {
                        actor.shard().execute(() -> actor.refundUnplacedItems(leftover));
                        runtime.config().messages().send(player, "storage.player-full");
                    } else {
                        runtime.config().messages().send(player, "storage.took-all");
                    }
                    runtime.config().playSound(player, "storage-took");
                } else if (drainedExp <= 0) {
                    runtime.config().messages().send(player, "storage.empty");
                } else {
                    runtime.config().playSound(player, "exp-collected");
                }
            }, null);
        });
    }

    private void handleQuickSell(Player player, MinionActor actor, MinionSnapshot snap, MainConfig.FeaturePermissionsSettings fp) {
        if (!fp.hasFeature(player, fp.quickSell())) {
            runtime.config().messages().send(player, "common.feature-no-permission");
            runtime.config().playSound(player, "error");
            return;
        }
        JobSpec job = runtime.config().job(snap.jobId());
        if (!JobSpec.hasSellAbility(job, snap)) {
            runtime.config().messages().send(player, "upgrade.requires-higher");
            runtime.config().playSound(player, "error");
            return;
        }
        actor.shard().execute(() ->
            actor.sellAllStorage(player.getUniqueId(), player.getName(), player)
                .thenAccept(summary -> runtime.scheduler().runForEntity(player, () -> {
                    if (summary.itemsSold() > 0) {
                        runtime.config().messages().send(
                            player,
                            "storage.sold",
                            MessageBundle.unparsed("count", String.valueOf(summary.itemsSold())),
                            MessageBundle.unparsed("money", runtime.config().formatMoney(summary.netMoney())),
                            MessageBundle.unparsed("tax", String.valueOf(summary.taxPercent()))
                        );
                        runtime.config().playSound(player, "storage-sold");
                    } else {
                        runtime.config().messages().send(player, "storage.no-sellable");
                    }
                }, null))
        );
    }

    private boolean trySmartHandInteract(Player player, MinionActor actor, MinionSnapshot snap, MainConfig.GameplaySettings gameplay) {
        ItemStack inHand = player.getInventory().getItemInMainHand();
        if (inHand == null || inHand.getType().isAir()) return false;

        if (!gameplay.disableHunger() && snap.hunger() < snap.maxHunger()) {
            int restore = subMenus.resolveFoodRestore(inHand);
            if (restore > 0) {
                consumeOneFromMainHand(player, inHand);
                int applied = Math.min(snap.maxHunger() - snap.hunger(), restore);
                int nextHunger = Math.min(snap.maxHunger(), snap.hunger() + applied);
                actor.shard().execute(() -> actor.updateHunger(nextHunger, false, player.getUniqueId()));
                runtime.config().messages().send(
                    player,
                    "feed.smart-fed",
                    MessageBundle.unparsed("restored", String.valueOf(applied)),
                    MessageBundle.unparsed("hunger", String.valueOf(nextHunger)),
                    MessageBundle.unparsed("max_hunger", String.valueOf(snap.maxHunger()))
                );
                runtime.config().playSound(player, "smart-feed");
                return true;
            }
        }
        var moduleSpec = UpgradeModuleService.resolveFromItem(inHand, gameplay.allowVanillaFuels());
        if (moduleSpec != null && moduleSpec.isTimed()) {
            int unlocked = UpgradeModuleService.unlockedSlotCount(snap.level());
            long now = System.currentTimeMillis();
            int openSlot = -1;
            for (int s = 0; s < unlocked; s++) {
                boolean occupied = false;
                for (MinionUpgradeEntry e : snap.upgrades()) {
                    if (e.slotIndex() == s && !e.isExpired(now)) {
                        occupied = true;
                        break;
                    }
                }
                if (!occupied) {
                    openSlot = s;
                    break;
                }
            }
            if (openSlot >= 0) {
                ItemStack single = inHand.clone();
                single.setAmount(1);
                byte[] bytes = ToolSupport.serializeTool(single);
                consumeOneFromMainHand(player, inHand);
                long expireAt = now + moduleSpec.durationMillis();
                var entry = new MinionUpgradeEntry(openSlot, moduleSpec.id(), bytes != null ? bytes : new byte[0], expireAt);
                int finalSlot = openSlot;
                actor.shard().execute(() -> actor.installUpgrade(player.getUniqueId(), player.getName(), entry));
                runtime.config().messages().send(
                    player,
                    "upgrade.smart-fueled",
                    MessageBundle.parsed("module", moduleSpec.displayName()),
                    MessageBundle.unparsed("slot", String.valueOf(finalSlot + 1))
                );
                runtime.config().playSound(player, "smart-fuel");
                return true;
            }
        }
        return false;
    }

    private static void consumeOneFromMainHand(Player player, ItemStack inHand) {
        if (player.getGameMode() == GameMode.CREATIVE) return;
        if (inHand.getAmount() <= 1) {
            player.getInventory().setItemInMainHand(null);
        } else {
            ItemStack rem = inHand.clone();
            rem.setAmount(inHand.getAmount() - 1);
            player.getInventory().setItemInMainHand(rem);
        }
    }
}
