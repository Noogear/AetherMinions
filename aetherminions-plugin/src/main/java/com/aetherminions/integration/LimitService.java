package com.aetherminions.integration;

import com.aetherminions.config.MainConfig;
import com.aetherminions.config.PluginConfig;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Computes maximum minion placement quotas using cached LuckPerms checks and group limits.
 */
public final class LimitService {

    private final PluginConfig config;
    private volatile @Nullable LuckPermsBridge luckPerms;
    private final ConcurrentHashMap<UUID, CachedLimit> cache = new ConcurrentHashMap<>();

    public LimitService(PluginConfig config, @Nullable LuckPermsBridge luckPerms) {
        this.config = config;
        this.luckPerms = luckPerms;
    }

    public void attachLuckPerms(@Nullable LuckPermsBridge luckPerms) {
        this.luckPerms = luckPerms;
    }

    public boolean hasPermission(Player player, String permission) {
        if (permission == null || permission.isBlank()) {
            return true;
        }
        if (luckPerms != null && luckPerms.isAvailable() && config.main().performance().useLuckPermsCache()) {
            return luckPerms.hasPermission(player, permission);
        }
        return player.hasPermission(permission);
    }

    public int maxPlaceable(Player player) {
        if (hasPermission(player, "aetherminions.bypass.limit")) {
            return Integer.MAX_VALUE;
        }
        long rev = config.revision();
        CachedLimit cached = cache.get(player.getUniqueId());
        if (cached != null && cached.revision == rev && (luckPerms != null && luckPerms.isAvailable() || (System.currentTimeMillis() - cached.tsMs) < 3000L)) {
            return cached.limit;
        }

        int best = 0;
        for (MainConfig.LimitGroup group : config.main().placeLimits().groups()) {
            if (hasPermission(player, group.permission())) {
                best = Math.max(best, group.limit());
            }
        }
        if (best <= 0) {
            best = 1;
        }
        cache.put(player.getUniqueId(), new CachedLimit(best, rev, System.currentTimeMillis()));
        return best;
    }

    public int maxPerRegion(Player player) {
        if (hasPermission(player, "aetherminions.bypass.limit")) {
            return Integer.MAX_VALUE;
        }
        int max = config.main().placeLimits().maxPerRegion();
        return max <= 0 ? Integer.MAX_VALUE : max;
    }

    public int maxPerChunk(Player player) {
        if (hasPermission(player, "aetherminions.bypass.limit")) {
            return Integer.MAX_VALUE;
        }
        int max = config.main().placeLimits().maxPerChunk();
        return max <= 0 ? Integer.MAX_VALUE : max;
    }

    public void invalidate(@Nullable UUID playerId) {
        if (playerId != null) {
            cache.remove(playerId);
        }
    }

    public void invalidateAll() {
        cache.clear();
    }

    private record CachedLimit(int limit, long revision, long tsMs) {
    }
}
