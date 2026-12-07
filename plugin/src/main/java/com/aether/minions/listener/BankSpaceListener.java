package com.aether.minions.listener;

import com.aether.economy.IslandBankSpaceFreedEvent;
import com.aether.minions.runtime.MinionRuntime;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;

public record BankSpaceListener(MinionRuntime runtime) implements Listener {
    @EventHandler
    public void spaceFreed(IslandBankSpaceFreedEvent event) {
        runtime.bankSpaceFreed(event.islandId());
    }
}
