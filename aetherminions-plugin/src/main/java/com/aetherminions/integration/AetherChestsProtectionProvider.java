package com.aetherminions.integration;

import com.aether.protection.ProtectionProvider;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/**
 * Routes AetherChests-managed blocks through its own access rules instead of synthetic probes.
 * AetherChests containers are never placeable, and opening one defers to {@link AetherChestsBridge#canAccess}.
 */
public final class AetherChestsProtectionProvider implements ProtectionProvider {

    @Override
    public boolean canPlace(Player player, Location location) {
        return !AetherChestsBridge.isAetherChest(location);
    }

    @Override
    public boolean canBreak(Player player, Location location) {
        return !AetherChestsBridge.isAetherChest(location) || AetherChestsBridge.canAccess(player, location);
    }

    @Override
    public boolean canOpenContainer(Player player, Location location) {
        return !AetherChestsBridge.isAetherChest(location) || AetherChestsBridge.canAccess(player, location);
    }
}
