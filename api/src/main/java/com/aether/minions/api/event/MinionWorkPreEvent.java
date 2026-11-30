package com.aether.minions.api.event;

import com.aether.minions.api.model.MinionSnapshot;
import org.bukkit.block.Block;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * Region-thread cancellable event fired before a minion mutates world blocks, entities, or dropped items.
 */
public final class MinionWorkPreEvent extends Event implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final MinionSnapshot minion;
    private final List<Block> blocks;
    private final List<LivingEntity> entities;
    private final List<Item> groundItems;
    private boolean cancelled;

    public MinionWorkPreEvent(
        MinionSnapshot minion,
        List<Block> blocks,
        List<LivingEntity> entities,
        List<Item> groundItems
    ) {
        super(false);
        this.minion = minion;
        this.blocks = new ArrayList<>(blocks);
        this.entities = new ArrayList<>(entities);
        this.groundItems = new ArrayList<>(groundItems);
    }

    public MinionSnapshot getMinion() {
        return minion;
    }

    public List<Block> getBlocks() {
        return blocks;
    }

    public List<LivingEntity> getEntities() {
        return entities;
    }

    public List<Item> getGroundItems() {
        return groundItems;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Override
    public void setCancelled(boolean cancel) {
        this.cancelled = cancel;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
