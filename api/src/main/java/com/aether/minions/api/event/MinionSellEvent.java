package com.aether.minions.api.event;

import com.aether.minions.api.model.MinionSnapshot;
import org.bukkit.event.Event;
import org.bukkit.event.HandlerList;
import org.jetbrains.annotations.NotNull;

/**
 * Async outcome event emitted after items are sold by a minion or through storage sell actions.
 */
public final class MinionSellEvent extends Event {

    private static final HandlerList HANDLERS = new HandlerList();

    private final MinionSnapshot minion;
    private final int itemsSold;
    private final double grossAmount;
    private final double netAmount;
    private final double taxPercent;

    public MinionSellEvent(
        MinionSnapshot minion,
        int itemsSold,
        double grossAmount,
        double netAmount,
        double taxPercent
    ) {
        super(true);
        this.minion = minion;
        this.itemsSold = itemsSold;
        this.grossAmount = grossAmount;
        this.netAmount = netAmount;
        this.taxPercent = taxPercent;
    }

    public MinionSnapshot getMinion() {
        return minion;
    }

    public int getItemsSold() {
        return itemsSold;
    }

    public double getGrossAmount() {
        return grossAmount;
    }

    public double getNetAmount() {
        return netAmount;
    }

    public double getTaxPercent() {
        return taxPercent;
    }

    @Override
    public @NotNull HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
