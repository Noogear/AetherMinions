package com.aether.minions.api.event;

import com.aether.minions.api.model.MinionSnapshot;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

/**
 * Fired synchronously on the region thread when a player places a new minion.
 */
public final class MinionPlaceEvent extends Event implements Cancellable {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final MinionSnapshot minion;
    private boolean cancelled;

    public MinionPlaceEvent(Player player, MinionSnapshot minion) {
        this.player = player;
        this.minion = minion;
    }

    public Player getPlayer() {
        return player;
    }

    public MinionSnapshot getMinion() {
        return minion;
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
