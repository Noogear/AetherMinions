package com.aether.minions.gui;

import com.aether.config.paper.MessageBundle;
import com.aether.gui.inventory.GuiVirtualInventory;
import com.aether.gui.inventory.SharedVirtualInventoryPool;
import com.aether.gui.menu.MenuSession;
import com.aether.item.ItemComponents;
import com.aether.minions.actor.MinionActor;
import com.aether.minions.config.JobSpec;
import com.aether.minions.job.ToolSupport;
import com.aether.minions.runtime.MinionRuntime;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Manages shared zero-dupe drag-and-drop virtual tool slots, placeholder rendering,
 * live durability wear syncing, and atomic freeze-for-pickup.
 */
final class MinionToolSlotBinder {

    private final MinionRuntime runtime;
    private final SharedVirtualInventoryPool<UUID> sharedToolSlots = new SharedVirtualInventoryPool<>();

    MinionToolSlotBinder(MinionRuntime runtime) {
        this.runtime = runtime;
    }

    @Nullable SharedVirtualInventoryPool.Lease<UUID> bind(
        MenuSession.Builder builder,
        MinionActor actor,
        @Nullable JobSpec job,
        boolean supportsTool,
        Locale locale
    ) {
        if (supportsTool && job != null) {
            return sharedToolSlots.bindToSession(builder, "tool-slot", actor.id(),
                new ToolSlotCallbacks(actor, job, locale));
        }
        builder.virtualInventory("tool-slot", buildDisabledToolSlot());
        return null;
    }

    boolean syncToolWear(UUID id, @Nullable ItemStack previous, @Nullable ItemStack updated) {
        boolean[] accepted = {true};
        sharedToolSlots.sync(id, inventory ->
            accepted[0] = sharedToolSlots.replaceIfUnchanged(inventory, 0, previous, updated));
        return accepted[0];
    }

    @Nullable ItemStack freezeToolForPickup(MinionActor actor) {
        ItemStack[] drained = sharedToolSlots.invalidateAndFreeze(actor.id());
        return drained == null ? actor.customTool() : drained[0];
    }

    private GuiVirtualInventory buildDisabledToolSlot() {
        GuiVirtualInventory inv = GuiVirtualInventory.create(1);
        inv.setAccessRule(_ -> false);
        ItemStack filler = ItemStack.of(Material.GRAY_STAINED_GLASS_PANE);
        ItemComponents.setCustomName(filler, Component.text(" "));
        ItemComponents.applyTooltip(filler, true, List.of());
        inv.setBackgroundItem(filler);
        return inv;
    }

    private ItemStack buildToolPlaceholder(Locale locale) {
        MessageBundle msgs = runtime.config().messages();
        ItemStack pane = ItemStack.of(Material.LIGHT_BLUE_STAINED_GLASS_PANE);
        ItemComponents.setCustomName(pane,
            msgs.render(locale, "ui-menus.minion.tool-name").decoration(TextDecoration.ITALIC, false));
        List<Component> lore = msgs.list(locale, "ui-menus.minion.tool-lore").stream()
            .map(line -> msgs.deserialize(line).decoration(TextDecoration.ITALIC, false)).toList();
        ItemComponents.setLore(pane, lore);
        return pane;
    }

    private final class ToolSlotCallbacks implements SharedVirtualInventoryPool.SlotCallbacks<UUID> {
        private final MinionActor actor;
        private final JobSpec job;
        private final Locale locale;

        ToolSlotCallbacks(MinionActor actor, JobSpec job, Locale locale) {
            this.actor = actor;
            this.job = job;
            this.locale = locale;
        }

        @Override
        public GuiVirtualInventory createInventory(UUID id) {
            GuiVirtualInventory inventory = GuiVirtualInventory.create(1);
            inventory.setMaxStackSize(0, 1);
            inventory.setBackgroundItem(buildToolPlaceholder(locale));
            ItemStack current = actor.customTool();
            if (current != null) inventory.setItemSync(0, current);
            inventory.setAccessRule(ctx -> ctx.isSync()
                || (runtime.actor(id) == actor && (!ctx.isAdd()
                || ToolSupport.isValidToolForJob(job, ctx.addedItem(), runtime.config().main().gameplay().tools()))));
            return inventory;
        }

        @Override
        public void onPlayerUpdate(UUID id, Player player, GuiVirtualInventory inventory, GuiVirtualInventory.PostUpdateEvent event) {
            var change = event.changeAt(0);
            if (change == null) return;
            ItemStack tool = change.after();
            var retained = sharedToolSlots.acquire(id, this);
            actor.shard().execute(() -> {
                try {
                    if (runtime.actor(id) != actor || inventory.isFrozen()) return;
                    actor.equipCustomTool(player.getUniqueId(), player.getName(), tool);
                    runtime.scheduler().runForEntity(player, () -> {
                        if (tool == null || tool.getType().isAir()) {
                            runtime.config().messages().send(player, "tool.unequipped");
                            runtime.config().playSound(player, "tool-unequipped");
                        } else {
                            runtime.config().messages().send(player, "tool.equipped",
                                Placeholder.component("tool", Component.translatable(tool)));
                            runtime.config().playSound(player, "tool-equipped");
                        }
                    }, null);
                } finally {
                    retained.close();
                }
            });
        }
    }
}
