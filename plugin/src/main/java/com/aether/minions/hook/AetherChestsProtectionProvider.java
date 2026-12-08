package com.aether.minions.hook;

import com.aether.protection.ProtectionAction;
import com.aether.protection.ProtectionProvider;
import com.aether.protection.ProviderDecision;
import org.bukkit.Location;
import org.bukkit.entity.Player;

import java.util.UUID;

/**
 * Routes AetherChests-managed blocks through its own ownership/access rules instead of synthetic probes,
 * supporting both online {@link Player} checks and offline {@link UUID} minion checks.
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
            case TRADE_SHOP -> ProviderDecision.ABSTAIN;
            case BREAK, OPEN_CONTAINER, INTERACT, CREATE_SHOP ->
                AetherChestsBridge.canAccess(player, location) ? ProviderDecision.ALLOW : ProviderDecision.DENY;
        };
    }

    @Override
    public ProviderDecision checkOffline(ProtectionAction action, UUID playerId, Location location) {
        if (!AetherChestsBridge.isAetherChest(location)) {
            return ProviderDecision.ABSTAIN;
        }
        return switch (action) {
            case PLACE -> ProviderDecision.DENY;
            case TRADE_SHOP -> ProviderDecision.ABSTAIN;
            case BREAK, OPEN_CONTAINER, INTERACT, CREATE_SHOP ->
                AetherChestsBridge.canAccessOffline(playerId, location) ? ProviderDecision.ALLOW : ProviderDecision.DENY;
        };
    }
}
