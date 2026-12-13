package com.aether.minions.gui;

import com.aether.config.paper.MessageBundle;
import com.aether.gui.menu.MenuRegistry;
import com.aether.item.InventoryDrops;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.api.model.MinionSnapshot;
import com.aether.minions.api.model.MinionUpgradeEntry;
import com.aether.minions.config.JobSpec;
import com.aether.minions.job.ToolSupport;
import com.aether.minions.job.UpgradeModuleService;
import com.aether.minions.runtime.MinionRuntime;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Minion level upgrade and upgrade-module slot action handlers.
 */
final class MinionUpgradeActions {

    private final MinionRuntime runtime;

    MinionUpgradeActions(MinionRuntime runtime) {
        this.runtime = runtime;
    }

    void register(MenuRegistry registry) {
        registry.registerAction("upgrade", ctx -> {
            MinionActor actor = ctx.require(MenuSupport.MINION_ACTOR);
            Player player = ctx.player();
            ctx.runSlotGuarded(null, () -> {
                CompletableFuture<MinionActor.UpgradeResult> fut = new CompletableFuture<>();
                actor.shard().execute(() -> {
                    actor.upgrade(player, runtime.scheduler()::runGlobal, () -> runtime.actor(actor.id()) == actor)
                        .whenComplete((res, err) -> {
                            if (err != null) {
                                fut.completeExceptionally(err);
                                return;
                            }
                            runtime.scheduler().runForEntity(player, () -> {
                                if (res.success()) {
                                    runtime.config().messages().send(player, "upgrade.upgraded", MessageBundle.unparsed("level", String.valueOf(res.newLevel())));
                                    JobSpec job = runtime.config().job(actor.snapshot().jobId());
                                    JobSpec.JobLevelSpec newLv = job != null ? job.levelConfig(res.newLevel()) : null;
                                    boolean evolved = newLv != null && newLv.appearance() != null && newLv.appearance().evolvedAtThisLevel();
                                    runtime.config().playSound(player, evolved ? "level-evolve" : "minion-upgraded");
                                    if (evolved) {
                                        runtime.config().messages().send(player, "upgrade.evolved", MessageBundle.unparsed("level", String.valueOf(res.newLevel())));
                                    }
                                    ctx.playSuccessRipple();
                                } else {
                                    runtime.config().messages().send(player, res.messageKey(), MessageBundle.unparsed("price", runtime.config().formatMoney(res.paid())));
                                    runtime.config().playSound(player, "error");
                                }
                                fut.complete(res);
                            }, () -> fut.complete(res));
                        });
                });
                return fut;
            });
        }, MenuSupport.MINION_ACTOR);

        registry.registerAction("install-upgrade", ctx -> { handleUpgradeSlotClick(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), ctx.argInt(0, 0), false); }, MenuSupport.MINION_ACTOR);
        registry.registerAction("remove-upgrade", ctx -> { handleUpgradeSlotClick(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), ctx.argInt(0, 0), true); }, MenuSupport.MINION_ACTOR);
        for (int idx = 0; idx < 6; idx++) {
            final int slotIndex = idx;
            registry.registerAction("install-upgrade-" + idx, ctx -> { handleUpgradeSlotClick(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), slotIndex, false); }, MenuSupport.MINION_ACTOR);
            registry.registerAction("remove-upgrade-" + idx, ctx -> { handleUpgradeSlotClick(ctx.player(), ctx.require(MenuSupport.MINION_ACTOR), slotIndex, true); }, MenuSupport.MINION_ACTOR);
        }
    }

    private void handleUpgradeSlotClick(Player player, MinionActor actor, int slotIndex, boolean remove) {
        if (slotIndex < 0 || slotIndex >= UpgradeModuleService.maxSlots()) return;
        MinionSnapshot snap = actor.snapshot();
        if (slotIndex >= UpgradeModuleService.unlockedSlotCount(snap.level())) {
            runtime.config().messages().send(player, "upgrade.slot-locked");
            runtime.config().playSound(player, "error");
            return;
        }
        if (remove) {
            actor.shard().execute(() -> {
                var removed = actor.removeUpgrade(player.getUniqueId(), player.getName(), slotIndex);
                runtime.scheduler().runForEntity(player, () -> {
                    if (removed == null) {
                        runtime.config().playSound(player, "error");
                        return;
                    }
                    if (!removed.isTimed() && !removed.isExpired(System.currentTimeMillis())) {
                        ItemStack back = ToolSupport.deserializeTool(removed.itemBytes());
                        if (back != null && !back.getType().isAir()) {
                            InventoryDrops.giveOrDropAtPlayer(player, List.of(back));
                        }
                    }
                    runtime.config().messages().send(player, "upgrade.unequipped",
                        MessageBundle.unparsed("slot", String.valueOf(slotIndex + 1)));
                    runtime.config().playSound(player, "upgrade-removed");
                }, null);
            });
            return;
        }
        boolean allowVanilla = runtime.config().main().gameplay().allowVanillaFuels();
        ItemStack cursor = player.getItemOnCursor();
        boolean fromCursor = cursor != null && !cursor.getType().isAir();
        ItemStack source = fromCursor ? cursor : player.getInventory().getItemInMainHand();
        var spec = UpgradeModuleService.resolveFromItem(source, allowVanilla);
        if (spec == null) {
            runtime.config().messages().send(player, "upgrade.invalid");
            runtime.config().playSound(player, "error");
            return;
        }
        ItemStack single = source.clone();
        single.setAmount(1);
        byte[] bytes = ToolSupport.serializeTool(single);
        if (source.getAmount() <= 1) {
            if (fromCursor) player.setItemOnCursor(null);
            else player.getInventory().setItemInMainHand(null);
        } else {
            ItemStack rem = source.clone();
            rem.setAmount(source.getAmount() - 1);
            if (fromCursor) player.setItemOnCursor(rem);
            else player.getInventory().setItemInMainHand(rem);
        }
        long expireAt = spec.isTimed() ? System.currentTimeMillis() + spec.durationMillis() : 0L;
        var entry = new MinionUpgradeEntry(slotIndex, spec.id(), bytes != null ? bytes : new byte[0], expireAt);
        actor.shard().execute(() -> {
            var prev = actor.installUpgrade(player.getUniqueId(), player.getName(), entry);
            runtime.scheduler().runForEntity(player, () -> {
                if (prev != null && !prev.isTimed() && !prev.isExpired(System.currentTimeMillis())) {
                    ItemStack back = ToolSupport.deserializeTool(prev.itemBytes());
                    if (back != null && !back.getType().isAir()) {
                        InventoryDrops.giveOrDropAtPlayer(player, List.of(back));
                    }
                }
                runtime.config().messages().send(player, "upgrade.equipped",
                    MessageBundle.parsed("module", spec.displayName()),
                    MessageBundle.unparsed("slot", String.valueOf(slotIndex + 1)));
                runtime.config().playSound(player, "upgrade-equipped");
            }, null);
        });
    }
}
