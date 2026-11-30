package com.aether.minions.runtime;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe O(1) registry tracking online players so async minion shards never invoke
 * {@link Bukkit#getPlayer(UUID)} off the server thread.
 */
public final class OnlineOwnerRegistry {

    private final Set<UUID> onlineOwners = ConcurrentHashMap.newKeySet();

    public void seedOnlinePlayers() {
        if (Bukkit.getServer() == null) {
            return;
        }
        onlineOwners.clear();
        for (Player player : Bukkit.getOnlinePlayers()) {
            onlineOwners.add(player.getUniqueId());
        }
    }

    public void markOnline(UUID playerId) {
        onlineOwners.add(playerId);
    }

    public void markOffline(UUID playerId) {
        onlineOwners.remove(playerId);
    }

    public boolean isOnline(UUID playerId) {
        return playerId != null && onlineOwners.contains(playerId);
    }

    public void clear() {
        onlineOwners.clear();
    }
}
