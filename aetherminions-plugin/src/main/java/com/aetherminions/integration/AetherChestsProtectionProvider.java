package com.aetherminions.integration;

import com.aether.protection.ProtectionAction;
import com.aether.protection.ProtectionProvider;
import com.aether.protection.ProviderDecision;
import org.bukkit.Location;
import org.bukkit.entity.Player;

/**
 * Routes AetherChests-managed blocks through its own access rules instead of synthetic probes.
 * Returns {@link ProviderDecision#ABSTAIN} for non-AetherChest locations so external region/island
 * probes evaluate them normally, and authoritative {@link ProviderDecision#ALLOW} / {@link ProviderDecision#DENY}
 * for AetherChest carriers.
 */
public final class AetherChestsProtectionProvider implements ProtectionProvider {

    @Override
    public String name() {
        return AetherChestsBridge.PLUGIN_NAME;
    }

    @Override
    public ProviderDecision check(ProtectionAction action, Player player, Location location) {
        if (!AetherChestsBridge.isAetherChest(location)) {
            return ProviderDecision.ABSTAIN;
        }
        return switch (action) {
            case PLACE -> ProviderDecision.DENY;
            case BREAK, OPEN_CONTAINER, INTERACT ->
                AetherChestsBridge.canAccess(player, location) ? ProviderDecision.ALLOW : ProviderDecision.DENY;
        };
    }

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
