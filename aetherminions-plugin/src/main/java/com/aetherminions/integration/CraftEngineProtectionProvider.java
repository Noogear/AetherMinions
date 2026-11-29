package com.aetherminions.integration;

import com.aether.protection.ProtectionProvider;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/**
 * Exposes CraftEngine's anti-grief checks to the protection probe.
 * The underlying bridge is reflection-based and no-ops when CraftEngine is absent.
 */
public final class CraftEngineProtectionProvider implements ProtectionProvider {

    private final CraftEngineAntiGriefBridge bridge = new CraftEngineAntiGriefBridge();

    @Override
    public String name() {
        return "CraftEngine";
    }

    @Override
    public boolean canPlace(Player player, Location location) {
        return bridge.testPlace(player, location);
    }

    @Override
    public boolean canBreak(Player player, Location location) {
        return bridge.testBreak(player, location);
    }

    @Override
    public boolean canOpenContainer(Player player, Location location) {
        return bridge.testOpenContainer(player, location);
    }
}
