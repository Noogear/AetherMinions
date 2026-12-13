package com.aether.minions.listener;

import com.aether.economy.TreasurySpaceFreedEvent;
import com.aether.minions.runtime.MinionRuntime;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

public record BankSpaceListener(MinionRuntime runtime) implements Listener {
    @EventHandler
    public void spaceFreed(TreasurySpaceFreedEvent event) {
        runtime.bankSpaceFreed(event.treasuryId());
    }
}
