package com.aether.minions.api.event;

import com.aether.minions.api.model.MinionSnapshot;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;

/**
 * Async outcome event emitted when a minion's hunger is replenished by a player or feeder minion.
 */
public final class MinionFeedEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final MinionSnapshot minion;
    private final int hungerRestored;
    private final @Nullable UUID feederPlayerOrMinionId;
    private final boolean fedByMoney;

    public MinionFeedEvent(
        MinionSnapshot minion,
        int hungerRestored,
        @Nullable UUID feederPlayerOrMinionId,
        boolean fedByMoney
    ) {
        super(true);
        this.minion = minion;
        this.hungerRestored = hungerRestored;
        this.feederPlayerOrMinionId = feederPlayerOrMinionId;
        this.fedByMoney = fedByMoney;
    }

    public MinionSnapshot getMinion() {
        return minion;
    }

    public int getHungerRestored() {
        return hungerRestored;
    }

    public @Nullable UUID getFeederPlayerOrMinionId() {
        return feederPlayerOrMinionId;
    }

    public boolean isFedByMoney() {
        return fedByMoney;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
