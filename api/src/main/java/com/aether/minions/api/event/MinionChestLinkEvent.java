package com.aether.minions.api.event;

import com.aether.minions.api.model.BlockPos;
import com.aether.minions.api.model.MinionSnapshot;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

/**
 * Fired synchronously when a player links a container block to a minion.
 */
public final class MinionChestLinkEvent extends Event implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final MinionSnapshot minion;
    private final BlockPos chestPos;
    private boolean cancelled;

    public MinionChestLinkEvent(Player player, MinionSnapshot minion, BlockPos chestPos) {
        this.player = player;
        this.minion = minion;
        this.chestPos = chestPos;
    }

    public Player getPlayer() {
        return player;
    }

    public MinionSnapshot getMinion() {
        return minion;
    }

    public BlockPos getChestPos() {
        return chestPos;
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
