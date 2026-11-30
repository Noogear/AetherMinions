package com.aether.minions.api.event;

import com.aether.minions.api.model.MinionSnapshot;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Async outcome event emitted on the shard runtime after a minion finishes a work cycle.
 */
public final class MinionWorkCompleteEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final MinionSnapshot minion;
    private final int workCount;
    private final List<ItemStack> producedDrops;
    private final int expGained;

    public MinionWorkCompleteEvent(
        MinionSnapshot minion,
        int workCount,
        List<ItemStack> producedDrops,
        int expGained
    ) {
        super(true);
        this.minion = minion;
        this.workCount = workCount;
        this.producedDrops = List.copyOf(producedDrops);
        this.expGained = expGained;
    }

    public MinionSnapshot getMinion() {
        return minion;
    }

    public int getWorkCount() {
        return workCount;
    }

    public List<ItemStack> getProducedDrops() {
        return producedDrops;
    }

    public int getExpGained() {
        return expGained;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
