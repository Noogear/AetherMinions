package com.aether.minions.api.event;

import com.aether.minions.api.model.MinionSnapshot;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

/**
 * Async outcome event emitted after a minion levels up.
 */
public final class MinionUpgradeEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final Player player;
    private final MinionSnapshot minion;
    private final int previousLevel;
    private final int newLevel;
    private final double cost;

    public MinionUpgradeEvent(
        Player player,
        MinionSnapshot minion,
        int previousLevel,
        int newLevel,
        double cost
    ) {
        super(true);
        this.player = player;
        this.minion = minion;
        this.previousLevel = previousLevel;
        this.newLevel = newLevel;
        this.cost = cost;
    }

    public Player getPlayer() {
        return player;
    }

    public MinionSnapshot getMinion() {
        return minion;
    }

    public int getPreviousLevel() {
        return previousLevel;
    }

    public int getNewLevel() {
        return newLevel;
    }

    public double getCost() {
        return cost;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
